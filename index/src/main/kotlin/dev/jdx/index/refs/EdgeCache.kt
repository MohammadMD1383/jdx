package dev.jdx.index.refs

import dev.jdx.core.model.ReferenceEdge
import dev.jdx.core.model.ReferenceKind
import dev.jdx.index.artifact.ArtifactHash
import dev.jdx.index.artifact.ArtifactKind
import dev.jdx.index.artifact.ArtifactRoot
import dev.jdx.index.artifact.NestedJarArtifact
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.zip.CRC32

/**
 * What one class entry contributed to a reference scan: its extracted edges, or the
 * reason its bytes could not be read (the caller turns that into a `CORRUPT_CLASS`
 * warning, exactly as the live scan does).
 */
internal sealed interface ClassEdges {
    /** The entry's bytes were read; [edges] is exactly [ReferenceExtractor.extract]'s output. */
    data class Read(val edges: List<ReferenceEdge>) : ClassEdges

    /** Reading the entry failed; [detail] is `e.message ?: e.javaClass.simpleName`. */
    data class Unreadable(val detail: String) : ClassEdges
}

/**
 * Opt-in on-disk cache of extracted reference edges, one file per artifact (issue #5,
 * first slice — see issue #225).
 *
 * The graph queries (`usages`, `callers`/`calls`, `samples`) re-run
 * [ReferenceExtractor] over every class of every root on every query. With
 * `JDX_INDEX_CACHE=1` the first scan of a jar (or of the running JDK's `jrt:/`)
 * also writes its edges to `<cache-dir>/index/edges/<id>.edges`; later scans of the
 * unchanged artifact read that file instead of inflating and parsing every class.
 *
 * - **Key.** A file's name is a hash of the artifact's identity: the real path of a
 *   top-level jar plus the multi-release feature it was read for (`--release`, else the
 *   running JDK), or `java.home` plus the full runtime version for `jrt:/`. One file per
 *   identity, overwritten when it goes stale — no unbounded growth per jar edit.
 * - **Invalidation.** The header records the jar's (or `lib/modules`') size and mtime,
 *   the file format, and [extractorStamp] (a hash of the extractor's own class bytes, so a
 *   jdx build whose extraction changed never reads an older build's edges). Any mismatch
 *   is a miss: the artifact is rescanned live and the file rewritten.
 * - **Integrity.** A CRC32 trailer covers the whole file and is checked before a single
 *   edge is handed to the caller; a truncated or corrupt file is a miss, never an error.
 * - **Never fails a query.** Cache IO errors (unwritable dir, full disk) drop to the
 *   live scan; writes go to a unique temp file moved into place atomically, so
 *   concurrent daemon queries never observe half a file.
 * - **Nested jars** (issue #249). A jar-in-jar library (`META-INF/jars/`, `jarjar/`,
 *   `BOOT-INF/lib/`, `WEB-INF/lib/`) is keyed by its outer jar's real path, its nested
 *   path chain and the feature; its header's size/mtime slots hold the nested bytes'
 *   length and a 64-bit SHA-256 content stamp, so any change to the library is a miss.
 * - **Class directories** (issue #251) are keyed by the directory's real path plus the
 *   release and stamped by a listing hash over every class file's relative path, size and
 *   mtime (a directory's own mtime is not a content signal), so any added, removed or
 *   changed class is a miss.
 * - **Not cached.** Anything without a regular file or directory behind it — that keeps
 *   the live scan.
 *
 * Results are identical with and without the cache (the stored list *is* the
 * extractor's output, in its order), which the differential tests pin.
 */
internal class EdgeCache(internal val dir: Path) {

    /** Identity (file name) plus validity stamp of one cacheable artifact. */
    internal data class Key(val identity: String, val size: Long, val mtime: Long) {
        val fileName: String get() = ArtifactHash.shortHashHex(identity.toByteArray(Charsets.UTF_8)) + ".edges"
    }

    /** The cache file for [key] (exposed for tests and `cache` tooling). */
    fun fileFor(key: Key): Path = dir.resolve(key.fileName)

    /**
     * The cache key for [root], or `null` when this root is not cacheable. [release] is
     * the `--release` the root was opened with (`null` = running JDK).
     */
    fun keyFor(root: ArtifactRoot, release: Int?): Key? = try {
        when {
            root is NestedJarArtifact -> {
                val outer = root.outerJar
                if (outer == null || !Files.isRegularFile(outer)) {
                    null
                } else {
                    val feature = release ?: Runtime.version().feature()
                    // Content-stamped (issue #249): the nested bytes are already in memory, so
                    // their hash is the validity signal; the outer jar's mtime plays no part.
                    Key(
                        identity = "nested\n${outer.toRealPath()}\n${root.nestedChain}\n$feature",
                        size = root.byteSize,
                        mtime = root.contentStamp,
                    )
                }
            }
            root.kind == ArtifactKind.BINARY_JAR -> {
                val jar = root.libraryPath
                if (jar == null || !Files.isRegularFile(jar)) {
                    null
                } else {
                    val real = jar.toRealPath()
                    val feature = release ?: Runtime.version().feature()
                    Key(
                        identity = "jar\n$real\n$feature",
                        size = Files.size(real),
                        mtime = Files.getLastModifiedTime(real).toMillis(),
                    )
                }
            }
            root.kind == ArtifactKind.CLASS_DIR -> classDirKey(root, release)
            root.kind == ArtifactKind.JRT -> {
                val home = Path.of(System.getProperty("java.home", "")).toRealPath()
                val modules = home.resolve("lib").resolve("modules")
                if (!Files.isRegularFile(modules)) {
                    null
                } else {
                    Key(
                        identity = "jrt\n$home\n${Runtime.version()}",
                        size = Files.size(modules),
                        mtime = Files.getLastModifiedTime(modules).toMillis(),
                    )
                }
            }
            else -> null
        }
    } catch (_: Exception) {
        null
    }

    /**
     * Key for a class-directory root (issue #251): identity is the directory's real path
     * plus the release; the stamp is the class count ([Key.size]) and a deterministic
     * listing hash ([Key.mtime]) over the sorted `(relative path, size, mtime)` of every
     * class entry the root lists, so an added, removed or rewritten class is a miss.
     * Stats are taken before any class is read, so a class changed mid-scan only ever
     * makes the stored stamp older than the directory — a miss next time, never a wrong hit.
     */
    private fun classDirKey(root: ArtifactRoot, release: Int?): Key? {
        val dirPath = root.libraryPath ?: return null
        if (!Files.isDirectory(dirPath)) return null
        val real = dirPath.toRealPath()
        val entries = root.classEntryPaths().sorted()
        val digest = MessageDigest.getInstance("SHA-256")
        for (entry in entries) {
            val file = real.resolve(entry)
            val attrs = Files.readAttributes(file, BasicFileAttributes::class.java)
            if (!attrs.isRegularFile) return null
            digest.update(entry.toByteArray(Charsets.UTF_8))
            digest.update(0)
            digest.update(attrs.size().toString().toByteArray(Charsets.US_ASCII))
            digest.update(0)
            digest.update(attrs.lastModifiedTime().toMillis().toString().toByteArray(Charsets.US_ASCII))
            digest.update('\n'.code.toByte())
        }
        val hash = digest.digest()
        var listing = 0L
        for (i in 0 until 8) listing = (listing shl 8) or (hash[i].toLong() and 0xff)
        val feature = release ?: Runtime.version().feature()
        return Key(identity = "dir\n$real\n$feature", size = entries.size.toLong(), mtime = listing)
    }

    /**
     * Visits every class entry of [root] with its edges, in [ArtifactRoot.classEntryPaths]
     * order. Serves from the cache file when it is valid for [key]; otherwise scans live
     * (reading each entry through [ArtifactRoot.openClass] and [ReferenceExtractor]) and
     * writes the file for next time. Exceptions thrown by [visit] propagate unchanged
     * (a half-written file is discarded).
     */
    fun scan(root: ArtifactRoot, key: Key, visit: (entry: String, edges: ClassEdges) -> Unit) {
        val cached = readValid(key)
        if (cached != null) {
            decode(cached, visit)
            return
        }
        scanLiveAndWrite(root, key, visit)
    }

    // -- read ---------------------------------------------------------------------

    /** The whole file when its header matches [key] and its CRC holds, else `null`. */
    internal fun readValid(key: Key): Decoder? {
        val file = fileFor(key)
        val bytes = try {
            if (!Files.isRegularFile(file)) return null
            Files.readAllBytes(file)
        } catch (_: Exception) {
            return null
        }
        return try {
            if (bytes.size < MAGIC.size + TRAILER_BYTES) return null
            val crc = CRC32()
            crc.update(bytes, 0, bytes.size - TRAILER_BYTES)
            var stored = 0L
            for (i in bytes.size - TRAILER_BYTES until bytes.size) stored = (stored shl 8) or (bytes[i].toLong() and 0xff)
            if (crc.value != stored) return null
            val decoder = Decoder(bytes, bytes.size - TRAILER_BYTES)
            for (b in MAGIC) if (decoder.byte() != b) return null
            if (decoder.varint() != FORMAT_VERSION) return null
            if (decoder.rawString() != key.identity) return null
            if (decoder.rawString() != extractorStamp) return null
            if (decoder.varlong() != key.size) return null
            if (decoder.varlong() != key.mtime) return null
            // A CRC only proves the bytes are the ones written; a body that is
            // structurally off (a writer bug, a hand-edited file with a fixed-up CRC)
            // would otherwise throw half-way through decode, after some entries were
            // already visited. Walk it once without allocating so it is a miss instead
            // (issue #255).
            val body = decoder.position()
            if (!decoder.bodyIsWellFormed(ReferenceKind.entries.size)) return null
            decoder.rewind(body)
            decoder
        } catch (_: Exception) {
            null
        }
    }

    private fun decode(decoder: Decoder, visit: (String, ClassEdges) -> Unit) {
        val kinds = ReferenceKind.entries
        val count = decoder.varint()
        repeat(count) {
            val entry = decoder.string()!!
            when (decoder.byte().toInt()) {
                STATUS_UNREADABLE -> visit(entry, ClassEdges.Unreadable(decoder.string()!!))
                else -> {
                    val n = decoder.varint()
                    val edges = ArrayList<ReferenceEdge>(n)
                    repeat(n) {
                        val fromClass = decoder.string()!!
                        val fromMember = decoder.string()!!
                        val fromDescriptor = decoder.string()!!
                        val toOwner = decoder.string()!!
                        val toMember = decoder.string()
                        val toDescriptor = decoder.string()
                        val kind = kinds[decoder.varint()]
                        val lineCode = decoder.varint()
                        val sourceFile = decoder.string()
                        edges.add(
                            ReferenceEdge(
                                fromClass = fromClass,
                                fromMember = fromMember,
                                fromDescriptor = fromDescriptor,
                                toOwner = toOwner,
                                toMember = toMember,
                                toDescriptor = toDescriptor,
                                kind = kind,
                                line = if (lineCode == 0) null else lineCode - 1,
                                sourceFile = sourceFile,
                            ),
                        )
                    }
                    visit(entry, ClassEdges.Read(edges))
                }
            }
        }
    }

    // -- write --------------------------------------------------------------------

    private fun scanLiveAndWrite(root: ArtifactRoot, key: Key, visit: (String, ClassEdges) -> Unit) {
        val entries = root.classEntryPaths()
        val writer = Writer.open(dir, key)
        var completed = false
        try {
            writer?.header(key, entries.size)
            for (entry in entries) {
                val result: ClassEdges = try {
                    val bytes = root.openClass(entry).use { it.readBytes() }
                    ClassEdges.Read(ReferenceExtractor.extract(bytes))
                } catch (e: Exception) {
                    ClassEdges.Unreadable(e.message ?: e.javaClass.simpleName)
                }
                writer?.entry(entry, result)
                visit(entry, result)
            }
            completed = true
        } finally {
            writer?.finish(fileFor(key), completed)
        }
    }

    /** Streams one cache file to a temp path; any IO failure silently disables it. */
    private class Writer private constructor(private val tmp: Path, raw: OutputStream) {
        private val crc = CRC32()
        private val out = DataOutputStream(
            BufferedOutputStream(
                object : java.io.FilterOutputStream(raw) {
                    override fun write(b: Int) {
                        crc.update(b)
                        out.write(b)
                    }

                    override fun write(b: ByteArray, off: Int, len: Int) {
                        crc.update(b, off, len)
                        out.write(b, off, len)
                    }
                },
                1 shl 16,
            ),
        )
        private val strings = HashMap<String, Int>()
        private val scratch = ByteArrayOutputStream()
        private var broken = false

        companion object {
            fun open(dir: Path, key: Key): Writer? = try {
                Files.createDirectories(dir)
                val tmp = Files.createTempFile(dir, key.fileName, ".tmp")
                Writer(tmp, Files.newOutputStream(tmp))
            } catch (_: Exception) {
                null
            }
        }

        private inline fun guarded(block: () -> Unit) {
            if (broken) return
            try {
                block()
            } catch (_: IOException) {
                broken = true
            }
        }

        fun header(key: Key, count: Int) = guarded {
            out.write(MAGIC)
            varint(FORMAT_VERSION)
            rawString(key.identity)
            rawString(extractorStamp)
            varlong(key.size)
            varlong(key.mtime)
            varint(count)
        }

        fun entry(entry: String, result: ClassEdges) = guarded {
            string(entry)
            when (result) {
                is ClassEdges.Unreadable -> {
                    out.writeByte(STATUS_UNREADABLE)
                    string(result.detail)
                }
                is ClassEdges.Read -> {
                    out.writeByte(STATUS_READ)
                    varint(result.edges.size)
                    for (edge in result.edges) {
                        string(edge.fromClass)
                        string(edge.fromMember)
                        string(edge.fromDescriptor)
                        string(edge.toOwner)
                        string(edge.toMember)
                        string(edge.toDescriptor)
                        varint(edge.kind.ordinal)
                        varint(edge.line?.let { it + 1 } ?: 0)
                        string(edge.sourceFile)
                    }
                }
            }
        }

        fun finish(target: Path, completed: Boolean) {
            var ok = completed && !broken
            try {
                if (ok) {
                    out.flush()
                    val value = crc.value
                    // The trailer is outside the CRC: write straight to the file stream.
                    val trailer = ByteArray(TRAILER_BYTES) { i -> (value ushr (8 * (TRAILER_BYTES - 1 - i))).toByte() }
                    out.write(trailer)
                }
                out.close()
            } catch (_: Exception) {
                ok = false
                runCatching { out.close() }
            }
            try {
                if (ok) {
                    try {
                        Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                    } catch (_: AtomicMoveNotSupportedException) {
                        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
                    }
                }
            } catch (_: Exception) {
                // Best effort: a cache we cannot publish is simply not there next time.
            } finally {
                runCatching { Files.deleteIfExists(tmp) }
            }
        }

        private fun varint(value: Int) = varlong(value.toLong())

        private fun varlong(value: Long) {
            var v = value
            while (v and 0x7fL.inv() != 0L) {
                out.writeByte(((v and 0x7f) or 0x80).toInt())
                v = v ushr 7
            }
            out.writeByte(v.toInt())
        }

        private fun rawString(value: String) {
            val bytes = value.toByteArray(Charsets.UTF_8)
            varint(bytes.size)
            out.write(bytes)
        }

        /** 0 = null, 1 = new string inline (gets the next id), k >= 2 = id k - 2. */
        private fun string(value: String?) {
            if (value == null) {
                varint(0)
                return
            }
            val id = strings[value]
            if (id != null) {
                varint(id + 2)
                return
            }
            strings[value] = strings.size
            varint(1)
            rawString(value)
        }
    }

    /** Sequential reader over a verified file; mirrors [Writer]'s encodings. */
    internal class Decoder(private val bytes: ByteArray, private val end: Int) {
        private var pos = 0
        private val strings = ArrayList<String>()

        fun byte(): Byte {
            if (pos >= end) throw IOException("edge cache truncated")
            return bytes[pos++]
        }

        fun varint(): Int = varlong().toInt()

        fun varlong(): Long {
            var result = 0L
            var shift = 0
            while (true) {
                val b = byte().toLong() and 0xff
                result = result or ((b and 0x7f) shl shift)
                if (b and 0x80 == 0L) return result
                shift += 7
                if (shift > 63) throw IOException("edge cache varint overflow")
            }
        }

        fun rawString(): String {
            val length = varint()
            if (length < 0 || pos + length > end) throw IOException("edge cache truncated")
            val value = String(bytes, pos, length, Charsets.UTF_8)
            pos += length
            return value
        }

        fun string(): String? = when (val code = varint()) {
            0 -> null
            1 -> rawString().also { strings.add(it) }
            else -> strings[code - 2]
        }

        fun position(): Int = pos

        /** Moves back to [position] with an empty string table (the header has no table strings). */
        fun rewind(position: Int) {
            pos = position
            strings.clear()
        }

        /**
         * Walks the body exactly as [EdgeCache.decode] would, without building strings or
         * edges: every table id in range, no null where a value is required, known
         * statuses and kinds, and nothing left over. Leaves the position at the end.
         */
        fun bodyIsWellFormed(kindCount: Int): Boolean = try {
            var tableSize = 0
            fun str(required: Boolean): Boolean {
                val code = varint()
                when {
                    code == 0 -> return !required
                    code == 1 -> {
                        val length = varint()
                        if (length < 0 || pos + length > end) return false
                        pos += length
                        tableSize++
                    }
                    code < 0 || code - 2 >= tableSize -> return false
                }
                return true
            }
            val count = varint()
            var ok = count >= 0
            var i = 0
            while (ok && i < count) {
                ok = str(required = true) && when (byte().toInt()) {
                    STATUS_UNREADABLE -> str(required = true)
                    STATUS_READ -> {
                        val n = varint()
                        var good = n >= 0
                        var j = 0
                        while (good && j < n) {
                            good = str(true) && str(true) && str(true) && str(true) &&
                                str(false) && str(false) &&
                                varint().let { it in 0 until kindCount } &&
                                varint() >= 0 && str(false)
                            j++
                        }
                        good
                    }
                    else -> false
                }
                i++
            }
            ok && pos == end
        } catch (_: Exception) {
            false
        }
    }

    internal companion object {
        /** The opt-in switch: `1`/`true`/`yes`/`on` enable the cache. */
        const val ENV_INDEX_CACHE: String = "JDX_INDEX_CACHE"

        const val FORMAT_VERSION: Int = 1
        private val MAGIC = byteArrayOf('J'.code.toByte(), 'D'.code.toByte(), 'X'.code.toByte(), 'E'.code.toByte())
        private const val TRAILER_BYTES = 8
        private const val STATUS_READ = 0
        private const val STATUS_UNREADABLE = 1

        /**
         * Hash of the class files that decide what an edge is ([ReferenceExtractor] and
         * [ReferenceEdge]): a jdx build whose extraction differs never reads an older
         * build's cache, without anyone remembering to bump [FORMAT_VERSION].
         */
        val extractorStamp: String by lazy {
            val parts = listOf(ReferenceExtractor::class.java, ReferenceEdge::class.java, ReferenceKind::class.java)
            val combined = ByteArrayOutputStream()
            for (type in parts) {
                val resource = type.name.substringAfterLast('.') + ".class"
                val bytes = runCatching { type.getResourceAsStream(resource)?.use { it.readBytes() } }.getOrNull()
                combined.write((bytes?.let { ArtifactHash.sha256Hex(it) } ?: "unknown:${type.name}").toByteArray())
            }
            ArtifactHash.shortHashHex(combined.toByteArray())
        }

        /** Whether [value] (an env value) switches the cache on. */
        fun isEnabled(value: String?): Boolean =
            value != null && value.trim().lowercase() in setOf("1", "true", "yes", "on")

        /** A `*.tmp` older than this is a write that died mid-way (a live write is seconds old). */
        const val ABANDONED_TMP_MILLIS: Long = 60 * 60 * 1000L

        /**
         * Why the file at [file] in the edges directory can never be hit again, or `null`
         * when it might still be (issue #232, `jdx cache gc`). Stale means: a corrupt or
         * truncated file, another format version or extractor stamp than this build's, a
         * name that is not its identity's hash, a source jar (or the JDK's `lib/modules`)
         * that is gone or whose size/mtime differ from the header, or a `*.tmp` left behind
         * by a write that died ([ABANDONED_TMP_MILLIS] old). The `*.supers` supertype files
         * next to them (issue #246) follow the same rules via [SupertypeCache.staleReason].
         * Other files are never touched.
         * Never throws: anything unreadable about the *source* reads as "keep".
         */
        fun staleReason(file: Path, nowMillis: Long = System.currentTimeMillis()): String? {
            val name = file.fileName.toString()
            return try {
                if (!Files.isRegularFile(file)) return null
                when {
                    name.endsWith(".tmp") -> {
                        val age = nowMillis - Files.getLastModifiedTime(file).toMillis()
                        if (age >= ABANDONED_TMP_MILLIS) "abandoned temp file" else null
                    }
                    name.endsWith(".edges") -> edgeFileStaleReason(file, name)
                    name.endsWith(".supers") -> SupertypeCache.staleReason(file, name)
                    else -> null
                }
            } catch (_: Exception) {
                null
            }
        }

        private fun edgeFileStaleReason(file: Path, name: String): String? {
            val bytes = Files.readAllBytes(file)
            val decoder = try {
                if (bytes.size < MAGIC.size + TRAILER_BYTES) return "corrupt"
                val crc = CRC32()
                crc.update(bytes, 0, bytes.size - TRAILER_BYTES)
                var stored = 0L
                for (i in bytes.size - TRAILER_BYTES until bytes.size) stored = (stored shl 8) or (bytes[i].toLong() and 0xff)
                if (crc.value != stored) return "corrupt"
                Decoder(bytes, bytes.size - TRAILER_BYTES).also { d -> for (b in MAGIC) if (d.byte() != b) return "corrupt" }
            } catch (_: Exception) {
                return "corrupt"
            }
            val header = try {
                val format = decoder.varint()
                if (format != FORMAT_VERSION) return "format version $format"
                val identity = decoder.rawString()
                val stamp = decoder.rawString()
                Triple(identity, stamp, decoder.varlong() to decoder.varlong())
            } catch (_: Exception) {
                return "corrupt"
            }
            val (identity, stamp, stat) = header
            if (Key(identity, stat.first, stat.second).fileName != name) return "name does not match its identity"
            if (stamp != extractorStamp) return "other jdx extractor"
            return sourceStaleReason(identity, stat.first, stat.second)
        }

        /** How much of an `.edges` file [liveness] reads: the header only, never the body. */
        private const val HEADER_PROBE_BYTES: Int = 64 * 1024

        /**
         * Whether the `.edges` file at [file] would be served by the next query (issue #257,
         * `daemon status`): `true` when its header is current (magic, format version, this
         * build's extractor stamp, a name matching its identity) and the source behind it
         * still matches ([sourceStaleReason]); `false` when `jdx cache gc` would sweep it.
         * Reads at most [HEADER_PROBE_BYTES] and skips the CRC, so a file whose body was
         * damaged still counts until a query rejects and rewrites it. Never throws.
         */
        internal fun isLive(file: Path): Boolean = try {
            val name = file.fileName.toString()
            val bytes = Files.newInputStream(file).use { it.readNBytes(HEADER_PROBE_BYTES) }
            if (bytes.size < MAGIC.size + TRAILER_BYTES) {
                false
            } else {
                val decoder = Decoder(bytes, bytes.size)
                var ok = MAGIC.all { decoder.byte() == it } && decoder.varint() == FORMAT_VERSION
                if (ok) {
                    val identity = decoder.rawString()
                    val stamp = decoder.rawString()
                    val size = decoder.varlong()
                    val mtime = decoder.varlong()
                    ok = Key(identity, size, mtime).fileName == name &&
                        stamp == extractorStamp &&
                        sourceStaleReason(identity, size, mtime) == null
                }
                ok
            }
        } catch (_: Exception) {
            false
        }

        /**
         * Why the artifact behind [identity] no longer matches the [size]/[mtime] a cache
         * file was written for (`"source gone"`, `"source changed"`, `"unknown identity"`),
         * or `null` when it still does. Shared by the `.edges` and `.supers` gc rules.
         */
        internal fun sourceStaleReason(identity: String, size: Long, mtime: Long): String? {
            val parts = identity.split('\n')
            val source: Path = when (parts.firstOrNull()) {
                "jar" -> Path.of(parts.getOrElse(1) { "" })
                // Nested jars (issue #249) are content-stamped: a gone outer jar is stale; otherwise
                // keep (a changed nested library overwrites its file on the next query).
                "nested" -> return if (Files.isRegularFile(Path.of(parts.getOrElse(1) { "" }))) null else "source gone"
                "jrt" -> Path.of(parts.getOrElse(1) { "" }).resolve("lib").resolve("modules")
                // Class directories (issue #251): a changed listing is simply overwritten on
                // the next scan (one file per directory), so gc drops the file only once the
                // directory itself is gone — no full re-walk per cache file.
                "dir" -> return if (Files.isDirectory(Path.of(parts.getOrElse(1) { "" }))) null else "source gone"
                else -> return "unknown identity"
            }
            if (!Files.isRegularFile(source)) return "source gone"
            if (Files.size(source) != size || Files.getLastModifiedTime(source).toMillis() != mtime) {
                return "source changed"
            }
            return null
        }

        /** The edges directory under a cache root. */
        fun dirUnder(cacheRoot: Path): Path = cacheRoot.resolve("index").resolve("edges")
    }
}

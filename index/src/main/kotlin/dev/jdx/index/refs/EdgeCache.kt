package dev.jdx.index.refs

import dev.jdx.core.model.JvmDescriptor
import dev.jdx.core.model.ReferenceEdge
import dev.jdx.core.model.ReferenceKind
import dev.jdx.core.model.ScalaNames
import dev.jdx.core.model.TypeName
import dev.jdx.core.model.Warning
import dev.jdx.core.model.WarningCode
import dev.jdx.core.model.sortedEdges
import dev.jdx.index.artifact.ArtifactHash
import dev.jdx.index.artifact.ArtifactKind
import dev.jdx.index.artifact.ArtifactRoot
import dev.jdx.index.artifact.NestedJarArtifact
import dev.jdx.index.asm.AsmClassReader
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.Arrays
import java.util.zip.CRC32
import org.objectweb.asm.ClassReader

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

/** One unreadable class entry recorded in an `.edges` file. */
internal data class UnreadableEntry(val entry: String, val detail: String)

/** One metadata-read warning recorded in an `.edges` file (corrupt/too-new/unnameable class). */
internal data class MetaWarningEntry(val entry: String, val warning: Warning)

/** One reference edge matched by an indexed target lookup, paired with its class entry path. */
internal data class MatchedEdge(val entry: String, val edge: ReferenceEdge)

/**
 * One class entry a lookup has to warn about: [detail] when its bytes could not be read,
 * else [warning] when they could not be mapped. [entryIdx] is its position in the artifact.
 */
internal class EntryProblem(val entryIdx: Int, val entry: String, val detail: String?, val warning: Warning?)

/**
 * Result of an indexed target lookup against one `.edges` file (issue #269): the entries
 * to warn about, matching edges only, and class entry paths that may declare `throws` or
 * carry annotations naming the queried type.
 *
 * [problems] and [edges] are both in artifact entry order and [edgeEntryIdx] holds each
 * edge's entry position, so the caller can interleave them exactly as a live scan does:
 * visiting an edge may itself add warnings, whose order must not depend on the cache.
 */
internal class TargetLookup(
    val problems: List<EntryProblem>,
    val edges: List<MatchedEdge>,
    val edgeEntryIdx: IntArray,
    val metaCandidateEntries: List<String>,
)

/**
 * Opt-in on-disk cache of extracted reference edges, one file per artifact (issue #5,
 * slice 1 #225; indexed v2 format #269).
 *
 * The graph queries (`usages`, `callers`/`calls`, `samples`) re-run
 * [ReferenceExtractor] over every class of every root on every query. With
 * `JDX_INDEX_CACHE=1` the first scan of a jar (or of the running JDK's `jrt:/`)
 * also writes its edges to `<cache-dir>/index/edges/<id>.edges`; later queries read
 * that file instead of inflating and parsing every class.
 *
 * Format v2 (issue #269) lays out a random-access string pool, a sorted `toOwner`
 * target index pointing into target-grouped edge buckets, and a sorted metadata target
 * index (`throws` / annotation targets + `metaSuspect` entries) behind a fixed section
 * directory. Warm target queries binary-search the sorted tables over raw UTF-8 bytes
 * and decode only matching buckets instead of materialising every edge in the artifact.
 *
 * - **Key.** A file's name is a hash of the artifact's identity: the real path of a
 *   top-level jar plus the multi-release feature it was read for (`--release`, else the
 *   running JDK), or `java.home` plus the full runtime version for `jrt:/`. One file per
 *   identity, overwritten when it goes stale — no unbounded growth per jar edit.
 * - **Invalidation.** The header records the jar's (or `lib/modules`') size and mtime,
 *   the file format, and [extractorStamp] (a hash of the class bytes that decide edges and
 *   the stored metadata warnings, ASM's reader included, so a jdx build that would answer
 *   differently never reads an older build's file). Any mismatch
 *   is a miss: the artifact is rescanned live and the file rewritten.
 * - **Integrity.** A CRC32 trailer covers the whole file and is checked before a single
 *   edge is handed to the caller; the section directory bounds every section exactly, and
 *   every accessed bucket is fully decoded and validated before any callback runs. A
 *   truncated, corrupt or structurally malformed file is a miss, never an error.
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
 * Results are byte-identical with and without the cache, which the differential tests pin.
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
            val decoded = cached.decodeAll()
            if (decoded != null) {
                for ((entry, result) in decoded) {
                    visit(entry, result)
                }
                return
            }
        }
        scanLiveAndWrite(root, key) { entry, result, _, _ ->
            visit(entry, result)
        }
    }

    /**
     * Indexed target lookup (issue #269): delivers only the edges whose `toOwner` is in
     * [targetOwners], all unreadable entries, and (when [wantThrows] or [wantAnnotations])
     * the class entries that may declare `throws` or carry annotations naming [metaTarget]
     * (plus any `metaSuspect` entries so warnings stay identical).
     *
     * On a cache hit only matching target buckets and metadata postings are decoded —
     * unrelated edges are never touched. On a miss or structural failure the root is
     * scanned live once, the v2 cache file is published, and matching items are delivered
     * directly with their already-read class bytes.
     *
     * Callbacks arrive in artifact entry order either way. [preopened] is this [key]'s
     * file when the caller already holds it from [openOrBuild], so it is not read twice.
     */
    fun lookupTargets(
        root: ArtifactRoot,
        key: Key,
        targetOwners: Set<String>,
        metaTarget: String? = null,
        wantThrows: Boolean = false,
        wantAnnotations: Boolean = false,
        preopened: IndexedFile? = null,
        visitUnreadable: (entry: String, detail: String) -> Unit,
        visitEdge: (entry: String, edge: ReferenceEdge) -> Unit,
        visitMetaWarning: (entry: String, warning: Warning) -> Unit = { _, _ -> },
        visitMetaCandidate: (entry: String, preloadedBytes: ByteArray?) -> Unit = { _, _ -> },
    ) {
        val cached = preopened ?: readValid(key)
        if (cached != null) {
            val hit = cached.lookupTargets(targetOwners, metaTarget, wantThrows, wantAnnotations)
            if (hit != null) {
                var next = 0
                fun visitEdgesThrough(entryIdx: Int) {
                    while (next < hit.edges.size && hit.edgeEntryIdx[next] <= entryIdx) {
                        val matched = hit.edges[next++]
                        visitEdge(matched.entry, matched.edge)
                    }
                }
                for (problem in hit.problems) {
                    visitEdgesThrough(problem.entryIdx)
                    problem.detail?.let { visitUnreadable(problem.entry, it) }
                    problem.warning?.let { visitMetaWarning(problem.entry, it) }
                }
                visitEdgesThrough(Int.MAX_VALUE)
                for (entry in hit.metaCandidateEntries) visitMetaCandidate(entry, null)
                return
            }
        }
        val needMeta = wantThrows || wantAnnotations
        scanLiveAndWrite(root, key) { entry, result, scanData, rawBytes ->
            when (result) {
                is ClassEdges.Unreadable -> visitUnreadable(entry, result.detail)
                is ClassEdges.Read -> {
                    if (targetOwners.isNotEmpty()) {
                        for (edge in result.edges) {
                            if (edge.toOwner in targetOwners) {
                                visitEdge(entry, edge)
                            }
                        }
                    }
                    if (needMeta && scanData != null) {
                        val warning = scanData.metaWarning
                        if (warning != null) {
                            visitMetaWarning(entry, warning)
                        } else {
                            val isCandidate = (wantThrows && metaTarget != null && metaTarget in scanData.throwsTypes) ||
                                (wantAnnotations && metaTarget != null && metaTarget in scanData.annotationTypes)
                            if (isCandidate) {
                                visitMetaCandidate(entry, rawBytes)
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * Opens the verified [IndexedFile] for [key], building it via a single live scan of
     * [root] when absent or corrupt. Used by multi-level queries (`callers`/`calls`) that
     * perform several target lookups against the same artifact in one query without
     * re-reading or re-verifying the file on every level.
     *
     * When the cache directory is unwritable, returns a valid in-memory [IndexedFile]
     * built from the exact serialized bytes so the root is still scanned only once.
     */
    fun openOrBuild(root: ArtifactRoot, key: Key): IndexedFile? {
        readValid(key)?.let { return it }
        val builtBytes = scanLiveAndWriteBytes(root, key) ?: return null
        return parseVerified(builtBytes, key)
    }

    // -- read ---------------------------------------------------------------------

    /** The verified v2 index when its header, CRC32 and section directory hold, else `null`. */
    internal fun readValid(key: Key): IndexedFile? {
        val file = fileFor(key)
        val bytes = try {
            if (!Files.isRegularFile(file)) return null
            val size = Files.size(file)
            if (size < MAGIC.size + TRAILER_BYTES || size > MAX_FILE_BYTES) return null
            Files.readAllBytes(file)
        } catch (_: Exception) {
            return null
        }
        return parseVerified(bytes, key)
    }

    private fun parseVerified(bytes: ByteArray, key: Key): IndexedFile? = try {
        if (bytes.size < MAGIC.size + TRAILER_BYTES) return null
        val end = bytes.size - TRAILER_BYTES
        val crc = CRC32()
        crc.update(bytes, 0, end)
        if (crc.value != readLongBE(bytes, end)) return null
        val reader = ByteReader(bytes, end)
        for (b in MAGIC) if (reader.byte() != b) return null
        if (reader.varint() != FORMAT_VERSION) return null
        if (reader.rawString() != key.identity) return null
        if (reader.rawString() != extractorStamp) return null
        if (reader.varlong() != key.size) return null
        if (reader.varlong() != key.mtime) return null
        val dir = parseDirectory(bytes, reader.position(), end) ?: return null
        IndexedFile(bytes, dir)
    } catch (_: Exception) {
        null
    }

    // -- write --------------------------------------------------------------------

    private fun scanLiveAndWrite(
        root: ArtifactRoot,
        key: Key,
        visit: (entry: String, result: ClassEdges, scanData: ClassScanData?, rawBytes: ByteArray?) -> Unit,
    ) {
        runCatching { Files.createDirectories(dir) }
        val entries = root.classEntryPaths()
        val builder = IndexBuilder(entries.size)
        for (entry in entries) {
            var rawBytes: ByteArray? = null
            var scanData: ClassScanData? = null
            val result: ClassEdges = try {
                val bytes = root.openClass(entry).use { it.readBytes() }
                rawBytes = bytes
                val extracted = ReferenceExtractor.extractWithMetadata(bytes, entryToBinary(entry))
                scanData = extracted
                ClassEdges.Read(extracted.edges)
            } catch (e: Exception) {
                ClassEdges.Unreadable(e.message ?: e.javaClass.simpleName)
            }
            builder.addEntry(entry, result, scanData)
            visit(entry, result, scanData, rawBytes)
        }
        writeAtomically(key, builder)
    }

    private fun scanLiveAndWriteBytes(root: ArtifactRoot, key: Key): ByteArray? {
        val entries = root.classEntryPaths()
        val builder = IndexBuilder(entries.size)
        for (entry in entries) {
            var scanData: ClassScanData? = null
            val result: ClassEdges = try {
                val bytes = root.openClass(entry).use { it.readBytes() }
                val extracted = ReferenceExtractor.extractWithMetadata(bytes, entryToBinary(entry))
                scanData = extracted
                ClassEdges.Read(extracted.edges)
            } catch (e: Exception) {
                ClassEdges.Unreadable(e.message ?: e.javaClass.simpleName)
            }
            builder.addEntry(entry, result, scanData)
        }
        val payload = try {
            val out = ByteArrayOutputStream()
            builder.writeTo(key, out)
            out.toByteArray()
        } catch (_: Exception) {
            return null
        }
        publishBytes(key, payload)
        return payload
    }

    private fun entryToBinary(entry: String): String =
        entry.removeSuffix(".class").replace('/', '.')

    private fun writeAtomically(key: Key, builder: IndexBuilder) {
        var tmp: Path? = null
        try {
            Files.createDirectories(dir)
            tmp = Files.createTempFile(dir, key.fileName, ".tmp")
            BufferedOutputStream(Files.newOutputStream(tmp), 1 shl 16).use { out ->
                builder.writeTo(key, out)
            }
            moveIntoPlace(tmp, fileFor(key))
        } catch (_: Exception) {
            // Best effort: an unwritable cache is simply a miss next time.
        } finally {
            tmp?.let { runCatching { Files.deleteIfExists(it) } }
        }
    }

    private fun publishBytes(key: Key, payload: ByteArray) {
        var tmp: Path? = null
        try {
            Files.createDirectories(dir)
            tmp = Files.createTempFile(dir, key.fileName, ".tmp")
            Files.write(tmp, payload)
            moveIntoPlace(tmp, fileFor(key))
        } catch (_: Exception) {
            // Best effort: caller still uses the in-memory bytes.
        } finally {
            tmp?.let { runCatching { Files.deleteIfExists(it) } }
        }
    }

    private fun moveIntoPlace(tmp: Path, target: Path) {
        try {
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    // -- v2 section directory & random-access reader ------------------------------

    /** Validated section offsets and counts of one `.edges` v2 file. */
    internal class Directory(
        val stringCount: Int,
        val stringOffsetsOff: Int,
        val stringPoolOff: Int,
        val stringPoolLen: Int,
        val entryCount: Int,
        val entryTableOff: Int,
        val unreadableCount: Int,
        val unreadableOff: Int,
        val metaWarningCount: Int,
        val metaWarningOff: Int,
        val edgeCount: Int,
        val targetCount: Int,
        val targetIndexOff: Int,
        val edgeDataOff: Int,
        val metaTargetCount: Int,
        val metaTargetIndexOff: Int,
        val metaPostingsOff: Int,
        val sectionEndOff: Int,
    )

    /**
     * Verified random-access view over a single `.edges` v2 file.
     *
     * Every read method checks bounds and string/entry indices against [dir] and returns
     * `null` on any structural inconsistency (never throws or emits partial output).
     */
    internal class IndexedFile(
        private val bytes: ByteArray,
        private val dir: Directory,
    ) {
        private val kinds = ReferenceKind.entries
        private val warningCodes = WarningCode.entries

        /** All unreadable class entries in artifact order, or `null` if structurally invalid. */
        fun unreadableEntries(): List<UnreadableEntry>? = try {
            readUnreadableList()
        } catch (_: Exception) {
            null
        }

        /**
         * Binary names (by entry path) of every class [AsmClassReader] cannot load from
         * this artifact: unreadable, corrupt, too new or unnameable. Loading one of them
         * live adds a warning. `null` if structurally invalid.
         */
        fun unloadableBinaries(): Set<String>? = try {
            val out = HashSet<String>()
            for (bad in readUnreadableList()) out.add(binaryOf(bad.entry))
            for (bad in readMetaWarnings()) out.add(binaryOf(bad.entry))
            out
        } catch (_: Exception) {
            null
        }

        /**
         * Entries that hold a class of another name than their path says (a class directory
         * rooted too high, a repackaged jar): class binary name to entry paths, in artifact
         * order. Entries without edges are left out — they have no outgoing calls to find.
         * `null` if structurally invalid.
         */
        fun entriesNotNamedByPath(): Map<String, List<String>>? = try {
            val out = HashMap<String, MutableList<String>>()
            for (entryIdx in 0 until dir.entryCount) {
                val slot = dir.entryTableOff + entryIdx * 12
                val pathId = readIntBE(bytes, slot)
                val fromClassCode = readIntBE(bytes, slot + 4)
                if (fromClassCode == 0 || pathNamesClass(pathId, fromClassCode - 1)) continue
                out.getOrPut(readString(fromClassCode - 1)) { ArrayList() }.add(readString(pathId))
            }
            out
        } catch (_: Exception) {
            null
        }

        /** Whether path string [pathId] is exactly `a/b/C.class` for class string [classId] `a.b.C`. */
        private fun pathNamesClass(pathId: Int, classId: Int): Boolean {
            validateStringId(pathId)
            validateStringId(classId)
            val path = dir.stringPoolOff + readIntBE(bytes, dir.stringOffsetsOff + pathId * 4)
            val pathEnd = dir.stringPoolOff + readIntBE(bytes, dir.stringOffsetsOff + (pathId + 1) * 4)
            val name = dir.stringPoolOff + readIntBE(bytes, dir.stringOffsetsOff + classId * 4)
            val nameLength = dir.stringPoolOff + readIntBE(bytes, dir.stringOffsetsOff + (classId + 1) * 4) - name
            if (pathEnd - path != nameLength + CLASS_SUFFIX.size) return false
            for (i in 0 until nameLength) {
                val b = bytes[name + i]
                val expected = if (b == '.'.code.toByte()) '/'.code.toByte() else b
                if (bytes[path + i] != expected) return false
            }
            return Arrays.equals(bytes, path + nameLength, pathEnd, CLASS_SUFFIX, 0, CLASS_SUFFIX.size)
        }

        private fun binaryOf(entry: String): String = entry.removeSuffix(".class").replace('/', '.')

        /**
         * Decodes only the edges targeting [targetOwners] (by `toOwner`), plus all
         * unreadable entries and (when [wantThrows] or [wantAnnotations]) any cached
         * metadata warnings and candidate entry paths for [metaTarget]. Returns `null` on
         * any structural error.
         */
        fun lookupTargets(
            targetOwners: Set<String>,
            metaTarget: String?,
            wantThrows: Boolean,
            wantAnnotations: Boolean,
        ): TargetLookup? = try {
            val unreadable = readUnreadableList()
            val edgeEntryIds = IntList()
            val matchedEdges = decodeEdgesForTargets(targetOwners, edgeEntryIds)
            val metaWarnings = if (wantThrows || wantAnnotations) readMetaWarnings() else emptyList()
            val metaCandidates = if (wantThrows || wantAnnotations) {
                resolveMetaCandidateEntries(metaTarget, wantThrows, wantAnnotations, unreadable)
            } else {
                emptyList()
            }
            // readUnreadableList/readMetaWarnings keep table order, so row i is table slot i.
            val problems = unreadable.mapIndexed { i, bad ->
                EntryProblem(readIntBE(bytes, dir.unreadableOff + i * 8), bad.entry, bad.detail, null)
            } + metaWarnings.mapIndexed { i, bad ->
                EntryProblem(readIntBE(bytes, dir.metaWarningOff + i * 12), bad.entry, null, bad.warning)
            }
            TargetLookup(problems.sortedBy { it.entryIdx }, matchedEdges, edgeEntryIds.toArray(), metaCandidates)
        } catch (_: Exception) {
            null
        }

        /**
         * Decodes only the edges whose `toOwner` equals [targetOwner] (single binary
         * search). Returns `null` on any structural error; empty list when not referenced.
         */
        fun edgesTo(targetOwner: String): List<MatchedEdge>? = try {
            val targetIdx = findTargetIndex(targetOwner.toByteArray(Charsets.UTF_8))
            if (targetIdx < 0) {
                emptyList()
            } else {
                val out = ArrayList<MatchedEdge>()
                decodeBucket(targetIdx, out)
                out
            }
        } catch (_: Exception) {
            null
        }

        /**
         * Decodes and validates the entire file in artifact entry order (used by full
         * [EdgeCache.scan]). Returns `null` if any section is structurally malformed.
         */
        fun decodeAll(): List<Pair<String, ClassEdges>>? = try {
            val unreadableByEntry = HashMap<Int, String>(dir.unreadableCount * 2)
            var prevUnreadable = -1
            for (i in 0 until dir.unreadableCount) {
                val off = dir.unreadableOff + i * 8
                val entryIdx = readIntBE(bytes, off)
                val detailId = readIntBE(bytes, off + 4)
                if (entryIdx !in 0 until dir.entryCount || entryIdx <= prevUnreadable) {
                    throw CorruptEdgeFileException("invalid unreadable entry index")
                }
                prevUnreadable = entryIdx
                unreadableByEntry[entryIdx] = readString(detailId)
            }

            // Validate metaWarnings and metaTargetIndex bounds so full scans catch
            // structural damage in metadata sections too.
            readMetaWarnings()
            for (m in 0 until dir.metaTargetCount) {
                val off = dir.metaTargetIndexOff + m * 20
                val targetId = readIntBE(bytes, off)
                validateStringId(targetId)
                val throwsOff = readIntBE(bytes, off + 4)
                val throwsCount = readIntBE(bytes, off + 8)
                val annoOff = readIntBE(bytes, off + 12)
                val annoCount = readIntBE(bytes, off + 16)
                validatePostingsSlice(throwsOff, throwsCount)
                validatePostingsSlice(annoOff, annoCount)
            }

            val edgesByEntry = arrayOfNulls<MutableList<ReferenceEdge>>(dir.entryCount)
            var totalDecoded = 0
            for (t in 0 until dir.targetCount) {
                val decoded = ArrayList<MatchedEdge>()
                val bucketEntryIds = IntList()
                decodeBucketWithEntryIds(t, decoded, bucketEntryIds)
                totalDecoded += decoded.size
                for (i in decoded.indices) {
                    val entryIdx = bucketEntryIds[i]
                    if (entryIdx in unreadableByEntry) {
                        throw CorruptEdgeFileException("unreadable entry carries edges")
                    }
                    val list = edgesByEntry[entryIdx] ?: ArrayList<ReferenceEdge>().also { edgesByEntry[entryIdx] = it }
                    list.add(decoded[i].edge)
                }
            }
            if (totalDecoded != dir.edgeCount) {
                throw CorruptEdgeFileException("edge count mismatch")
            }

            val result = ArrayList<Pair<String, ClassEdges>>(dir.entryCount)
            for (entryIdx in 0 until dir.entryCount) {
                val entryPath = readEntryPath(entryIdx)
                val detail = unreadableByEntry[entryIdx]
                if (detail != null) {
                    result.add(entryPath to ClassEdges.Unreadable(detail))
                } else {
                    val edges = edgesByEntry[entryIdx]?.sortedEdges() ?: emptyList()
                    result.add(entryPath to ClassEdges.Read(edges))
                }
            }
            result
        } catch (_: Exception) {
            null
        }

        private fun readUnreadableList(): List<UnreadableEntry> {
            if (dir.unreadableCount == 0) return emptyList()
            val out = ArrayList<UnreadableEntry>(dir.unreadableCount)
            var prev = -1
            for (i in 0 until dir.unreadableCount) {
                val off = dir.unreadableOff + i * 8
                val entryIdx = readIntBE(bytes, off)
                val detailId = readIntBE(bytes, off + 4)
                if (entryIdx !in 0 until dir.entryCount || entryIdx <= prev) {
                    throw CorruptEdgeFileException("bad unreadable entry index")
                }
                prev = entryIdx
                out.add(UnreadableEntry(readEntryPath(entryIdx), readString(detailId)))
            }
            return out
        }

        private fun readMetaWarnings(): List<MetaWarningEntry> {
            if (dir.metaWarningCount == 0) return emptyList()
            val out = ArrayList<MetaWarningEntry>(dir.metaWarningCount)
            var prev = -1
            for (i in 0 until dir.metaWarningCount) {
                val off = dir.metaWarningOff + i * 12
                val entryIdx = readIntBE(bytes, off)
                val codeOrd = readIntBE(bytes, off + 4)
                val messageId = readIntBE(bytes, off + 8)
                if (entryIdx !in 0 until dir.entryCount || entryIdx <= prev) {
                    throw CorruptEdgeFileException("bad metaWarning entry index")
                }
                if (codeOrd !in warningCodes.indices) {
                    throw CorruptEdgeFileException("bad metaWarning code ordinal $codeOrd")
                }
                prev = entryIdx
                val entryPath = readEntryPath(entryIdx)
                val subject = entryPath.removeSuffix(".class").replace('/', '.')
                out.add(
                    MetaWarningEntry(
                        entry = entryPath,
                        warning = Warning(warningCodes[codeOrd], readString(messageId), subject),
                    ),
                )
            }
            return out
        }

        /**
         * Edges to any of [targetOwners] in live-scan order (entry, then [ReferenceEdge.compare]),
         * with each edge's entry position in [entryIds].
         */
        private fun decodeEdgesForTargets(targetOwners: Set<String>, entryIds: IntList): List<MatchedEdge> {
            if (targetOwners.isEmpty() || dir.targetCount == 0) return emptyList()
            val out = ArrayList<MatchedEdge>()
            if (targetOwners.size == 1) {
                val targetIdx = findTargetIndex(targetOwners.first().toByteArray(Charsets.UTF_8))
                // One bucket is already in entry order.
                if (targetIdx >= 0) decodeBucketWithEntryIds(targetIdx, out, entryIds)
                return out
            } else if (targetOwners.size <= dir.targetCount / 4) {
                val matchedBuckets = IntList(targetOwners.size)
                for (owner in targetOwners) {
                    val idx = findTargetIndex(owner.toByteArray(Charsets.UTF_8))
                    if (idx >= 0) matchedBuckets.add(idx)
                }
                matchedBuckets.sort()
                for (i in 0 until matchedBuckets.size) {
                    decodeBucketWithEntryIds(matchedBuckets[i], out, entryIds)
                }
            } else {
                for (t in 0 until dir.targetCount) {
                    val strId = readIntBE(bytes, dir.targetIndexOff + t * 12)
                    if (readString(strId) in targetOwners) {
                        decodeBucketWithEntryIds(t, out, entryIds)
                    }
                }
            }
            return inEntryOrder(out, entryIds)
        }

        /** Merges edges of several buckets back into live-scan order, reordering [entryIds] to match. */
        private fun inEntryOrder(edges: List<MatchedEdge>, entryIds: IntList): List<MatchedEdge> {
            // (entry position, bucket position) packed into one long: a primitive sort, no boxing.
            val keys = LongArray(edges.size) { i -> (entryIds[i].toLong() shl 32) or i.toLong() }
            keys.sort()
            val ordered = ArrayList<MatchedEdge>(edges.size)
            entryIds.clear()
            for (key in keys) {
                entryIds.add((key ushr 32).toInt())
                ordered.add(edges[key.toInt()])
            }
            var start = 0
            while (start < ordered.size) {
                var stop = start + 1
                while (stop < ordered.size && entryIds[stop] == entryIds[start]) stop++
                if (stop - start > 1) {
                    ordered.subList(start, stop).sortWith { a, b -> ReferenceEdge.compare(a.edge, b.edge) }
                }
                start = stop
            }
            return ordered
        }

        private fun resolveMetaCandidateEntries(
            metaTarget: String?,
            wantThrows: Boolean,
            wantAnnotations: Boolean,
            unreadable: List<UnreadableEntry>,
        ): List<String> {
            if (metaTarget == null || dir.metaTargetCount == 0) return emptyList()
            val metaIdx = findMetaTargetIndex(metaTarget.toByteArray(Charsets.UTF_8))
            if (metaIdx < 0) return emptyList()
            val candidateIds = IntList()
            val off = dir.metaTargetIndexOff + metaIdx * 20
            if (wantThrows) {
                appendPostings(readIntBE(bytes, off + 4), readIntBE(bytes, off + 8), candidateIds)
            }
            if (wantAnnotations) {
                appendPostings(readIntBE(bytes, off + 12), readIntBE(bytes, off + 16), candidateIds)
            }
            if (candidateIds.size == 0) return emptyList()
            candidateIds.sort()
            val unreadablePaths = if (unreadable.isEmpty()) emptySet() else unreadable.mapTo(HashSet()) { it.entry }
            val result = ArrayList<String>(candidateIds.size)
            var last = -1
            for (i in 0 until candidateIds.size) {
                val idx = candidateIds[i]
                if (idx == last) continue
                last = idx
                val path = readEntryPath(idx)
                if (path !in unreadablePaths) result.add(path)
            }
            return result
        }

        private fun appendPostings(postingsOff: Int, count: Int, dest: IntList) {
            validatePostingsSlice(postingsOff, count)
            var prev = -1
            for (i in 0 until count) {
                val entryIdx = readIntBE(bytes, postingsOff + i * 4)
                if (entryIdx !in 0 until dir.entryCount || entryIdx <= prev) {
                    throw CorruptEdgeFileException("bad postings entry index")
                }
                prev = entryIdx
                dest.add(entryIdx)
            }
        }

        private fun validatePostingsSlice(postingsOff: Int, count: Int) {
            if (count < 0) throw CorruptEdgeFileException("negative postings count")
            if (count == 0) return
            val byteLen = count.toLong() * 4L
            if (postingsOff < dir.metaPostingsOff ||
                (postingsOff - dir.metaPostingsOff) % 4 != 0 ||
                postingsOff.toLong() + byteLen > dir.sectionEndOff.toLong()
            ) {
                throw CorruptEdgeFileException("postings slice out of range")
            }
        }

        /** Binary search in `targetIndex` comparing raw UTF-8 bytes directly (zero allocations). */
        private fun findTargetIndex(queryUtf8: ByteArray): Int {
            var lo = 0
            var hi = dir.targetCount - 1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                val strId = readIntBE(bytes, dir.targetIndexOff + mid * 12)
                val cmp = compareStringUtf8(strId, queryUtf8)
                when {
                    cmp < 0 -> lo = mid + 1
                    cmp > 0 -> hi = mid - 1
                    else -> return mid
                }
            }
            return -1
        }

        /** Binary search in `metaTargetIndex` comparing raw UTF-8 bytes directly (zero allocations). */
        private fun findMetaTargetIndex(queryUtf8: ByteArray): Int {
            var lo = 0
            var hi = dir.metaTargetCount - 1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                val strId = readIntBE(bytes, dir.metaTargetIndexOff + mid * 20)
                val cmp = compareStringUtf8(strId, queryUtf8)
                when {
                    cmp < 0 -> lo = mid + 1
                    cmp > 0 -> hi = mid - 1
                    else -> return mid
                }
            }
            return -1
        }

        private fun decodeBucket(targetIdx: Int, dest: MutableList<MatchedEdge>) {
            decodeBucketWithEntryIds(targetIdx, dest, null)
        }

        private fun decodeBucketWithEntryIds(
            targetIdx: Int,
            dest: MutableList<MatchedEdge>,
            entryIdsOut: IntList?,
        ) {
            val slot = dir.targetIndexOff + targetIdx * 12
            val toOwnerId = readIntBE(bytes, slot)
            val bucketOff = readIntBE(bytes, slot + 4)
            val bucketCount = readIntBE(bytes, slot + 8)
            val bucketEnd = if (targetIdx + 1 < dir.targetCount) {
                readIntBE(bytes, dir.targetIndexOff + (targetIdx + 1) * 12 + 4)
            } else {
                dir.metaTargetIndexOff
            }
            if (bucketCount <= 0 || bucketOff < dir.edgeDataOff || bucketEnd < bucketOff || bucketEnd > dir.metaTargetIndexOff) {
                throw CorruptEdgeFileException("invalid target bucket range")
            }
            val toOwner = readString(toOwnerId)
            val reader = ByteReader(bytes, bucketEnd, bucketOff)
            repeat(bucketCount) {
                val entryIdx = reader.varint()
                if (entryIdx !in 0 until dir.entryCount) {
                    throw CorruptEdgeFileException("edge entryIdx out of range")
                }
                val entrySlot = dir.entryTableOff + entryIdx * 12
                val entryPath = readString(readIntBE(bytes, entrySlot))
                val fromClassCode = readIntBE(bytes, entrySlot + 4)
                if (fromClassCode <= 0) {
                    throw CorruptEdgeFileException("missing fromClass on entry with edges")
                }
                val fromClass = readString(fromClassCode - 1)
                val sourceFileCode = readIntBE(bytes, entrySlot + 8)
                val sourceFile = if (sourceFileCode == 0) null else readString(sourceFileCode - 1)

                val fromMember = readString(reader.varint())
                val fromDescriptor = readString(reader.varint())
                val toMemberCode = reader.varint()
                val toMember = if (toMemberCode == 0) null else readString(toMemberCode - 1)
                val toDescCode = reader.varint()
                val toDescriptor = if (toDescCode == 0) null else readString(toDescCode - 1)
                val kindOrd = reader.byte().toInt() and 0xff
                if (kindOrd !in kinds.indices) {
                    throw CorruptEdgeFileException("invalid edge kind $kindOrd")
                }
                val lineCode = reader.varint()
                if (lineCode < 0) {
                    throw CorruptEdgeFileException("negative line code")
                }
                entryIdsOut?.add(entryIdx)
                dest.add(
                    MatchedEdge(
                        entry = entryPath,
                        edge = ReferenceEdge(
                            fromClass = fromClass,
                            fromMember = fromMember,
                            fromDescriptor = fromDescriptor,
                            toOwner = toOwner,
                            toMember = toMember,
                            toDescriptor = toDescriptor,
                            kind = kinds[kindOrd],
                            line = if (lineCode == 0) null else lineCode - 1,
                            sourceFile = sourceFile,
                        ),
                    ),
                )
            }
            if (reader.position() != bucketEnd) {
                throw CorruptEdgeFileException("bucket trailing bytes")
            }
        }

        private fun readEntryPath(entryIdx: Int): String =
            readString(readIntBE(bytes, dir.entryTableOff + entryIdx * 12))

        private fun validateStringId(id: Int) {
            if (id !in 0 until dir.stringCount) {
                throw CorruptEdgeFileException("string id out of range: $id")
            }
            val start = readIntBE(bytes, dir.stringOffsetsOff + id * 4)
            val stop = readIntBE(bytes, dir.stringOffsetsOff + (id + 1) * 4)
            if (start < 0 || stop < start || stop > dir.stringPoolLen) {
                throw CorruptEdgeFileException("invalid string bounds for id $id")
            }
        }

        private fun readString(id: Int): String {
            if (id !in 0 until dir.stringCount) {
                throw CorruptEdgeFileException("string id out of range: $id")
            }
            val start = readIntBE(bytes, dir.stringOffsetsOff + id * 4)
            val stop = readIntBE(bytes, dir.stringOffsetsOff + (id + 1) * 4)
            if (start < 0 || stop < start || stop > dir.stringPoolLen) {
                throw CorruptEdgeFileException("invalid string bounds for id $id")
            }
            return String(bytes, dir.stringPoolOff + start, stop - start, Charsets.UTF_8)
        }

        private fun compareStringUtf8(id: Int, queryUtf8: ByteArray): Int {
            if (id !in 0 until dir.stringCount) {
                throw CorruptEdgeFileException("string id out of range: $id")
            }
            val start = readIntBE(bytes, dir.stringOffsetsOff + id * 4)
            val stop = readIntBE(bytes, dir.stringOffsetsOff + (id + 1) * 4)
            if (start < 0 || stop < start || stop > dir.stringPoolLen) {
                throw CorruptEdgeFileException("invalid string bounds for id $id")
            }
            return Arrays.compareUnsigned(
                bytes,
                dir.stringPoolOff + start,
                dir.stringPoolOff + stop,
                queryUtf8,
                0,
                queryUtf8.size,
            )
        }
    }

    /** Internal signal that an `.edges` file has corrupt internal structure. */
    private class CorruptEdgeFileException(message: String) : IOException(message)

    // -- v2 index builder & deterministic writer ----------------------------------

    /**
     * Collects one artifact's classes in primitive arrays during a live scan, then
     * serialises a deterministic v2 indexed `.edges` file via a stable counting sort
     * on `toOwner`.
     */
    private class IndexBuilder(expectedEntries: Int) {
        private val stringIds = HashMap<String, Int>(maxOf(64, expectedEntries * 4))
        private val stringList = ArrayList<String>(maxOf(64, expectedEntries * 4))

        private val entryPathIds = IntList(maxOf(16, expectedEntries))
        private val entryFromClassPlus1 = IntList(maxOf(16, expectedEntries))
        private val entrySourceFilePlus1 = IntList(maxOf(16, expectedEntries))

        private val unreadableEntryIds = IntList()
        private val unreadableDetailIds = IntList()
        private val metaWarningEntryIds = IntList()
        private val metaWarningCodeOrds = IntList()
        private val metaWarningMessageIds = IntList()

        // Flat per-edge primitive columns (zero boxed objects for multi-million-edge artifacts).
        private val edgeToOwnerIds = IntList()
        private val edgeEntryIds = IntList()
        private val edgeFromMemberIds = IntList()
        private val edgeFromDescIds = IntList()
        private val edgeToMemberPlus1 = IntList()
        private val edgeToDescPlus1 = IntList()
        private val edgeKindOrds = ByteList()
        private val edgeLineCodes = IntList()

        // Metadata postings accumulated per target type string ID.
        private val throwsByTarget = HashMap<Int, IntList>()
        private val annosByTarget = HashMap<Int, IntList>()

        private fun intern(value: String): Int {
            val existing = stringIds[value]
            if (existing != null) return existing
            val id = stringList.size
            stringList.add(value)
            stringIds[value] = id
            return id
        }

        fun addEntry(entry: String, result: ClassEdges, scanData: ClassScanData?) {
            val entryIdx = entryPathIds.size
            entryPathIds.add(intern(entry))
            when (result) {
                is ClassEdges.Unreadable -> {
                    entryFromClassPlus1.add(0)
                    entrySourceFilePlus1.add(0)
                    unreadableEntryIds.add(entryIdx)
                    unreadableDetailIds.add(intern(result.detail))
                }
                is ClassEdges.Read -> {
                    val edges = result.edges
                    val first = edges.firstOrNull()
                    entryFromClassPlus1.add(if (first == null) 0 else intern(first.fromClass) + 1)
                    entrySourceFilePlus1.add(if (first?.sourceFile == null) 0 else intern(first.sourceFile!!) + 1)
                    for (edge in edges) {
                        edgeToOwnerIds.add(intern(edge.toOwner))
                        edgeEntryIds.add(entryIdx)
                        edgeFromMemberIds.add(intern(edge.fromMember))
                        edgeFromDescIds.add(intern(edge.fromDescriptor))
                        edgeToMemberPlus1.add(if (edge.toMember == null) 0 else intern(edge.toMember!!) + 1)
                        edgeToDescPlus1.add(if (edge.toDescriptor == null) 0 else intern(edge.toDescriptor!!) + 1)
                        edgeKindOrds.add(edge.kind.ordinal.toByte())
                        edgeLineCodes.add(edge.line?.let { it + 1 } ?: 0)
                    }
                    if (scanData != null) {
                        val warning = scanData.metaWarning
                        if (warning != null) {
                            metaWarningEntryIds.add(entryIdx)
                            metaWarningCodeOrds.add(warning.code.ordinal)
                            metaWarningMessageIds.add(intern(warning.message))
                        }
                        for (t in scanData.throwsTypes) {
                            val tid = intern(t)
                            throwsByTarget.getOrPut(tid) { IntList(4) }.add(entryIdx)
                        }
                        for (a in scanData.annotationTypes) {
                            val aid = intern(a)
                            annosByTarget.getOrPut(aid) { IntList(4) }.add(entryIdx)
                        }
                    }
                }
            }
        }

        fun writeTo(key: Key, rawOut: OutputStream) {
            val stringCount = stringList.size
            val utf8Strings = Array(stringCount) { i -> stringList[i].toByteArray(Charsets.UTF_8) }
            val stringOffsets = IntArray(stringCount + 1)
            var poolSize = 0
            for (i in 0 until stringCount) {
                stringOffsets[i] = poolSize
                poolSize += utf8Strings[i].size
            }
            stringOffsets[stringCount] = poolSize

            // 1. Collect and sort distinct toOwner string IDs by unsigned UTF-8 byte order.
            val edgeCount = edgeToOwnerIds.size
            val rankByStrId = IntArray(stringCount) { -1 }
            val distinctTargetIds = IntList()
            for (e in 0 until edgeCount) {
                val sid = edgeToOwnerIds[e]
                if (rankByStrId[sid] == -1) {
                    rankByStrId[sid] = 0
                    distinctTargetIds.add(sid)
                }
            }
            val sortedTargetIds = distinctTargetIds.toArray().boxedSortByUtf8(utf8Strings)
            val targetCount = sortedTargetIds.size
            for (t in 0 until targetCount) {
                rankByStrId[sortedTargetIds[t]] = t
            }

            // 2. Stable counting sort of all edges into target buckets (preserves entry + class order).
            val bucketCounts = IntArray(targetCount)
            for (e in 0 until edgeCount) {
                bucketCounts[rankByStrId[edgeToOwnerIds[e]]]++
            }
            val bucketStarts = IntArray(targetCount)
            var edgeCursor = 0
            for (t in 0 until targetCount) {
                bucketStarts[t] = edgeCursor
                edgeCursor += bucketCounts[t]
            }
            val writeCursor = bucketStarts.copyOf()
            val edgeOrder = IntArray(edgeCount)
            for (e in 0 until edgeCount) {
                val rank = rankByStrId[edgeToOwnerIds[e]]
                edgeOrder[writeCursor[rank]++] = e
            }

            // 3. Encode edgeData bytes so we know exact bucket offsets before writing the directory.
            val edgeDataBuf = ByteArrayOutputStream(maxOf(64, edgeCount * 10))
            val bucketRelOffsets = IntArray(targetCount)
            for (t in 0 until targetCount) {
                bucketRelOffsets[t] = edgeDataBuf.size()
                val start = bucketStarts[t]
                val count = bucketCounts[t]
                for (i in start until start + count) {
                    val e = edgeOrder[i]
                    writeVarint(edgeDataBuf, edgeEntryIds[e])
                    writeVarint(edgeDataBuf, edgeFromMemberIds[e])
                    writeVarint(edgeDataBuf, edgeFromDescIds[e])
                    writeVarint(edgeDataBuf, edgeToMemberPlus1[e])
                    writeVarint(edgeDataBuf, edgeToDescPlus1[e])
                    edgeDataBuf.write(edgeKindOrds[e].toInt() and 0xff)
                    writeVarint(edgeDataBuf, edgeLineCodes[e])
                }
            }
            val edgeDataBytes = edgeDataBuf.toByteArray()

            // 4. Collect and sort metadata target string IDs by unsigned UTF-8 byte order.
            val metaTargetSet = HashSet<Int>(throwsByTarget.size + annosByTarget.size)
            metaTargetSet.addAll(throwsByTarget.keys)
            metaTargetSet.addAll(annosByTarget.keys)
            val sortedMetaTargetIds = metaTargetSet.toIntArray().boxedSortByUtf8(utf8Strings)
            val metaTargetCount = sortedMetaTargetIds.size

            // 5. Compute header bytes and every section's exact absolute file offset.
            val headerBuf = ByteArrayOutputStream(256)
            headerBuf.write(MAGIC)
            writeVarint(headerBuf, FORMAT_VERSION)
            writeRawString(headerBuf, key.identity)
            writeRawString(headerBuf, extractorStamp)
            writeVarlong(headerBuf, key.size)
            writeVarlong(headerBuf, key.mtime)
            val headerBytes = headerBuf.toByteArray()

            val entryCount = entryPathIds.size
            val unreadableCount = unreadableEntryIds.size
            val metaWarningCount = metaWarningEntryIds.size

            val dirOff = headerBytes.size
            val stringOffsetsOff = dirOff + DIR_BYTES
            val stringPoolOff = stringOffsetsOff + (stringCount + 1) * 4
            val entryTableOff = stringPoolOff + poolSize
            val unreadableOff = entryTableOff + entryCount * 12
            val metaWarningOff = unreadableOff + unreadableCount * 8
            val targetIndexOff = metaWarningOff + metaWarningCount * 12
            val edgeDataOff = targetIndexOff + targetCount * 12
            val metaTargetIndexOff = edgeDataOff + edgeDataBytes.size
            val metaPostingsOff = metaTargetIndexOff + metaTargetCount * 20

            // Compute exact postings offsets for each metadata target.
            var totalPostingInts = 0
            for (tid in sortedMetaTargetIds) {
                totalPostingInts += (throwsByTarget[tid]?.size ?: 0) + (annosByTarget[tid]?.size ?: 0)
            }
            val sectionEndOff = metaPostingsOff + totalPostingInts * 4

            // 6. Stream everything through CRC32, then append the 8-byte CRC32 trailer.
            val crc = CRC32()
            val out = object : OutputStream() {
                override fun write(b: Int) {
                    crc.update(b)
                    rawOut.write(b)
                }

                override fun write(b: ByteArray, off: Int, len: Int) {
                    crc.update(b, off, len)
                    rawOut.write(b, off, len)
                }
            }

            out.write(headerBytes)
            // Directory (17 Int32s = 68 bytes)
            writeIntBE(out, stringCount)
            writeIntBE(out, stringOffsetsOff)
            writeIntBE(out, stringPoolOff)
            writeIntBE(out, entryCount)
            writeIntBE(out, entryTableOff)
            writeIntBE(out, unreadableCount)
            writeIntBE(out, unreadableOff)
            writeIntBE(out, metaWarningCount)
            writeIntBE(out, metaWarningOff)
            writeIntBE(out, edgeCount)
            writeIntBE(out, targetCount)
            writeIntBE(out, targetIndexOff)
            writeIntBE(out, edgeDataOff)
            writeIntBE(out, metaTargetCount)
            writeIntBE(out, metaTargetIndexOff)
            writeIntBE(out, metaPostingsOff)
            writeIntBE(out, sectionEndOff)

            // String offsets + string pool
            for (off in stringOffsets) writeIntBE(out, off)
            for (utf8 in utf8Strings) out.write(utf8)

            // Entry table
            for (e in 0 until entryCount) {
                writeIntBE(out, entryPathIds[e])
                writeIntBE(out, entryFromClassPlus1[e])
                writeIntBE(out, entrySourceFilePlus1[e])
            }

            // Unreadable table
            for (i in 0 until unreadableCount) {
                writeIntBE(out, unreadableEntryIds[i])
                writeIntBE(out, unreadableDetailIds[i])
            }

            // Meta warnings table
            for (i in 0 until metaWarningCount) {
                writeIntBE(out, metaWarningEntryIds[i])
                writeIntBE(out, metaWarningCodeOrds[i])
                writeIntBE(out, metaWarningMessageIds[i])
            }

            // Target index
            for (t in 0 until targetCount) {
                writeIntBE(out, sortedTargetIds[t])
                writeIntBE(out, edgeDataOff + bucketRelOffsets[t])
                writeIntBE(out, bucketCounts[t])
            }

            // Edge data
            out.write(edgeDataBytes)

            // Meta target index
            var postingsCursor = metaPostingsOff
            for (tid in sortedMetaTargetIds) {
                val throwsList = throwsByTarget[tid]
                val throwsCount = throwsList?.size ?: 0
                val throwsOff = if (throwsCount == 0) 0 else postingsCursor
                postingsCursor += throwsCount * 4

                val annoList = annosByTarget[tid]
                val annoCount = annoList?.size ?: 0
                val annoOff = if (annoCount == 0) 0 else postingsCursor
                postingsCursor += annoCount * 4

                writeIntBE(out, tid)
                writeIntBE(out, throwsOff)
                writeIntBE(out, throwsCount)
                writeIntBE(out, annoOff)
                writeIntBE(out, annoCount)
            }

            // Meta postings
            for (tid in sortedMetaTargetIds) {
                throwsByTarget[tid]?.let { list ->
                    for (i in 0 until list.size) writeIntBE(out, list[i])
                }
                annosByTarget[tid]?.let { list ->
                    for (i in 0 until list.size) writeIntBE(out, list[i])
                }
            }

            // Trailer outside CRC
            val value = crc.value
            val trailer = ByteArray(TRAILER_BYTES) { i -> (value ushr (8 * (TRAILER_BYTES - 1 - i))).toByte() }
            rawOut.write(trailer)
            rawOut.flush()
        }
    }

    /** Sequential reader over a verified byte slice (header and edge buckets). */
    private class ByteReader(
        private val bytes: ByteArray,
        private val end: Int,
        private var pos: Int = 0,
    ) {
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

        fun position(): Int = pos
    }

    /** Growable primitive `Int` list — avoids boxing millions of integers during cold writes. */
    private class IntList(initialCapacity: Int = 16) {
        private var data = IntArray(maxOf(4, initialCapacity))
        var size: Int = 0
            private set

        fun add(value: Int) {
            if (size == data.size) data = data.copyOf(data.size * 2)
            data[size++] = value
        }

        operator fun get(index: Int): Int = data[index]

        fun clear() {
            size = 0
        }

        fun sort() {
            if (size > 1) Arrays.sort(data, 0, size)
        }

        fun toArray(): IntArray = data.copyOf(size)
    }

    /** Growable primitive `Byte` list. */
    private class ByteList(initialCapacity: Int = 16) {
        private var data = ByteArray(maxOf(4, initialCapacity))
        var size: Int = 0
            private set

        fun add(value: Byte) {
            if (size == data.size) data = data.copyOf(data.size * 2)
            data[size++] = value
        }

        operator fun get(index: Int): Byte = data[index]
    }

    internal companion object {
        /** The opt-in switch: `1`/`true`/`yes`/`on` enable the cache. */
        const val ENV_INDEX_CACHE: String = "JDX_INDEX_CACHE"

        const val FORMAT_VERSION: Int = 2
        private val MAGIC = byteArrayOf('J'.code.toByte(), 'D'.code.toByte(), 'X'.code.toByte(), 'E'.code.toByte())
        private val CLASS_SUFFIX = ".class".toByteArray(Charsets.US_ASCII)
        private const val TRAILER_BYTES = 8
        private const val DIR_FIELDS = 17
        private const val DIR_BYTES = DIR_FIELDS * 4
        private const val MAX_FILE_BYTES: Long = (Int.MAX_VALUE - 16).toLong()

        /**
         * The classes that decide what a cache file holds: the extractor and edge model, and
         * (for stored metadata warnings) [AsmClassReader], the name and descriptor parsers
         * that reject a class, and ASM's `ClassReader`, which rules on class versions.
         */
        internal val stampedClassNames: List<String> = listOf(
            ReferenceExtractor::class.java.name,
            ReferenceEdge::class.java.name,
            ReferenceKind::class.java.name,
            WarningCode::class.java.name,
            AsmClassReader::class.java.name,
            JvmDescriptor::class.java.name,
            TypeName.ClassType::class.java.name,
            "dev.jdx.core.model.TypeNameKt", // typeNameFromBinaryName
            "dev.jdx.core.model.ScalaNamesKt", // splitNestingSegments: which `$` names are nameable
            ScalaNames::class.java.name, // the operator words that split relies on
            ClassReader::class.java.name,
        )

        /** The class-file bytes of [className], or `null` when this build does not carry them. */
        internal fun stampedBytes(className: String): ByteArray? = runCatching {
            EdgeCache::class.java.getResourceAsStream("/${className.replace('.', '/')}.class")?.use { it.readBytes() }
        }.getOrNull()

        /**
         * Hash of the class files in [stampedClassNames]: a jdx build whose extraction or
         * warnings differ never reads an older build's cache, without anyone remembering to
         * bump [FORMAT_VERSION].
         */
        val extractorStamp: String by lazy {
            val combined = ByteArrayOutputStream()
            for (name in stampedClassNames) {
                val bytes = stampedBytes(name)
                combined.write((bytes?.let { ArtifactHash.sha256Hex(it) } ?: "unknown:$name").toByteArray())
            }
            ArtifactHash.shortHashHex(combined.toByteArray())
        }

        /** Whether [value] (an env value) switches the cache on. */
        fun isEnabled(value: String?): Boolean =
            value != null && value.trim().lowercase() in setOf("1", "true", "yes", "on")

        /** A `*.tmp` older than this is a write that died mid-way (a live write is seconds old). */
        const val ABANDONED_TMP_MILLIS: Long = 60 * 60 * 1000L

        /**
         * Validates the 17-field section directory at [dirOff] in O(1): every section is
         * contiguous, in bounds, non-overlapping, and ends at exactly [end].
         */
        internal fun parseDirectory(bytes: ByteArray, dirOff: Int, end: Int): Directory? {
            if (dirOff < 0 || dirOff.toLong() + DIR_BYTES > end.toLong()) return null
            val stringCount = readIntBE(bytes, dirOff)
            val stringOffsetsOff = readIntBE(bytes, dirOff + 4)
            val stringPoolOff = readIntBE(bytes, dirOff + 8)
            val entryCount = readIntBE(bytes, dirOff + 12)
            val entryTableOff = readIntBE(bytes, dirOff + 16)
            val unreadableCount = readIntBE(bytes, dirOff + 20)
            val unreadableOff = readIntBE(bytes, dirOff + 24)
            val metaWarningCount = readIntBE(bytes, dirOff + 28)
            val metaWarningOff = readIntBE(bytes, dirOff + 32)
            val edgeCount = readIntBE(bytes, dirOff + 36)
            val targetCount = readIntBE(bytes, dirOff + 40)
            val targetIndexOff = readIntBE(bytes, dirOff + 44)
            val edgeDataOff = readIntBE(bytes, dirOff + 48)
            val metaTargetCount = readIntBE(bytes, dirOff + 52)
            val metaTargetIndexOff = readIntBE(bytes, dirOff + 56)
            val metaPostingsOff = readIntBE(bytes, dirOff + 60)
            val sectionEndOff = readIntBE(bytes, dirOff + 64)

            if (stringCount < 0 || entryCount < 0 || edgeCount < 0 || targetCount < 0 || metaTargetCount < 0) return null
            if (unreadableCount !in 0..entryCount || metaWarningCount !in 0..entryCount) return null
            if (stringOffsetsOff.toLong() != dirOff.toLong() + DIR_BYTES) return null
            if (stringPoolOff.toLong() != stringOffsetsOff.toLong() + (stringCount.toLong() + 1L) * 4L) return null
            if (entryTableOff < stringPoolOff) return null
            val stringPoolLen = entryTableOff - stringPoolOff
            if (unreadableOff.toLong() != entryTableOff.toLong() + entryCount.toLong() * 12L) return null
            if (metaWarningOff.toLong() != unreadableOff.toLong() + unreadableCount.toLong() * 8L) return null
            if (targetIndexOff.toLong() != metaWarningOff.toLong() + metaWarningCount.toLong() * 12L) return null
            if (edgeDataOff.toLong() != targetIndexOff.toLong() + targetCount.toLong() * 12L) return null
            if (metaTargetIndexOff < edgeDataOff) return null
            if (metaPostingsOff.toLong() != metaTargetIndexOff.toLong() + metaTargetCount.toLong() * 20L) return null
            if (sectionEndOff < metaPostingsOff || (sectionEndOff - metaPostingsOff) % 4 != 0) return null
            if (sectionEndOff != end) return null

            if (readIntBE(bytes, stringOffsetsOff) != 0) return null
            if (readIntBE(bytes, stringOffsetsOff + stringCount * 4) != stringPoolLen) return null
            if (targetCount == 0 && metaTargetIndexOff != edgeDataOff) return null
            if (targetCount > 0 && readIntBE(bytes, targetIndexOff + 4) != edgeDataOff) return null

            return Directory(
                stringCount = stringCount,
                stringOffsetsOff = stringOffsetsOff,
                stringPoolOff = stringPoolOff,
                stringPoolLen = stringPoolLen,
                entryCount = entryCount,
                entryTableOff = entryTableOff,
                unreadableCount = unreadableCount,
                unreadableOff = unreadableOff,
                metaWarningCount = metaWarningCount,
                metaWarningOff = metaWarningOff,
                edgeCount = edgeCount,
                targetCount = targetCount,
                targetIndexOff = targetIndexOff,
                edgeDataOff = edgeDataOff,
                metaTargetCount = metaTargetCount,
                metaTargetIndexOff = metaTargetIndexOff,
                metaPostingsOff = metaPostingsOff,
                sectionEndOff = sectionEndOff,
            )
        }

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
            val end = bytes.size - TRAILER_BYTES
            val reader = try {
                if (bytes.size < MAGIC.size + TRAILER_BYTES) return "corrupt"
                val crc = CRC32()
                crc.update(bytes, 0, end)
                if (crc.value != readLongBE(bytes, end)) return "corrupt"
                ByteReader(bytes, end).also { r -> for (b in MAGIC) if (r.byte() != b) return "corrupt" }
            } catch (_: Exception) {
                return "corrupt"
            }
            val header = try {
                val format = reader.varint()
                if (format != FORMAT_VERSION) return "format version $format"
                val identity = reader.rawString()
                val stamp = reader.rawString()
                val size = reader.varlong()
                val mtime = reader.varlong()
                if (parseDirectory(bytes, reader.position(), end) == null) return "corrupt"
                Triple(identity, stamp, size to mtime)
            } catch (_: Exception) {
                return "corrupt"
            }
            val (identity, stamp, stat) = header
            if (Key(identity, stat.first, stat.second).fileName != name) return "name does not match its identity"
            if (stamp != extractorStamp) return "other jdx extractor"
            return sourceStaleReason(identity, stat.first, stat.second)
        }

        /** How much of an `.edges` file [isLive] reads: the header only, never the body. */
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
                val reader = ByteReader(bytes, bytes.size)
                var ok = MAGIC.all { reader.byte() == it } && reader.varint() == FORMAT_VERSION
                if (ok) {
                    val identity = reader.rawString()
                    val stamp = reader.rawString()
                    val size = reader.varlong()
                    val mtime = reader.varlong()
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

        private fun readIntBE(bytes: ByteArray, offset: Int): Int =
            ((bytes[offset].toInt() and 0xff) shl 24) or
                ((bytes[offset + 1].toInt() and 0xff) shl 16) or
                ((bytes[offset + 2].toInt() and 0xff) shl 8) or
                (bytes[offset + 3].toInt() and 0xff)

        private fun readLongBE(bytes: ByteArray, offset: Int): Long {
            var value = 0L
            for (i in 0 until 8) {
                value = (value shl 8) or (bytes[offset + i].toLong() and 0xff)
            }
            return value
        }

        private fun writeIntBE(out: OutputStream, value: Int) {
            out.write((value ushr 24) and 0xff)
            out.write((value ushr 16) and 0xff)
            out.write((value ushr 8) and 0xff)
            out.write(value and 0xff)
        }

        private fun writeVarint(out: OutputStream, value: Int) = writeVarlong(out, value.toLong())

        private fun writeVarlong(out: OutputStream, value: Long) {
            var v = value
            while (v and 0x7fL.inv() != 0L) {
                out.write(((v and 0x7f) or 0x80).toInt())
                v = v ushr 7
            }
            out.write(v.toInt())
        }

        private fun writeRawString(out: OutputStream, value: String) {
            val bytes = value.toByteArray(Charsets.UTF_8)
            writeVarint(out, bytes.size)
            out.write(bytes)
        }

        /** Sorts string IDs by their unsigned UTF-8 byte sequence (matches [Arrays.compareUnsigned] binary search). */
        private fun IntArray.boxedSortByUtf8(utf8Strings: Array<ByteArray>): IntArray {
            val boxed = Array(size) { this[it] }
            Arrays.sort(boxed) { a, b -> Arrays.compareUnsigned(utf8Strings[a], utf8Strings[b]) }
            return IntArray(size) { boxed[it] }
        }
    }
}

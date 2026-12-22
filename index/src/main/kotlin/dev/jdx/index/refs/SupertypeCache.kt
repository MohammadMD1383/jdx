package dev.jdx.index.refs

import dev.jdx.core.model.TypeKind
import dev.jdx.index.artifact.ArtifactKind
import dev.jdx.index.artifact.ArtifactRoot
import dev.jdx.index.asm.AsmClassReader
import dev.jdx.index.asm.ClassReadResult
import org.objectweb.asm.ClassReader
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.zip.CRC32

/**
 * What the workspace-wide walks need to know about one class without parsing it.
 *
 * [supers] are the direct supertypes' binary names as the class header declares them and
 * [kind] is its [TypeKind]; both are `null` when [AsmClassReader] cannot load the class
 * (unreadable, corrupt, too new, unnameable). A live walk warns when it loads such a class,
 * and a header that reads fine does not prove the class loads (issue #355).
 * [lambdaInterfaces] are the functional interfaces of its [LambdaExtractor] sites, distinct
 * and in site order; `null` when not known (unreadable bytes, or a JDK class, whose lambdas
 * are never reported). It does not depend on whether the class loads.
 */
internal class ClassRow(
    val supers: List<String>?,
    val kind: TypeKind?,
    val lambdaInterfaces: List<String>?,
)

/**
 * Opt-in on-disk table of every class in an artifact: one [ClassRow] each (direct
 * supertypes since issue #242, slice of #5; kind and lambda interfaces since #356).
 *
 * `hierarchy --down` uses it as a pre-filter: only a class that can reach the target
 * through these edges (or whose edges are unknown) is fully parsed, and only a class with
 * a matching lambda is read for its lambda rows. `search` takes kinds from it. The files
 * live next to the reference-edge files (`<cache-dir>/index/edges/<id>.supers`) and share
 * [EdgeCache.Key]'s identity and size/mtime invalidation and [EdgeCache.extractorStamp]
 * (which covers the reader's verdicts), plus a format version and a CRC32 trailer; any
 * mismatch or IO error is a miss that rescans live. `jdx cache clear` removes them with the
 * edges directory and `cache gc` sweeps stale ones with the edge files' rules
 * ([staleReason], issue #246); the daemon's indexed count only looks at `*.edges` files.
 *
 * Layout after the header: a string pool (count, then length-prefixed UTF-8), then one row
 * per class (name id, supertype ids or -1, kind ordinal or -1, lambda interface ids or -1).
 */
internal class SupertypeCache(private val dir: Path) {

    fun fileFor(key: EdgeCache.Key): Path = dir.resolve(key.fileName.removeSuffix(".edges") + ".supers")

    /**
     * Binary name -> [ClassRow] for every class entry of [root]. Served from the cache file
     * when it is valid for [key], else read live from the classes and written for next time.
     */
    fun rows(root: ArtifactRoot, key: EdgeCache.Key): Map<String, ClassRow> {
        read(key)?.let { return it }
        val live = LinkedHashMap<String, ClassRow>()
        for (entry in root.classEntryPaths()) {
            val binary = entry.removeSuffix(".class").replace('/', '.')
            live[binary] = readRow(root, entry, binary)
        }
        write(key, live)
        return live
    }

    private fun readRow(root: ArtifactRoot, entry: String, binary: String): ClassRow {
        val bytes = try {
            root.openClass(entry).use { it.readBytes() }
        } catch (_: Exception) {
            return UNKNOWN
        }
        val lambdaInterfaces = if (root.kind == ArtifactKind.JRT) {
            null
        } else {
            LambdaExtractor.extract(bytes).map { it.interfaceBinary }.distinct()
        }
        val read = AsmClassReader.read(bytes, binary)
        if (read !is ClassReadResult.Ok) return ClassRow(null, null, lambdaInterfaces)
        val header = ClassReader(bytes)
        val supers = listOfNotNull(header.superName) + header.interfaces
        return ClassRow(supers.map { it.replace('/', '.') }, read.info.kind, lambdaInterfaces)
    }

    /** The rows cached for [key], or `null` when there is no valid file. Never scans. */
    internal fun read(key: EdgeCache.Key): Map<String, ClassRow>? = try {
        val file = fileFor(key)
        if (Files.isRegularFile(file)) decode(Files.readAllBytes(file), key) else null
    } catch (_: Exception) {
        null
    }

    private fun decode(bytes: ByteArray, key: EdgeCache.Key): Map<String, ClassRow>? {
        if (bytes.size < TRAILER_BYTES) return null
        val end = bytes.size - TRAILER_BYTES
        val crc = CRC32()
        crc.update(bytes, 0, end)
        if (crc.value != ByteBuffer.wrap(bytes).getLong(end)) return null
        val header = DataInputStream(bytes.inputStream(0, end))
        if (header.readInt() != MAGIC || header.readInt() != FORMAT_VERSION) return null
        if (header.readUTF() != key.identity || header.readUTF() != EdgeCache.extractorStamp) return null
        if (header.readLong() != key.size || header.readLong() != key.mtime) return null
        val body = ByteBuffer.wrap(bytes, end - header.available(), header.available())
        val pool = Array(body.getInt()) {
            val length = body.getInt()
            val at = body.position()
            body.position(at + length)
            String(bytes, at, length, Charsets.UTF_8)
        }
        val count = body.getInt()
        val rows = HashMap<String, ClassRow>(count * 2)
        repeat(count) {
            val binary = pool[body.getInt()]
            val supers = readIds(body, pool)
            val kindOrdinal = body.getInt()
            val kind = if (kindOrdinal == NONE) null else KINDS[kindOrdinal]
            rows[binary] = ClassRow(supers, kind, readIds(body, pool))
        }
        return if (body.hasRemaining()) null else rows
    }

    private fun readIds(body: ByteBuffer, pool: Array<String>): List<String>? =
        when (val count = body.getInt()) {
            NONE -> null
            0 -> emptyList()
            else -> List(count) { pool[body.getInt()] }
        }

    private fun write(key: EdgeCache.Key, entries: Map<String, ClassRow>) {
        var tmp: Path? = null
        try {
            val body = encode(key, entries)
            val crc = CRC32().apply { update(body) }.value
            val trailer = ByteBuffer.allocate(TRAILER_BYTES).putLong(crc).array()
            Files.createDirectories(dir)
            val target = fileFor(key)
            tmp = Files.createTempFile(dir, target.fileName.toString(), ".tmp")
            Files.write(tmp, body + trailer)
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (_: Exception) {
            // Best effort: an unwritable cache is simply a miss next time.
        } finally {
            tmp?.let { runCatching { Files.deleteIfExists(it) } }
        }
    }

    private fun encode(key: EdgeCache.Key, entries: Map<String, ClassRow>): ByteArray {
        val pool = LinkedHashMap<String, Int>()
        val rows = ByteArrayOutputStream()
        val out = DataOutputStream(rows)
        fun id(name: String): Int = pool.getOrPut(name) { pool.size }
        fun writeIds(names: List<String>?) {
            out.writeInt(names?.size ?: NONE)
            names?.forEach { out.writeInt(id(it)) }
        }
        for ((binary, exact) in entries) {
            // A name UTF-8 cannot hold (a lone surrogate) would come back as another name:
            // such a class is stored as unknown, which keeps it on the live path.
            val names = exact.supers.orEmpty() + exact.lambdaInterfaces.orEmpty()
            val row = if (names.all(::survivesUtf8)) exact else UNKNOWN
            out.writeInt(id(binary))
            writeIds(row.supers)
            out.writeInt(row.kind?.ordinal ?: NONE)
            writeIds(row.lambdaInterfaces)
        }
        val buffer = ByteArrayOutputStream()
        DataOutputStream(buffer).use { file ->
            file.writeInt(MAGIC)
            file.writeInt(FORMAT_VERSION)
            file.writeUTF(key.identity)
            file.writeUTF(EdgeCache.extractorStamp)
            file.writeLong(key.size)
            file.writeLong(key.mtime)
            file.writeInt(pool.size)
            for (name in pool.keys) {
                val utf8 = name.toByteArray(Charsets.UTF_8)
                file.writeInt(utf8.size)
                file.write(utf8)
            }
            file.writeInt(entries.size)
            rows.writeTo(file)
        }
        return buffer.toByteArray()
    }

    private fun survivesUtf8(name: String): Boolean =
        String(name.toByteArray(Charsets.UTF_8), Charsets.UTF_8) == name

    internal companion object {
        const val FORMAT_VERSION: Int = 3
        private const val MAGIC: Int = 0x4A445853 // "JDXS"
        private const val TRAILER_BYTES = 8

        /** Stored for an absent list or kind. */
        private const val NONE = -1
        private val KINDS = TypeKind.entries
        private val UNKNOWN = ClassRow(null, null, null)

        /**
         * Why the `.supers` file [file] (named [name]) can never be hit again, or `null` when
         * it might be (issue #246, `jdx cache gc`): corrupt or truncated, another format
         * version or extractor stamp than this build's, a name that is not its identity's hash, or a source jar / JDK that is gone
         * or whose size/mtime differ from the header. Anything unreadable about the *source*
         * reads as "keep" (the caller catches).
         */
        fun staleReason(file: Path, name: String): String? {
            val bytes = Files.readAllBytes(file)
            val input = try {
                if (bytes.size < 8 + TRAILER_BYTES) return "corrupt"
                val crc = CRC32()
                crc.update(bytes, 0, bytes.size - TRAILER_BYTES)
                var stored = 0L
                for (i in bytes.size - TRAILER_BYTES until bytes.size) stored = (stored shl 8) or (bytes[i].toLong() and 0xff)
                if (crc.value != stored) return "corrupt"
                DataInputStream(bytes.inputStream(0, bytes.size - TRAILER_BYTES)).also { if (it.readInt() != MAGIC) return "corrupt" }
            } catch (_: Exception) {
                return "corrupt"
            }
            val (key, stamp) = try {
                val format = input.readInt()
                if (format != FORMAT_VERSION) return "format version $format"
                val source = input.readUTF()
                val stamp = input.readUTF()
                EdgeCache.Key(source, input.readLong(), input.readLong()) to stamp
            } catch (_: Exception) {
                return "corrupt"
            }
            val expected = key.fileName.removeSuffix(".edges") + ".supers"
            if (expected != name) return "name does not match its identity"
            if (stamp != EdgeCache.extractorStamp) return "other jdx extractor"
            return EdgeCache.sourceStaleReason(key.identity, key.size, key.mtime)
        }
    }
}

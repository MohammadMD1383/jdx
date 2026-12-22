package dev.jdx.index.refs

import dev.jdx.index.artifact.ArtifactRoot
import dev.jdx.index.asm.AsmClassReader
import dev.jdx.index.asm.ClassReadResult
import org.objectweb.asm.ClassReader
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.zip.CRC32

/**
 * Opt-in on-disk index of each artifact's direct supertype edges (issue #242, slice of
 * #5): for every class entry, the binary names of its superclass and interfaces as the
 * class header declares them, or `null` when [AsmClassReader] cannot load the class
 * (unreadable, corrupt, too new, unnameable). A live walk warns when it loads such a
 * class, and a header that reads fine does not prove the class loads (issue #355).
 *
 * `hierarchy --down` uses it as a pre-filter: only a class that can reach the target
 * through these edges (or whose edges are unknown) is fully parsed. The files live next
 * to the reference-edge files (`<cache-dir>/index/edges/<id>.supers`) and share
 * [EdgeCache.Key]'s identity and size/mtime invalidation and [EdgeCache.extractorStamp]
 * (which covers the reader's verdicts), plus a format version and a CRC32 trailer; any mismatch or IO error is a miss that rescans live. `jdx cache clear`
 * removes them with the edges directory and `cache gc` sweeps stale ones with the edge
 * files' rules ([staleReason], issue #246); the daemon's indexed count only looks at
 * `*.edges` files.
 */
internal class SupertypeCache(private val dir: Path) {

    fun fileFor(key: EdgeCache.Key): Path = dir.resolve(key.fileName.removeSuffix(".edges") + ".supers")

    /**
     * Binary name -> direct supertype binary names (`null` = class cannot be loaded, treat
     * as unknown) for every class entry of [root]. Served from the cache file when it is valid
     * for [key], else read live from the classes and written for next time.
     */
    fun supertypes(root: ArtifactRoot, key: EdgeCache.Key): Map<String, List<String>?> {
        read(key)?.let { return it }
        val live = LinkedHashMap<String, List<String>?>()
        for (entry in root.classEntryPaths()) {
            val binary = entry.removeSuffix(".class").replace('/', '.')
            live[binary] = try {
                val bytes = root.openClass(entry).use { it.readBytes() }
                if (AsmClassReader.read(bytes, binary) is ClassReadResult.Ok) {
                    val reader = ClassReader(bytes)
                    buildList {
                        reader.superName?.let { add(it.replace('/', '.')) }
                        reader.interfaces.forEach { add(it.replace('/', '.')) }
                    }
                } else {
                    null
                }
            } catch (_: Exception) {
                null
            }
        }
        write(key, live)
        return live
    }

    internal fun read(key: EdgeCache.Key): Map<String, List<String>?>? = try {
        val file = fileFor(key)
        if (!Files.isRegularFile(file)) {
            null
        } else {
            val bytes = Files.readAllBytes(file)
            if (bytes.size < TRAILER_BYTES) return null
            val crc = CRC32()
            crc.update(bytes, 0, bytes.size - TRAILER_BYTES)
            var stored = 0L
            for (i in bytes.size - TRAILER_BYTES until bytes.size) stored = (stored shl 8) or (bytes[i].toLong() and 0xff)
            if (crc.value != stored) return null
            val input = DataInputStream(bytes.inputStream(0, bytes.size - TRAILER_BYTES))
            if (input.readInt() != MAGIC || input.readInt() != FORMAT_VERSION) return null
            if (input.readUTF() != key.identity || input.readUTF() != EdgeCache.extractorStamp) return null
            if (input.readLong() != key.size || input.readLong() != key.mtime) return null
            val count = input.readInt()
            val result = LinkedHashMap<String, List<String>?>(count * 2)
            repeat(count) {
                val binary = input.readUTF()
                val n = input.readInt()
                result[binary] = if (n < 0) null else List(n) { input.readUTF() }
            }
            result
        }
    } catch (_: Exception) {
        null
    }

    private fun write(key: EdgeCache.Key, entries: Map<String, List<String>?>) {
        var tmp: Path? = null
        try {
            val buffer = ByteArrayOutputStream()
            DataOutputStream(buffer).use { out ->
                out.writeInt(MAGIC)
                out.writeInt(FORMAT_VERSION)
                out.writeUTF(key.identity)
                out.writeUTF(EdgeCache.extractorStamp)
                out.writeLong(key.size)
                out.writeLong(key.mtime)
                out.writeInt(entries.size)
                for ((binary, supers) in entries) {
                    out.writeUTF(binary)
                    if (supers == null) {
                        out.writeInt(-1)
                    } else {
                        out.writeInt(supers.size)
                        supers.forEach { out.writeUTF(it) }
                    }
                }
            }
            val body = buffer.toByteArray()
            val crc = CRC32().apply { update(body) }.value
            val trailer = ByteArray(TRAILER_BYTES) { i -> (crc ushr (8 * (TRAILER_BYTES - 1 - i))).toByte() }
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

    internal companion object {
        const val FORMAT_VERSION: Int = 2
        private const val MAGIC: Int = 0x4A445853 // "JDXS"
        private const val TRAILER_BYTES = 8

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

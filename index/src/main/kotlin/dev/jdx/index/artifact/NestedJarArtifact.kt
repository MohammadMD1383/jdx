package dev.jdx.index.artifact

import dev.jdx.core.model.Warning
import dev.jdx.core.model.WarningCode
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.jar.Manifest
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/**
 * An [ArtifactRoot] over a jar held inside another jar (issue #176): a Fabric
 * `META-INF/jars/lib.jar` or a Forge/NeoForge `META-INF/jarjar/lib.jar`.
 *
 * The nested jar is never written to disk. Its bytes (compressed, as stored in
 * the outer jar) stay in memory and entries are inflated on demand through a
 * small central-directory reader — so memory is the compressed size, not the
 * unpacked size, and reads are random-access. [displayName] is the outer name,
 * `!`, then the nested path (`foo.jar!META-INF/jars/bar.jar`), so every hit
 * names its outer mod and where the code really sits.
 *
 * Plain and ZIP64 nested jars are read; anything else fails to open and
 * [NestedJars.openAll] skips it with a [WarningCode.NESTED_JAR_SKIPPED] warning.
 */
public class NestedJarArtifact private constructor(
    override val displayName: String,
    private val bytes: ByteArray,
    release: Int?,
    /** The top-level jar file this nested jar sits in, when it has one (edge-cache identity, issue #249). */
    internal val outerJar: java.nio.file.Path? = null,
    /** The `!`-joined nested path chain below [outerJar] (`META-INF/jars/a.jar!META-INF/jars/b.jar`). */
    internal val nestedChain: String = displayName,
) : ArtifactRoot {

    /** Length of the nested jar's bytes (edge-cache validity, issue #249). */
    internal val byteSize: Long get() = bytes.size.toLong()

    /** 64 bits of the SHA-256 of the nested jar's bytes: changes whenever its content does (issue #249). */
    internal val contentStamp: Long by lazy {
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
        var v = 0L
        for (i in 0 until 8) v = (v shl 8) or (digest[i].toLong() and 0xff)
        v
    }

    private class Entry(
        val method: Int,
        val compressedSize: Long,
        val size: Long,
        val localOffset: Long,
    )

    private val entries: Map<String, Entry>
    private val resolved: Map<String, String>
    private val serviceEntries: List<String>
    private val moduleInfoEntry: String?
    private val hasManifest: Boolean
    private val resourceEntries: List<String>

    override val kind: ArtifactKind = ArtifactKind.BINARY_JAR

    override val warnings: List<Warning>

    init {
        val raw = readCentralDirectory(bytes, displayName)
        val named = LinkedHashMap<String, Entry>()
        var knownBytes = 0L
        for ((name, entry) in raw) {
            val normal = ZipSafety.normalizeEntryName(name) ?: continue
            if (name.endsWith("/")) continue
            named[normal] = entry
            knownBytes += entry.size
        }
        ZipSafety.checkEntryCount(named.size, displayName)
        ZipSafety.checkTotalSize(knownBytes, displayName)
        entries = named
        val files = named.keys
        val running = Runtime.version().feature()
        val selected = release ?: running
        resolved = MultiRelease.resolve(
            actualEntries = files,
            multiRelease = isMultiRelease(),
            runtimeVersion = selected,
        )
        serviceEntries = files.filter { ServiceEntries.isServicePath(it) }.sorted()
        moduleInfoEntry = resolved["module-info.class"]
        hasManifest = ManifestEntries.PATH in files
        resourceEntries = files.filter { ResourceEntries.isResourcePath(it) }.sorted()
        warnings = buildList {
            if (MultiRelease.hasVersionedSelection(resolved)) {
                val feature = if (release == null || release == running) {
                    "this JDK ($running)"
                } else {
                    "release $release"
                }
                add(
                    Warning(
                        code = WarningCode.MULTI_RELEASE_VARIANT,
                        message = "multi-release $displayName serves " +
                            "version-specific variants for $feature",
                        subject = displayName,
                    ),
                )
            }
        }.sortedBy { it.code }
    }

    override fun classEntryPaths(): List<String> =
        resolved.keys
            .filter { it.endsWith(".class") && it != "module-info.class" }
            .sorted()

    override fun variantRelease(classPath: String): Int? {
        val actual = resolved[classPath] ?: return null
        return MultiRelease.releaseOf(actual)
    }

    override fun openClass(path: String): InputStream {
        val normal = ZipSafety.normalizeEntryName(path)
            ?: throw ArtifactReadException("artifact read error: rejected unsafe entry name: $path")
        val actual = resolved[normal]
            ?: throw ArtifactReadException("artifact read error: $displayName has no class $path")
        return read(actual)
    }

    override fun serviceEntryPaths(): List<String> = serviceEntries

    override fun openResource(path: String): InputStream {
        val normal = ZipSafety.normalizeEntryName(path)
            ?: throw ArtifactReadException("artifact read error: rejected unsafe entry name: $path")
        if (normal !in entries || !ResourceEntries.isResourcePath(normal)) {
            throw ArtifactReadException("artifact read error: $displayName has no resource $path")
        }
        return read(normal)
    }

    override fun moduleInfoPaths(): List<String> =
        if (moduleInfoEntry != null) listOf("module-info.class") else emptyList()

    override fun openModuleInfo(path: String): InputStream {
        val normal = ZipSafety.normalizeEntryName(path)
            ?: throw ArtifactReadException("artifact read error: rejected unsafe entry name: $path")
        val actual = moduleInfoEntry
        if (normal != "module-info.class" || actual == null) {
            throw ArtifactReadException("artifact read error: $displayName has no module-info $path")
        }
        return read(actual)
    }

    override fun manifestPaths(): List<String> =
        if (hasManifest) listOf(ManifestEntries.PATH) else emptyList()

    override fun openManifest(path: String): InputStream {
        val normal = ZipSafety.normalizeEntryName(path)
        if (normal == null || !ManifestEntries.isManifestPath(normal) || !hasManifest) {
            throw ArtifactReadException("artifact read error: $displayName has no manifest $path")
        }
        return read(ManifestEntries.PATH)
    }

    override fun resourceEntryPaths(): List<String> = resourceEntries

    override fun stableId(): String = ArtifactHash.shortHashHex(bytes)

    override fun close(): Unit = Unit

    private fun isMultiRelease(): Boolean {
        if (ManifestEntries.PATH !in entries) return false
        return try {
            read(ManifestEntries.PATH).use { Manifest(it) }
                .mainAttributes.getValue("Multi-Release")
                .equals("true", ignoreCase = true)
        } catch (_: Exception) {
            false
        }
    }

    private fun read(name: String): InputStream {
        val entry = entries[name]
            ?: throw ArtifactReadException("artifact read error: $displayName!$name vanished")
        ZipSafety.checkDeclaredSize(name, entry.size, displayName)
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val local = entry.localOffset
        if (local < 0 || local + LOCAL_HEADER_FIXED > bytes.size || buf.getInt(local.toInt()) != LOCAL_SIG) {
            throw ArtifactReadException("artifact read error: $displayName!$name has a bad local header")
        }
        val nameLen = buf.getShort(local.toInt() + 26).toInt() and 0xFFFF
        val extraLen = buf.getShort(local.toInt() + 28).toInt() and 0xFFFF
        val start = local + LOCAL_HEADER_FIXED + nameLen + extraLen
        val end = start + entry.compressedSize
        if (end > bytes.size) {
            throw ArtifactReadException("artifact read error: $displayName!$name is truncated")
        }
        return when (entry.method) {
            METHOD_STORED -> {
                ZipSafety.checkDeclaredSize(name, entry.compressedSize, displayName)
                bytes.copyOfRange(start.toInt(), end.toInt()).inputStream()
            }
            METHOD_DEFLATED -> inflate(name, start.toInt(), end.toInt()).inputStream()
            else -> throw ArtifactReadException(
                "artifact read error: $displayName!$name uses unsupported compression ${entry.method}",
            )
        }
    }

    private fun inflate(name: String, start: Int, end: Int): ByteArray {
        val inflater = Inflater(true)
        try {
            inflater.setInput(bytes, start, end - start)
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            var total = 0L
            while (!inflater.finished()) {
                val n = inflater.inflate(buffer)
                if (n == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break
                    continue
                }
                total += n
                if (total > ZipSafety.MAX_SINGLE_ENTRY_BYTES) {
                    throw ArtifactReadException(
                        "artifact read error: $displayName!$name exceeds " +
                            "${ZipSafety.MAX_SINGLE_ENTRY_BYTES} bytes — refusing a probable zip bomb",
                    )
                }
                out.write(buffer, 0, n)
            }
            return out.toByteArray()
        } catch (ex: DataFormatException) {
            throw ArtifactReadException("artifact read error: $displayName!$name is corrupt", ex)
        } finally {
            inflater.end()
        }
    }

    internal companion object {
        private const val LOCAL_SIG = 0x04034b50
        private const val CENTRAL_SIG = 0x02014b50
        private const val EOCD_SIG = 0x06054b50
        private const val LOCAL_HEADER_FIXED = 30
        private const val ZIP64_LOCATOR_SIG = 0x07064b50
        private const val ZIP64_LOCATOR_SIZE = 20
        private const val ZIP64_EOCD_SIG = 0x06064b50
        private const val ZIP64_EOCD_FIXED = 56
        private const val ZIP64_EXTRA_ID = 0x0001
        private const val METHOD_STORED = 0
        private const val METHOD_DEFLATED = 8

        /** Opens [bytes] (a whole nested jar) as a root labelled [label]. */
        internal fun open(
            label: String,
            bytes: ByteArray,
            release: Int?,
            outerJar: java.nio.file.Path? = null,
            nestedChain: String = label,
        ): NestedJarArtifact =
            try {
                NestedJarArtifact(label, bytes, release, outerJar, nestedChain)
            } catch (ex: ArtifactReadException) {
                throw ex
            } catch (ex: Exception) {
                throw ArtifactReadException("artifact read error: cannot open nested jar $label", ex)
            }

        /** Entry name → [Entry], from the central directory. ZIP64 is read in memory too (issue #187). */
        private fun readCentralDirectory(bytes: ByteArray, label: String): List<Pair<String, Entry>> {
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            var eocd = -1
            var i = bytes.size - 22
            val floor = maxOf(0, bytes.size - 22 - 0xFFFF)
            while (i >= floor) {
                if (buf.getInt(i) == EOCD_SIG) {
                    eocd = i
                    break
                }
                i--
            }
            if (eocd < 0) throw ArtifactReadException("artifact read error: $label is not a zip")
            var count = (buf.getShort(eocd + 10).toInt() and 0xFFFF).toLong()
            var cdOffset = buf.getInt(eocd + 16).toLong() and 0xFFFFFFFFL
            val cdSize = buf.getInt(eocd + 12).toLong() and 0xFFFFFFFFL
            if (count == 0xFFFFL || cdSize == 0xFFFFFFFFL || cdOffset == 0xFFFFFFFFL) {
                // ZIP64: the real values sit in the ZIP64 end record, found through
                // the locator that directly precedes the classic end record.
                val locator = eocd - ZIP64_LOCATOR_SIZE
                if (locator >= 0 && buf.getInt(locator) == ZIP64_LOCATOR_SIG) {
                    val record = buf.getLong(locator + 8)
                    if (record < 0 || record + ZIP64_EOCD_FIXED > bytes.size ||
                        buf.getInt(record.toInt()) != ZIP64_EOCD_SIG
                    ) {
                        throw ArtifactReadException("artifact read error: $label has a bad ZIP64 end record")
                    }
                    count = buf.getLong(record.toInt() + 32)
                    cdOffset = buf.getLong(record.toInt() + 48)
                }
            }
            if (count < 0 || count > ZipSafety.MAX_ENTRY_COUNT.toLong() ||
                cdOffset < 0 || cdOffset > bytes.size
            ) {
                ZipSafety.checkEntryCount(if (count > Int.MAX_VALUE) Int.MAX_VALUE else count.toInt(), label)
                throw ArtifactReadException("artifact read error: $label has a bad central directory")
            }
            val count32 = count.toInt()
            val out = ArrayList<Pair<String, Entry>>(count32)
            var pos = cdOffset.toInt()
            repeat(count32) {
                if (pos < 0 || pos + 46 > bytes.size || buf.getInt(pos) != CENTRAL_SIG) {
                    throw ArtifactReadException("artifact read error: $label has a bad central directory")
                }
                val method = buf.getShort(pos + 10).toInt() and 0xFFFF
                var compressed = buf.getInt(pos + 20).toLong() and 0xFFFFFFFFL
                var size = buf.getInt(pos + 24).toLong() and 0xFFFFFFFFL
                val nameLen = buf.getShort(pos + 28).toInt() and 0xFFFF
                val extraLen = buf.getShort(pos + 30).toInt() and 0xFFFF
                val commentLen = buf.getShort(pos + 32).toInt() and 0xFFFF
                var local = buf.getInt(pos + 42).toLong() and 0xFFFFFFFFL
                if (pos + 46 + nameLen > bytes.size) {
                    throw ArtifactReadException("artifact read error: $label has a bad central directory")
                }
                val name = String(bytes, pos + 46, nameLen, Charsets.UTF_8)
                if (compressed == 0xFFFFFFFFL || size == 0xFFFFFFFFL || local == 0xFFFFFFFFL) {
                    // ZIP64 extra field (id 0x0001): the 8-byte values for exactly the
                    // fields that read 0xFFFFFFFF, in the order size, compressed, offset.
                    var extra = pos + 46 + nameLen
                    val extraEnd = minOf(extra + extraLen, bytes.size)
                    var found = false
                    while (extra + 4 <= extraEnd) {
                        val id = buf.getShort(extra).toInt() and 0xFFFF
                        val len = buf.getShort(extra + 2).toInt() and 0xFFFF
                        val data = extra + 4
                        if (id == ZIP64_EXTRA_ID) {
                            var at = data
                            val dataEnd = minOf(data + len, extraEnd)
                            fun next(): Long {
                                if (at + 8 > dataEnd) {
                                    throw ArtifactReadException(
                                        "artifact read error: $label has a bad ZIP64 extra field",
                                    )
                                }
                                return buf.getLong(at).also { at += 8 }
                            }
                            if (size == 0xFFFFFFFFL) size = next()
                            if (compressed == 0xFFFFFFFFL) compressed = next()
                            if (local == 0xFFFFFFFFL) local = next()
                            found = true
                            break
                        }
                        extra = data + len
                    }
                    if (!found) {
                        throw ArtifactReadException("artifact read error: $label has no ZIP64 extra field")
                    }
                }
                out.add(name to Entry(method, compressed, size, local))
                pos += 46 + nameLen + extraLen + commentLen
            }
            return out
        }
    }
}

/**
 * Finds and opens jar-in-jar libraries (issue #176) without extracting them.
 *
 * Layouts read today: `META-INF/jars/NAME.jar` (Fabric) and `META-INF/jarjar/NAME.jar`
 * (Forge / NeoForge), plus `BOOT-INF/lib/NAME.jar` (Spring Boot fat jar) and
 * `WEB-INF/lib/NAME.jar` (WAR), issue #186.
 * Nested jars may nest again, to [MAX_DEPTH] levels.
 */
public object NestedJars {

    /** Directories whose direct `.jar` children are nested libraries. */
    public val LAYOUT_PREFIXES: List<String> = listOf("META-INF/jars/", "META-INF/jarjar/", "BOOT-INF/lib/", "WEB-INF/lib/")

    /** Levels of jar-in-jar followed below a top-level jar. */
    public const val MAX_DEPTH: Int = 3

    /** `true` when [path] is a flat `.jar` child of a known jar-in-jar directory. */
    public fun isNestedJarPath(path: String): Boolean {
        val prefix = LAYOUT_PREFIXES.firstOrNull { path.startsWith(it) } ?: return false
        val rest = path.substring(prefix.length)
        return rest.isNotEmpty() && '/' !in rest && rest.endsWith(".jar", ignoreCase = true)
    }

    /** Nested-jar paths inside [root], sorted. Empty for anything but a jar. */
    public fun pathsIn(root: ArtifactRoot): List<String> =
        if (root.kind != ArtifactKind.BINARY_JAR) {
            emptyList()
        } else {
            root.resourceEntryPaths().filter(::isNestedJarPath)
        }

    /**
     * Opens every nested jar under [root], depth first, each labelled
     * `outer!path` and stacked on the outer label for deeper levels. A nested
     * file that is not a readable plain zip is skipped — jar-in-jar is a
     * bonus, never a reason to fail the outer jar. The caller closes the roots.
     */
    public fun openAll(root: ArtifactRoot, release: Int? = null): List<ArtifactRoot> {
        val out = mutableListOf<ArtifactRoot>()
        collect(root, release, 1, out)
        return out
    }

    private fun collect(root: ArtifactRoot, release: Int?, depth: Int, out: MutableList<ArtifactRoot>) {
        if (depth > MAX_DEPTH) return
        for (path in pathsIn(root)) {
            val label = "${root.displayName}!$path"
            val nested = try {
                val bytes = root.openResource(path).use { it.readBytes() }
                val outerJar = if (root is NestedJarArtifact) root.outerJar else root.libraryPath
                val chain = if (root is NestedJarArtifact) "${root.nestedChain}!$path" else path
                NestedJarArtifact.open(label, bytes, release, outerJar, chain)
            } catch (ex: Exception) {
                out.add(SkippedNestedJar(label, reasonOf(ex, label)))
                continue
            }
            out.add(nested)
            collect(nested, release, depth + 1, out)
        }
    }

    /** The cause of [ex] as a short phrase: no `artifact read error:` prefix, no repeated [label]. */
    private fun reasonOf(ex: Exception, label: String): String {
        val raw = (ex.message ?: ex.javaClass.simpleName)
            .removePrefix("artifact read error: ")
            .removePrefix("$label ")
            .removePrefix("cannot open nested jar $label")
            .trim()
        return raw.ifEmpty { "unreadable" }
    }
}

/**
 * Stands in for a nested jar that could not be opened (issue #188): no classes,
 * no resources, one [WarningCode.NESTED_JAR_SKIPPED] warning naming the outer jar
 * and the nested path, so the skip reaches every command's warnings and the query
 * itself carries on.
 */
internal class SkippedNestedJar(
    override val displayName: String,
    reason: String,
) : ArtifactRoot {
    override val kind: ArtifactKind = ArtifactKind.BINARY_JAR

    override val warnings: List<Warning> = listOf(
        Warning(
            code = WarningCode.NESTED_JAR_SKIPPED,
            message = "skipped nested jar $displayName: $reason",
            subject = displayName,
        ),
    )

    override fun classEntryPaths(): List<String> = emptyList()

    override fun openClass(path: String): InputStream =
        throw ArtifactReadException("artifact read error: $displayName has no class $path")

    override fun stableId(): String = ArtifactHash.shortHashHex(displayName.toByteArray())

    override fun close(): Unit = Unit
}

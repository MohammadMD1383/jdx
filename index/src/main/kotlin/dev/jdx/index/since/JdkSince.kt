package dev.jdx.index.since

import dev.jdx.core.render.ErrorResult
import dev.jdx.core.render.JsonEscape
import dev.jdx.core.render.envelopeJson
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.FieldVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import java.io.IOException
import java.net.URI
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipException
import java.util.zip.ZipFile

/**
 * `jdx since <ref>` (issue #266, slice of #27): which JDK release introduced a
 * type or member. The data is the running JDK's own `lib/ct.sym` (per-release
 * signature files, releases 8 to N-1 on JDK N) plus the running JDK image for
 * release N. Class bytes are read with ASM, never loaded. No network.
 *
 * Exit codes: 0 found · 1 the JDK has no such type or member · 3 usage error ·
 * 5 `ct.sym` missing or unreadable.
 */
public class JdkSince(
    private val ctSym: Path = Path.of(System.getProperty("java.home"), "lib", "ct.sym"),
    private val runningFeature: Int = Runtime.version().feature(),
    private val runningClass: (String) -> ByteArray? = ::jrtClassBytes,
) {

    /** One answered symbol: its canonical ref, `class` / `field` / `method`, and its release. */
    public data class Hit(val ref: String, val kind: String, val since: Int, val orEarlier: Boolean)

    public sealed interface Outcome {
        public val exitCode: Int
        public fun renderText(): String
        public fun toJson(): String

        public data class Found(val query: String, val hits: List<Hit>, val source: String) : Outcome {
            override val exitCode: Int get() = 0
            override fun renderText(): String {
                val width = minOf(hits.maxOf { it.ref.length }, 60)
                val lines = hits.map { h -> "${h.ref.padEnd(width)}  since ${h.since}${if (h.orEarlier) " (or earlier)" else ""}" }
                return (lines + "source: $source").joinToString("\n")
            }
            override fun toJson(): String {
                val results = hits.joinToString(",", "[", "]") { h ->
                    "{\"ref\":${JsonEscape.quote(h.ref)},\"kind\":${JsonEscape.quote(h.kind)}," +
                        "\"since\":${h.since},\"orEarlier\":${h.orEarlier}}"
                }
                return envelopeJson(
                    ok = true,
                    command = "since",
                    query = query,
                    resultJson = "{\"results\":$results,\"source\":${JsonEscape.quote(source)}}",
                    truncation = null,
                    warnings = emptyList(),
                    provenance = emptyList(),
                )
            }
        }

        public data class Failure(val error: ErrorResult) : Outcome {
            override val exitCode: Int get() = error.exitCode
            override fun renderText(): String = error.renderText()
            override fun toJson(): String = error.toJson("since")
        }
    }

    private class Member(val kind: String, val name: String, val descriptor: String)

    public fun query(ref: String): Outcome {
        fun fail(code: Int, message: String) = Outcome.Failure(
            if (code == 1) ErrorResult.NotFound(ref, detail = message) else ErrorResult.generic(ref, code, message),
        )
        val q = ref.trim()
        if (q.isEmpty()) return fail(3, "usage error: the ref is empty")
        val sep = when {
            "#" in q -> "#"
            "::" in q -> "::"
            else -> null
        }
        val owner = (if (sep == null) q else q.substringBefore(sep)).trim()
        val memberPart = sep?.let { q.substringAfter(it).trim() }
        if (owner.isEmpty() || ('.' !in owner && '/' !in owner)) {
            return fail(3, "usage error: give a fully qualified JDK type, e.g. java.lang.String or java.lang.String#isBlank")
        }
        if (memberPart != null && memberPart.substringBefore('(').isEmpty()) return fail(3, "usage error: the member name is empty")

        val index = try {
            ctSymIndex()
        } catch (e: IOException) {
            return fail(5, "artifact read error: cannot read ${ctSym}: ${e.message}")
        } ?: return fail(5, "artifact read error: ${ctSym} not found (jdx since needs the running JDK's lib/ct.sym, JDK 9+)")

        val internal = candidatesFor(owner).firstOrNull { it in index.classes || runningClass(it) != null }
            ?: return fail(1, "$owner is not a type of the running JDK $runningFeature")
        val dotted = internal.replace('/', '.')
        val source = "ct.sym of JDK $runningFeature (releases ${index.minRelease}..${index.maxRelease}) + JDK $runningFeature runtime image"

        // release -> members present in that release's signature data
        val perRelease = sortedMapOf<Int, List<Member>>()
        index.classes[internal].orEmpty().forEach { (releases, entry) ->
            val members = membersOf(index.read(entry), apiOnly = false)
            releases.forEach { perRelease[it] = members }
        }
        if (runningFeature !in perRelease) {
            runningClass(internal)?.takeIf { isPublic(it) }?.let { perRelease[runningFeature] = membersOf(it, apiOnly = true) }
        }
        if (perRelease.isEmpty()) return fail(1, "$owner is not a type of the running JDK $runningFeature")
        val classSince = perRelease.firstKey()
        val earliest = index.minRelease

        if (memberPart == null) {
            return Outcome.Found(ref, listOf(Hit(dotted, "class", classSince, classSince <= earliest)), source)
        }
        val name = memberPart.substringBefore('(').trim()
        val params = if ('(' in memberPart) normalize(memberPart.substringAfter('(').substringBeforeLast(')')) else null
        val firstSeen = linkedMapOf<Pair<String, String>, Pair<Member, Int>>()
        for ((release, members) in perRelease) {
            for (m in members) {
                if (m.name != name) continue
                firstSeen.putIfAbsent(m.kind + ":" + m.name to m.descriptor, m to release)
            }
        }
        val hits = firstSeen.values
            .filter { (m, _) -> params == null || (m.kind == "method" && normalize(parameterText(m.descriptor)) == params) }
            .map { (m, release) ->
                val shown = if (m.kind == "method") "$dotted#${m.name}(${parameterText(m.descriptor)})" else "$dotted#${m.name}"
                Hit(shown, m.kind, release, release <= earliest)
            }
            .sortedWith(compareBy<Hit>({ it.since }, { it.ref }))
        if (hits.isEmpty()) {
            val what = if (params != null) "$name($params)" else name
            return fail(1, "$dotted has no public member $what in the running JDK $runningFeature")
        }
        return Outcome.Found(ref, hits, source)
    }

    /** `java.util.Map.Entry` → `java/util/Map$Entry` as well as `java/util/Map/Entry`. */
    private fun candidatesFor(owner: String): List<String> {
        val parts = owner.replace('.', '/').split('/')
        return (parts.size - 1 downTo 1).map { i ->
            parts.subList(0, i).joinToString("/") + "/" + parts.subList(i, parts.size).joinToString("$")
        }
    }

    private class CtSymIndex(
        val zip: Path,
        val classes: Map<String, List<Pair<List<Int>, String>>>,
        val minRelease: Int,
        val maxRelease: Int,
    ) {
        fun read(entry: String): ByteArray = ZipFile(zip.toFile()).use { z -> z.getInputStream(z.getEntry(entry)).readBytes() }
    }

    private var cached: CtSymIndex? = null

    private fun ctSymIndex(): CtSymIndex? {
        cached?.let { return it }
        if (!Files.isRegularFile(ctSym)) return null
        val classes = mutableMapOf<String, MutableList<Pair<List<Int>, String>>>()
        var min = Int.MAX_VALUE
        var max = Int.MIN_VALUE
        try {
            ZipFile(ctSym.toFile()).use { z ->
                for (e in z.entries()) {
                    val name = e.name
                    if (e.isDirectory || !name.endsWith(".sig")) continue
                    val parts = name.split('/')
                    if (parts.size < 3) continue
                    val releases = parts[0].map(::releaseOf)
                    if (releases.any { it == null }) continue
                    val rel = releases.filterNotNull()
                    min = minOf(min, rel.min())
                    max = maxOf(max, rel.max())
                    val internal = parts.drop(2).joinToString("/").removeSuffix(".sig")
                    classes.getOrPut(internal) { mutableListOf() } += rel to name
                }
            }
        } catch (e: ZipException) {
            throw IOException("not a zip file (${e.message})", e)
        }
        if (classes.isEmpty()) throw IOException("no signature data in ct.sym")
        return CtSymIndex(ctSym, classes, min, max).also { cached = it }
    }

    public companion object {
        /** A ct.sym release directory character: `7`..`9`, then `A` = 10, `B` = 11, … */
        internal fun releaseOf(c: Char): Int? = when (c) {
            in '0'..'9' -> c - '0'
            in 'A'..'Z' -> c - 'A' + 10
            else -> null
        }

        private fun jrtClassBytes(internal: String): ByteArray? = try {
            val fs = FileSystems.getFileSystem(URI.create("jrt:/"))
            Files.list(fs.getPath("/modules")).use { mods ->
                mods.toList().firstNotNullOfOrNull { m ->
                    val p = m.resolve("$internal.class")
                    if (Files.isRegularFile(p)) Files.readAllBytes(p) else null
                }
            }
        } catch (e: Exception) {
            null
        }

        private fun isPublic(bytes: ByteArray): Boolean = ClassReader(bytes).access and Opcodes.ACC_PUBLIC != 0

        private fun normalize(params: String): String = params.replace(" ", "").replace('/', '.')

        private val PRIMITIVES = mapOf(
            'Z' to "boolean", 'B' to "byte", 'C' to "char", 'S' to "short",
            'I' to "int", 'J' to "long", 'F' to "float", 'D' to "double",
        )

        /** `(Ljava/lang/String;[I)V` → `java.lang.String, int[]`. */
        internal fun parameterText(descriptor: String): String {
            val close = descriptor.indexOf(')')
            if (!descriptor.startsWith("(") || close < 0) return descriptor
            val params = mutableListOf<String>()
            var i = 1
            while (i < close) {
                var dims = 0
                while (descriptor[i] == '[') {
                    dims++
                    i++
                }
                val base = if (descriptor[i] == 'L') {
                    val end = descriptor.indexOf(';', i)
                    descriptor.substring(i + 1, end).replace('/', '.').also { i = end + 1 }
                } else {
                    (PRIMITIVES[descriptor[i]] ?: return descriptor).also { i++ }
                }
                params += base + "[]".repeat(dims)
            }
            return params.joinToString(", ")
        }

        /** Fields and methods of a class file; [apiOnly] keeps public/protected, non-synthetic ones (ct.sym has only those). */
        private fun membersOf(bytes: ByteArray, apiOnly: Boolean): List<Member> {
            val out = mutableListOf<Member>()
            fun api(access: Int) = !apiOnly ||
                (access and (Opcodes.ACC_PUBLIC or Opcodes.ACC_PROTECTED) != 0 && access and Opcodes.ACC_SYNTHETIC == 0)
            ClassReader(bytes).accept(
                object : ClassVisitor(Opcodes.ASM9) {
                    override fun visitField(access: Int, name: String, descriptor: String, signature: String?, value: Any?): FieldVisitor? {
                        if (api(access)) out += Member("field", name, descriptor)
                        return null
                    }
                    override fun visitMethod(access: Int, name: String, descriptor: String, signature: String?, exceptions: Array<out String>?): MethodVisitor? {
                        if (api(access) && name != "<clinit>") out += Member("method", name, descriptor)
                        return null
                    }
                },
                ClassReader.SKIP_CODE or ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES,
            )
            return out
        }
    }
}

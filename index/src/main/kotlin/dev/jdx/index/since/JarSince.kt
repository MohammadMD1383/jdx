package dev.jdx.index.since

import dev.jdx.core.render.ErrorResult
import dev.jdx.core.render.JsonEscape
import dev.jdx.core.render.envelopeJson
import org.objectweb.asm.AnnotationVisitor
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.FieldVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipException
import java.util.zip.ZipFile

/**
 * `jdx since <ref> --history JAR...` (issue #27): which version of a library
 * introduced a type or member, read from the versions of the library's jar the
 * caller lists oldest first. Each jar is one version; its label is the version in
 * the file name (`guava-31.1-jre.jar` → `31.1-jre`). Class bytes are read with
 * ASM, never loaded. No network: jdx compares only the jars it is given.
 *
 * For each matching symbol the answer is the first listed version that has it,
 * the first version that marks it deprecated, and, when the newest listed jar no
 * longer has it, the version it disappeared in. Only public and protected
 * declarations count, and only on the type itself (inherited members are not
 * walked, unlike the JDK answer).
 *
 * Exit codes: 0 found · 1 no listed version has the type or member · 3 usage
 * error · 5 a listed jar is missing or unreadable.
 */
public class JarSince(private val versions: List<Version>) {

    /** One listed jar: its version label and its path. */
    public data class Version(val label: String, val jar: Path)

    /** One answered symbol across the listed versions. */
    public data class Hit(
        val ref: String,
        val kind: String,
        val since: String,
        /** True when the oldest listed jar already has it: it may be older still. */
        val orEarlier: Boolean,
        val deprecatedIn: String? = null,
        val removedIn: String? = null,
    ) {
        public fun sinceText(): String = "since $since" +
            (if (orEarlier) " (or earlier)" else "") +
            (deprecatedIn?.let { " (deprecated in $it)" } ?: "") +
            (removedIn?.let { " (removed in $it)" } ?: "")

        internal fun json(): String =
            "{\"ref\":${JsonEscape.quote(ref)},\"kind\":${JsonEscape.quote(kind)}," +
                "\"since\":${JsonEscape.quote(since)},\"orEarlier\":$orEarlier," +
                "\"deprecatedIn\":${deprecatedIn?.let(JsonEscape::quote) ?: "null"}," +
                "\"removedIn\":${removedIn?.let(JsonEscape::quote) ?: "null"}}"
    }

    public sealed interface Outcome {
        public val exitCode: Int
        public fun renderText(): String
        public fun toJson(): String

        public data class Found(val query: String, val hits: List<Hit>, val versions: List<Version>) : Outcome {
            override val exitCode: Int get() = 0

            /** `source: 4 versions (1.0 .. 2.0) from lib-1.0.jar .. lib-2.0.jar`. */
            public val source: String
                get() {
                    val first = versions.first()
                    val last = versions.last()
                    val span = if (versions.size == 1) first.label else "${first.label} .. ${last.label}"
                    val files = if (versions.size == 1) {
                        first.jar.fileName.toString()
                    } else {
                        "${first.jar.fileName} .. ${last.jar.fileName}"
                    }
                    return "${versions.size} version${if (versions.size == 1) "" else "s"} ($span) from $files"
                }

            override fun renderText(): String {
                val width = minOf(hits.maxOf { it.ref.length }, 60)
                val lines = hits.map { h -> "${h.ref.padEnd(width)}  ${h.sinceText()}" }
                return (lines + "source: $source").joinToString("\n")
            }

            override fun toJson(): String {
                val results = hits.joinToString(",", "[", "]") { it.json() }
                val listed = versions.joinToString(",", "[", "]") { v ->
                    "{\"label\":${JsonEscape.quote(v.label)},\"jar\":${JsonEscape.quote(v.jar.toString())}}"
                }
                return envelopeJson(
                    ok = true,
                    command = "since",
                    query = query,
                    resultJson = "{\"results\":$results,\"versions\":$listed,\"source\":${JsonEscape.quote(source)}}",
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

    private class Member(val kind: String, val name: String, val descriptor: String, val deprecated: Boolean)

    private class ClassData(val deprecated: Boolean, val members: List<Member>)

    public fun query(ref: String): Outcome {
        fun fail(code: Int, message: String) = Outcome.Failure(
            if (code == 1) ErrorResult.NotFound(ref, detail = message) else ErrorResult.generic(ref, code, message),
        )
        val q = ref.trim()
        if (q.isEmpty()) return fail(3, "usage error: the ref is empty")
        if (versions.isEmpty()) return fail(3, "usage error: --history needs at least one jar")
        val sep = when {
            "#" in q -> "#"
            "::" in q -> "::"
            else -> null
        }
        val owner = (if (sep == null) q else q.substringBefore(sep)).trim()
        val memberPart = sep?.let { q.substringAfter(it).trim() }
        if (owner.isEmpty()) return fail(3, "usage error: give a fully qualified type, e.g. com.google.common.collect.ImmutableList")
        if (memberPart != null && memberPart.substringBefore('(').isEmpty()) return fail(3, "usage error: the member name is empty")

        // version index -> class data (null: that version has no such type)
        val perVersion = ArrayList<ClassData?>(versions.size)
        var internal: String? = null
        for (v in versions) {
            val data = try {
                readClass(v.jar, candidatesFor(owner), internal)
            } catch (e: IOException) {
                return fail(5, "artifact read error: cannot read ${v.jar}: ${e.message}")
            }
            if (data != null && internal == null) internal = data.first
            perVersion += data?.second
        }
        val found = internal ?: return fail(1, "no listed version has $owner (${describe()})")
        val dotted = found.replace('/', '.')
        if (memberPart == null) {
            val present = perVersion.map { it != null }
            val deprecated = perVersion.map { it?.deprecated == true }
            return Outcome.Found(ref, listOf(hit(dotted, "class", present, deprecated)), versions)
        }
        val name = memberPart.substringBefore('(').trim()
        val params = if ('(' in memberPart) normalize(memberPart.substringAfter('(').substringBeforeLast(')')) else null
        val keys = linkedSetOf<Triple<String, String, String>>()
        perVersion.forEach { data -> data?.members?.filter { it.name == name }?.forEach { keys += Triple(it.kind, it.name, it.descriptor) } }
        val hits = keys
            .filter { k -> params == null || (k.first == "method" && normalize(JdkSince.parameterText(k.third)) == params) }
            .map { k ->
                val present = perVersion.map { d -> d?.members?.any { it.kind == k.first && it.name == k.second && it.descriptor == k.third } == true }
                val deprecated = perVersion.map { d -> d?.members?.any { it.kind == k.first && it.name == k.second && it.descriptor == k.third && it.deprecated } == true }
                val shown = if (k.first == "method") "$dotted#${k.second}(${JdkSince.parameterText(k.third)})" else "$dotted#${k.second}"
                hit(shown, k.first, present, deprecated)
            }
        if (hits.isEmpty()) {
            val what = if (params != null) "$name($params)" else name
            return fail(1, "no listed version of $dotted declares a public member $what (${describe()}; inherited members are not walked)")
        }
        val order = versions.indices.associateBy { versions[it].label }
        return Outcome.Found(ref, hits.sortedWith(compareBy<Hit>({ order[it.since] ?: 0 }, { it.ref })), versions)
    }

    private fun describe(): String = "${versions.size} version${if (versions.size == 1) "" else "s"}: " +
        versions.joinToString(", ") { it.label }

    private fun hit(ref: String, kind: String, present: List<Boolean>, deprecated: List<Boolean>): Hit {
        val first = present.indexOfFirst { it }
        val lastPresent = present.indexOfLast { it }
        val dep = deprecated.indexOfFirst { it }
        return Hit(
            ref = ref,
            kind = kind,
            since = versions[first].label,
            orEarlier = first == 0,
            deprecatedIn = dep.takeIf { it >= 0 }?.let { versions[it].label },
            removedIn = (lastPresent + 1).takeIf { it < versions.size }?.let { versions[it].label },
        )
    }

    public companion object {
        /**
         * The version in a jar file name: `guava-31.1-jre.jar` → `31.1-jre`,
         * `commons-lang3-3.12.0.jar` → `3.12.0`; a name without one is the whole name.
         */
        public fun labelOf(jar: Path): String {
            val base = jar.fileName.toString().removeSuffix(".jar")
            val m = Regex("""-(\d[\w.+]*(?:-[\w.+]+)*)$""").find(base) ?: Regex("""[-_]v?(\d[\w.\-+]*)$""").find(base)
            return m?.groupValues?.get(1) ?: base
        }

        /**
         * Expands `--history` arguments: a jar is itself, a directory is its `*.jar`
         * files in version order (`1.9` before `1.10`).
         */
        public fun versionsOf(args: List<Path>): List<Version> = args.flatMap { p ->
            if (Files.isDirectory(p)) {
                Files.list(p).use { s -> s.filter { it.fileName.toString().endsWith(".jar") }.toList() }
                    .sortedWith { a, b -> compareVersions(labelOf(a), labelOf(b)) }
            } else {
                listOf(p)
            }
        }.map { Version(labelOf(it), it) }

        /** Numeric-aware: `1.9` < `1.10`, `2.0` < `2.0.1`; non-numeric parts compare as text. */
        public fun compareVersions(a: String, b: String): Int {
            val pa = a.split('.', '-', '_')
            val pb = b.split('.', '-', '_')
            for (i in 0 until maxOf(pa.size, pb.size)) {
                val x = pa.getOrNull(i) ?: return -1
                val y = pb.getOrNull(i) ?: return 1
                val nx = x.toLongOrNull()
                val ny = y.toLongOrNull()
                val c = if (nx != null && ny != null) nx.compareTo(ny) else x.compareTo(y)
                if (c != 0) return c
            }
            return 0
        }

        private fun normalize(params: String): String = params.replace(" ", "").replace('/', '.')

        /** `a.b.Outer.Inner` → `a/b/Outer$Inner` as well as `a/b/Outer/Inner`; a class in the default package too. */
        private fun candidatesFor(owner: String): List<String> {
            val parts = owner.replace('.', '/').split('/')
            return (parts.size - 1 downTo 0).map { i ->
                (if (i == 0) "" else parts.subList(0, i).joinToString("/") + "/") + parts.subList(i, parts.size).joinToString("$")
            }
        }

        /** The first candidate a jar has (the one already chosen first, when known), read with ASM. */
        private fun readClass(jar: Path, candidates: List<String>, chosen: String?): Pair<String, ClassData>? {
            if (!Files.isRegularFile(jar)) throw IOException("no such file")
            try {
                ZipFile(jar.toFile()).use { z ->
                    val order = if (chosen != null) listOf(chosen) + candidates.filter { it != chosen } else candidates
                    for (internal in order) {
                        val entry = z.getEntry("$internal.class") ?: continue
                        val bytes = z.getInputStream(entry).use { it.readBytes() }
                        val data = classData(bytes) ?: continue
                        return internal to data
                    }
                }
            } catch (e: ZipException) {
                throw IOException("not a zip file (${e.message})", e)
            }
            return null
        }

        private fun isDeprecationAnnotation(descriptor: String): Boolean =
            descriptor == "Ljava/lang/Deprecated;" || descriptor == "Lkotlin/Deprecated;"

        /** Public/protected, non-synthetic members of a public type; null for a non-public type. */
        private fun classData(bytes: ByteArray): ClassData? {
            val out = mutableListOf<Member>()
            var public = false
            var deprecated = false
            fun api(access: Int) =
                access and (Opcodes.ACC_PUBLIC or Opcodes.ACC_PROTECTED) != 0 && access and Opcodes.ACC_SYNTHETIC == 0
            ClassReader(bytes).accept(
                object : ClassVisitor(Opcodes.ASM9) {
                    override fun visit(version: Int, access: Int, name: String, signature: String?, superName: String?, interfaces: Array<out String>?) {
                        public = access and Opcodes.ACC_PUBLIC != 0
                        deprecated = access and Opcodes.ACC_DEPRECATED != 0
                    }
                    override fun visitInnerClass(name: String, outerName: String?, innerName: String?, access: Int) {
                        // A nested type's own access lives in InnerClasses: protected nested types are API too.
                        if (innerName != null && access and Opcodes.ACC_PROTECTED != 0) public = true
                    }
                    override fun visitAnnotation(descriptor: String, visible: Boolean): AnnotationVisitor? {
                        if (isDeprecationAnnotation(descriptor)) deprecated = true
                        return null
                    }
                    override fun visitField(access: Int, name: String, descriptor: String, signature: String?, value: Any?): FieldVisitor? {
                        if (!api(access)) return null
                        var dep = access and Opcodes.ACC_DEPRECATED != 0
                        return object : FieldVisitor(Opcodes.ASM9) {
                            override fun visitAnnotation(d: String, visible: Boolean): AnnotationVisitor? {
                                if (isDeprecationAnnotation(d)) dep = true
                                return null
                            }
                            override fun visitEnd() {
                                out += Member("field", name, descriptor, dep)
                            }
                        }
                    }
                    override fun visitMethod(access: Int, name: String, descriptor: String, signature: String?, exceptions: Array<out String>?): MethodVisitor? {
                        if (!api(access) || name == "<clinit>") return null
                        var dep = access and Opcodes.ACC_DEPRECATED != 0
                        return object : MethodVisitor(Opcodes.ASM9) {
                            override fun visitAnnotation(d: String, visible: Boolean): AnnotationVisitor? {
                                if (isDeprecationAnnotation(d)) dep = true
                                return null
                            }
                            override fun visitEnd() {
                                out += Member("method", name, descriptor, dep)
                            }
                        }
                    }
                },
                ClassReader.SKIP_CODE or ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES,
            )
            return if (public) ClassData(deprecated, out) else null
        }
    }
}

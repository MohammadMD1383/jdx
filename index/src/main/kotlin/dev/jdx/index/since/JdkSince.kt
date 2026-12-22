package dev.jdx.index.since

import dev.jdx.index.artifact.HostJdk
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
    private val runningFeature: Int = HostJdk.feature(),
    private val runningClass: (String) -> ByteArray? = ::jrtClassBytes,
) {

    /**
     * One answered symbol: its canonical ref, `class` / `field` / `method`, and its release.
     * [preview] is true when that first release shipped it as a preview API (issue #296);
     * [finalSince] is then the first release where it is a normal API, or null when it is
     * still preview in the running JDK.
     * [declaredSince] and [inheritedFrom] are set when the type declares the member only from
     * a later release but inherited it from a supertype before (issue #301): [since] is then the
     * earliest release the member resolves on the type, [declaredSince] the release of the
     * type's own declaration and [inheritedFrom] the supertype that declared it in [since].
     */
    public data class Hit(
        val ref: String,
        val kind: String,
        val since: Int,
        val orEarlier: Boolean,
        val preview: Boolean = false,
        val finalSince: Int? = null,
        val declaredSince: Int? = null,
        val inheritedFrom: String? = null,
        val deprecatedSince: Int? = null,
        val forRemoval: Boolean = false,
        val removalSince: Int? = null,
        /** The first release without it, when the running JDK no longer has it (issue #27). */
        val removedIn: Int? = null,
    ) {
        internal fun sinceText(running: Int): String = "since $since" + when {
            orEarlier -> " (or earlier)"
            !preview -> ""
            finalSince != null -> " (preview; final in $finalSince)"
            else -> " (preview; not final in JDK $running)"
        } + (if (declaredSince != null && inheritedFrom != null) " (inherited from $inheritedFrom before $declaredSince)" else "") +
            deprecatedText() + (removedIn?.let { " (removed in $it)" } ?: "")

        /** Issue #27 follow-up: `(deprecated in 9)`, `(deprecated for removal in 18)`. */
        private fun deprecatedText(): String {
            val n = deprecatedSince ?: return ""
            fun at(r: Int) = "in $r" + if (r <= since && orEarlier) " or earlier" else ""
            val removal = removalSince?.takeIf { forRemoval }
            return when {
                removal == null -> " (deprecated ${at(n)})"
                removal == n -> " (deprecated for removal ${at(n)})"
                else -> " (deprecated ${at(n)}, for removal ${at(removal)})"
            }
        }

        internal fun json(): String =
            "{\"ref\":${JsonEscape.quote(ref)},\"kind\":${JsonEscape.quote(kind)}," +
                "\"since\":$since,\"orEarlier\":$orEarlier" +
                (if (preview) ",\"preview\":true,\"finalSince\":${finalSince ?: "null"}" else "") +
                (
                    if (declaredSince != null && inheritedFrom != null) {
                        ",\"declaredSince\":$declaredSince,\"inheritedFrom\":${JsonEscape.quote(inheritedFrom)}"
                    } else {
                        ""
                    }
                    ) +
                (if (deprecatedSince != null) ",\"deprecatedSince\":$deprecatedSince,\"forRemoval\":$forRemoval,\"removalSince\":${removalSince ?: "null"}" else "") +
                (if (removedIn != null) ",\"removedIn\":$removedIn" else "") + "}"
    }

    /**
     * Set when the queried type does not declare the member and a supertype does (issue #295):
     * [type] is the queried type and [typeHit] its own release; the hits name the declaring type.
     */
    public data class Inherited(val type: String, val member: String, val typeHit: Hit)

    public sealed interface Outcome {
        public val exitCode: Int
        public fun renderText(): String
        public fun toJson(): String

        public data class Found(
            val query: String,
            val hits: List<Hit>,
            val source: String,
            val inherited: Inherited? = null,
            val running: Int = HostJdk.feature(),
        ) : Outcome {
            override val exitCode: Int get() = 0
            override fun renderText(): String {
                val width = minOf(hits.maxOf { it.ref.length }, 60)
                val lines = hits.map { h -> "${h.ref.padEnd(width)}  ${h.sinceText(running)}" }
                val note = inherited?.let { i ->
                    val from = hits.first().ref.substringBefore('#')
                    listOf("inherited: ${i.type} (${i.typeHit.sinceText(running)}) does not declare ${i.member}; found on $from")
                }.orEmpty()
                return (note + lines + "source: $source").joinToString("\n")
            }
            override fun toJson(): String {
                val results = hits.joinToString(",", "[", "]") { it.json() }
                val inheritedJson = inherited?.let { i ->
                    ",\"inheritedBy\":{\"type\":${JsonEscape.quote(i.type)},\"since\":${i.typeHit.since}," +
                        "\"orEarlier\":${i.typeHit.orEarlier},\"preview\":${i.typeHit.preview}," +
                        "\"finalSince\":${i.typeHit.finalSince ?: "null"}}"
                }.orEmpty()
                return envelopeJson(
                    ok = true,
                    command = "since",
                    query = query,
                    resultJson = "{\"results\":$results$inheritedJson,\"source\":${JsonEscape.quote(source)}}",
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

    /** A field or method in one release's signature data, with its preview markers. */
    private class Member(
        val kind: String,
        val name: String,
        val descriptor: String,
        val previewMarked: Boolean,
        val removalDeprecated: Boolean,
        val isStatic: Boolean = false,
        val deprecated: Boolean = false,
    )

    /** One class in one release: its preview markers, supertypes and members. */
    private class ClassData(
        val previewMarked: Boolean,
        val removalDeprecated: Boolean,
        val supertypes: List<String>,
        val members: List<Member>,
        val isInterface: Boolean = false,
        val deprecated: Boolean = false,
    )

    private class TypeHistory(val internal: String, val perRelease: java.util.SortedMap<Int, ClassData>)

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

        val histories = mutableMapOf<String, TypeHistory?>()
        val supHistory: (String) -> TypeHistory? = { histories.getOrPut(it) { history(index, it, publicOnly = false) } }
        val history = history(index, internal, publicOnly = true)
            ?: return fail(1, "$owner is not a type of the running JDK $runningFeature")
        val earliest = index.minRelease
        val typeHit = classHit(history, earliest)

        if (memberPart == null) return Outcome.Found(ref, listOf(typeHit), source, running = runningFeature)
        val name = memberPart.substringBefore('(').trim()
        val params = if ('(' in memberPart) normalize(memberPart.substringAfter('(').substringBeforeLast(')')) else null

        memberHits(history, name, params, earliest, supHistory).takeIf { it.isNotEmpty() }?.let {
            return Outcome.Found(ref, it, source, running = runningFeature)
        }
        // Not declared on the type itself: walk superclass then interfaces, breadth first,
        // like JVM member resolution (issue #295). The first supertype that declares it answers.
        val seen = mutableSetOf(internal)
        val queue = ArrayDeque(latest(history).supertypes)
        while (queue.isNotEmpty()) {
            val sup = queue.removeFirst()
            if (!seen.add(sup)) continue
            val declaring = supHistory(sup) ?: continue
            val hits = memberHits(declaring, name, params, earliest, supHistory)
            if (hits.isNotEmpty()) {
                val what = if (params != null) "$name($params)" else name
                return Outcome.Found(ref, hits, source, Inherited(dotted, what, typeHit), runningFeature)
            }
            queue.addAll(latest(declaring).supertypes)
        }
        val what = if (params != null) "$name($params)" else name
        return fail(1, "$dotted has no public member $what in the running JDK $runningFeature (declared or inherited)")
    }

    private fun latest(history: TypeHistory): ClassData = history.perRelease[history.perRelease.lastKey()]!!

    /**
     * Recently read type histories (`members --since` asks about one type per row, issue #27);
     * bounded, and a miss is cached too.
     */
    private val historyCache = object : LinkedHashMap<String, Any>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Any>?): Boolean = size > 256
    }

    /** release -> class data from ct.sym, plus the running image for the running release. */
    private fun history(index: CtSymIndex, internal: String, publicOnly: Boolean): TypeHistory? {
        val key = "$publicOnly:$internal"
        synchronized(historyCache) { historyCache[key] }?.let { return it as? TypeHistory }
        val read = readHistory(index, internal, publicOnly)
        synchronized(historyCache) { historyCache[key] = read ?: NO_HISTORY }
        return read
    }

    /**
     * The release label `members --since` prints for one member or type ref
     * (issue #27): `11`, `8 (or earlier)`, `9 (deprecated in 17)`, ... or null when
     * the ref is not a JDK API (a library type, a non-public member, a malformed ref).
     * When several overloads answer, null too: the caller passes a full signature.
     */
    public fun label(ref: String): String? {
        val found = query(ref) as? Outcome.Found ?: return null
        val hit = found.hits.singleOrNull() ?: return null
        return hit.sinceText(runningFeature).removePrefix("since ")
    }

    private fun readHistory(index: CtSymIndex, internal: String, publicOnly: Boolean): TypeHistory? {
        val perRelease = sortedMapOf<Int, ClassData>()
        index.classes[internal].orEmpty().forEach { (releases, entry) ->
            val data = classData(index.read(entry), apiOnly = false)
            releases.forEach { perRelease[it] = data }
        }
        if (runningFeature !in perRelease) {
            runningClass(internal)?.takeIf { !publicOnly || isPublic(it) }?.let { perRelease[runningFeature] = classData(it, apiOnly = true) }
        }
        return if (perRelease.isEmpty()) null else TypeHistory(internal, perRelease)
    }

    /**
     * Preview in a release (issue #296): ct.sym marks preview APIs with
     * `jdk.internal.PreviewFeature+Annotation` (JDK 14+), the runtime image with
     * `jdk.internal.javac.PreviewFeature`; JDK 12/13 preview APIs were instead introduced as
     * `@Deprecated(forRemoval=true)`, so in those two releases that counts too when the latest
     * release no longer deprecates it for removal.
     */
    private fun classPreviewIn(release: Int, data: ClassData, latest: ClassData): Boolean =
        data.previewMarked || (release in LEGACY_PREVIEW_RELEASES && data.removalDeprecated && !latest.removalDeprecated)

    private fun classHit(history: TypeHistory, earliest: Int): Hit {
        val dotted = history.internal.replace('/', '.')
        val latest = latest(history)
        val previewIn = history.perRelease.mapValues { (release, d) -> classPreviewIn(release, d, latest) }
        return withDeprecation(
            hitFor(dotted, "class", previewIn, earliest),
            history.perRelease.mapValues { it.value.deprecated },
            history.perRelease.mapValues { it.value.removalDeprecated },
        ).copy(removedIn = removedAfter(history.perRelease.lastKey()))
    }

    /**
     * Removed-in (issue #27): the release after [lastPresent] when that is before the running
     * JDK, so the running JDK no longer has the API. ct.sym covers every release in between.
     */
    private fun removedAfter(lastPresent: Int): Int? = if (lastPresent < runningFeature) lastPresent + 1 else null

    /**
     * Deprecated-in (issue #27 follow-up): the first release of the unbroken run of releases,
     * ending at the running one, in which the symbol is `@Deprecated`. Nothing when the running
     * JDK does not deprecate it (an API deprecated and later un-deprecated is not reported).
     */
    private fun withDeprecation(hit: Hit, deprecatedIn: Map<Int, Boolean>, removalIn: Map<Int, Boolean>): Hit {
        val first = lastRun(deprecatedIn) ?: return hit
        val removal = lastRun(removalIn)
        return hit.copy(deprecatedSince = first, forRemoval = removal != null, removalSince = removal)
    }

    /** First release of the unbroken `true` run that ends at the latest release, or null. */
    private fun lastRun(flags: Map<Int, Boolean>): Int? {
        val releases = flags.keys.sorted()
        if (releases.isEmpty() || flags[releases.last()] != true) return null
        var first = releases.last()
        for (r in releases.reversed()) if (flags[r] == true) first = r else break
        return first
    }

    private fun hitFor(ref: String, kind: String, previewIn: Map<Int, Boolean>, earliest: Int): Hit {
        val since = previewIn.keys.min()
        val preview = previewIn[since] == true
        val finalSince = if (preview) previewIn.entries.filter { !it.value }.minOfOrNull { it.key } else null
        return Hit(ref, kind, since, since <= earliest, preview, finalSince)
    }

    /**
     * The supertype that declares [key] for [internal] in [release], following JVM member
     * resolution (issue #301): the superclass chain first, then superinterfaces breadth first
     * (static interface methods are not inherited). Returns the declaring type's internal name
     * and whether the member was preview there in that release, or null.
     */
    private fun inheritedIn(
        internal: String,
        release: Int,
        key: Triple<String, String, String>,
        histories: (String) -> TypeHistory?,
    ): Pair<String, Boolean>? {
        val (kind, name, descriptor) = key
        fun declared(data: ClassData): Member? = data.members.firstOrNull {
            it.kind == kind && it.name == name && it.descriptor == descriptor &&
                !(data.isInterface && kind == "method" && it.isStatic)
        }
        val start = histories(internal)?.perRelease?.get(release) ?: return null
        val interfaces = ArrayDeque<String>()
        // superclass chain
        var cls: ClassData = start
        interfaces.addAll(if (start.isInterface) start.supertypes else start.supertypes.drop(1))
        while (!cls.isInterface) {
            val sup = cls.supertypes.firstOrNull() ?: break
            val supData = histories(sup)?.perRelease?.get(release) ?: break
            declared(supData)?.let { return sup to (supData.previewMarked || it.previewMarked) }
            interfaces.addAll(supData.supertypes.drop(1))
            cls = supData
        }
        val seen = mutableSetOf<String>()
        while (interfaces.isNotEmpty()) {
            val sup = interfaces.removeFirst()
            if (!seen.add(sup)) continue
            val supData = histories(sup)?.perRelease?.get(release) ?: continue
            declared(supData)?.let { return sup to (supData.previewMarked || it.previewMarked) }
            interfaces.addAll(supData.supertypes)
        }
        return null
    }

    private fun memberHits(
        history: TypeHistory,
        name: String,
        params: String?,
        earliest: Int,
        histories: (String) -> TypeHistory?,
    ): List<Hit> {
        val dotted = history.internal.replace('/', '.')
        val latestClass = latest(history)
        // (kind, name, descriptor) -> release -> preview in that release
        val seen = linkedMapOf<Triple<String, String, String>, MutableMap<Int, Boolean>>()
        val deprecatedIn = mutableMapOf<Triple<String, String, String>, MutableMap<Int, Boolean>>()
        val removalIn = mutableMapOf<Triple<String, String, String>, MutableMap<Int, Boolean>>()
        val latestMember = mutableMapOf<Triple<String, String, String>, Member>()
        for ((_, data) in history.perRelease) {
            for (m in data.members) if (m.name == name) latestMember[Triple(m.kind, m.name, m.descriptor)] = m
        }
        for ((release, data) in history.perRelease) {
            val classPreview = classPreviewIn(release, data, latestClass)
            for (m in data.members) {
                if (m.name != name) continue
                val key = Triple(m.kind, m.name, m.descriptor)
                val last = latestMember.getValue(key)
                val preview = classPreview || m.previewMarked ||
                    (release in LEGACY_PREVIEW_RELEASES && m.removalDeprecated && !last.removalDeprecated)
                seen.getOrPut(key) { sortedMapOf() }[release] = preview
                deprecatedIn.getOrPut(key) { sortedMapOf() }[release] = m.deprecated
                removalIn.getOrPut(key) { sortedMapOf() }[release] = m.removalDeprecated
            }
        }
        return seen
            .filter { (k, _) -> params == null || (k.first == "method" && normalize(parameterText(k.third)) == params) }
            .map { (k, previewIn) ->
                val hit = withDeprecation(sinceHit(history, dotted, k, previewIn, earliest, histories), deprecatedIn.getValue(k), removalIn.getValue(k))
                // Removed only when it no longer resolves on the type at all: a member that moved
                // up to a supertype is still there for callers (issue #27).
                val lastDeclared = previewIn.keys.max()
                val typeLast = history.perRelease.lastKey()
                val removed = when {
                    lastDeclared < typeLast && inheritedIn(history.internal, typeLast, k, histories) != null -> null
                    lastDeclared < typeLast -> lastDeclared + 1
                    else -> removedAfter(typeLast)
                }
                if (removed == null) hit else hit.copy(removedIn = removed)
            }
            .sortedWith(compareBy<Hit>({ it.since }, { it.ref }))
    }

    private fun sinceHit(
        history: TypeHistory,
        dotted: String,
        k: Triple<String, String, String>,
        previewIn: Map<Int, Boolean>,
        earliest: Int,
        histories: (String) -> TypeHistory?,
    ): Hit {
        val shown = if (k.first == "method") "$dotted#${k.second}(${parameterText(k.third)})" else "$dotted#${k.second}"
        val declared = hitFor(shown, k.first, previewIn, earliest)
        // issue #301: an override added later; the member resolved on the type before
        if (k.second == "<init>" || declared.orEarlier) return declared
        val before = history.perRelease.keys.filter { it < declared.since }
        val inherited = before.mapNotNull { r -> inheritedIn(history.internal, r, k, histories)?.let { r to it } }
        if (inherited.isEmpty()) return declared
        val merged = sortedMapOf<Int, Boolean>().apply {
            putAll(previewIn)
            inherited.forEach { (r, found) -> put(r, found.second) }
        }
        return hitFor(shown, k.first, merged, earliest).copy(
            declaredSince = declared.since,
            inheritedFrom = inherited.first().second.first.replace('/', '.'),
        )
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
        private val NO_HISTORY = Any()

        /** Releases whose preview APIs were marked only by `@Deprecated(forRemoval = true)` (JEP 12 before the annotation). */
        private val LEGACY_PREVIEW_RELEASES = 12..13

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

        private fun isPreviewAnnotation(descriptor: String): Boolean =
            descriptor.startsWith("Ljdk/internal/") && "PreviewFeature" in descriptor

        /** Watches one annotation list for preview markers and `@Deprecated(forRemoval = true)`. */
        private class Markers {
            var preview = false
            var removal = false
            var deprecated = false

            fun visit(descriptor: String): AnnotationVisitor? {
                if (isPreviewAnnotation(descriptor)) preview = true
                if (descriptor != "Ljava/lang/Deprecated;") return null
                deprecated = true
                return object : AnnotationVisitor(Opcodes.ASM9) {
                    override fun visit(name: String?, value: Any?) {
                        if (name == "forRemoval" && value == true) removal = true
                    }
                }
            }
        }

        /**
         * Supertypes, preview markers, fields and methods of a class file; [apiOnly] keeps
         * public/protected, non-synthetic members (ct.sym has only those).
         */
        private fun classData(bytes: ByteArray, apiOnly: Boolean): ClassData {
            val out = mutableListOf<Member>()
            val classMarkers = Markers()
            val supertypes = mutableListOf<String>()
            var isInterface = false
            var classDeprecated = false
            fun api(access: Int) = !apiOnly ||
                (access and (Opcodes.ACC_PUBLIC or Opcodes.ACC_PROTECTED) != 0 && access and Opcodes.ACC_SYNTHETIC == 0)
            ClassReader(bytes).accept(
                object : ClassVisitor(Opcodes.ASM9) {
                    override fun visit(version: Int, access: Int, name: String, signature: String?, superName: String?, interfaces: Array<out String>?) {
                        isInterface = access and Opcodes.ACC_INTERFACE != 0
                        classDeprecated = access and Opcodes.ACC_DEPRECATED != 0
                        superName?.let { supertypes += it }
                        interfaces?.let { supertypes += it }
                    }
                    override fun visitAnnotation(descriptor: String, visible: Boolean): AnnotationVisitor? = classMarkers.visit(descriptor)
                    override fun visitField(access: Int, name: String, descriptor: String, signature: String?, value: Any?): FieldVisitor? {
                        if (!api(access)) return null
                        val markers = Markers()
                        return object : FieldVisitor(Opcodes.ASM9) {
                            override fun visitAnnotation(d: String, visible: Boolean): AnnotationVisitor? = markers.visit(d)
                            override fun visitEnd() {
                                out += Member(
                                    "field", name, descriptor, markers.preview, markers.removal, access and Opcodes.ACC_STATIC != 0,
                                    markers.deprecated || access and Opcodes.ACC_DEPRECATED != 0,
                                )
                            }
                        }
                    }
                    override fun visitMethod(access: Int, name: String, descriptor: String, signature: String?, exceptions: Array<out String>?): MethodVisitor? {
                        if (!api(access) || name == "<clinit>") return null
                        val markers = Markers()
                        return object : MethodVisitor(Opcodes.ASM9) {
                            override fun visitAnnotation(d: String, visible: Boolean): AnnotationVisitor? = markers.visit(d)
                            override fun visitEnd() {
                                out += Member(
                                    "method", name, descriptor, markers.preview, markers.removal, access and Opcodes.ACC_STATIC != 0,
                                    markers.deprecated || access and Opcodes.ACC_DEPRECATED != 0,
                                )
                            }
                        }
                    }
                },
                ClassReader.SKIP_CODE or ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES,
            )
            return ClassData(classMarkers.preview, classMarkers.removal, supertypes, out, isInterface, classDeprecated || classMarkers.deprecated)
        }
    }
}

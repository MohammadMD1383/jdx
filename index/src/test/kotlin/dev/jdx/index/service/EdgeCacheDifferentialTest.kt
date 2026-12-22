package dev.jdx.index.service

import dev.jdx.core.model.WarningCode
import dev.jdx.index.artifact.ArtifactLoader
import dev.jdx.index.artifact.ArtifactTestJars
import dev.jdx.index.asm.buildClass
import dev.jdx.index.refs.EdgeCache
import dev.jdx.index.service.JdxService.RootsSpec
import dev.jdx.index.service.JdxService.ServiceOutcome
import dev.jdx.testsupport.fixtures.GroovyFixtureJars
import dev.jdx.testsupport.fixtures.ScalaFixtureJars
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.util.zip.CRC32
import kotlin.random.Random
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Handle
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.ClassNode

/**
 * Generative differential and fault-injection tests for the edge cache (issue #255,
 * slice of #5). Seeded random call graphs must answer `usages`, `callers` and `calls`
 * byte-identically cache-off, cold and warm; damaged `.edges` / `.supers` files and
 * replaced or broken jars must fall back to the live scan with the same answer.
 */
@Tag("tier2")
class EdgeCacheDifferentialTest {

    private val tempDir: Path = Files.createTempDirectory("edge-cache-diff-test")

    private fun roots(vararg jars: Path): RootsSpec =
        RootsSpec(jarSpecs = jars.map { it.toString() }, includeJdk = false)

    private fun <T> withCache(dir: Path, block: () -> T): T {
        JdxService.edgeCacheOverride = EdgeCache(dir)
        try {
            return block()
        } finally {
            JdxService.edgeCacheOverride = null
        }
    }

    private fun live(query: () -> ServiceOutcome): ServiceOutcome {
        JdxService.edgeCacheOverride = null
        return query()
    }

    private fun assertSame(actual: ServiceOutcome, expected: ServiceOutcome, label: String) {
        withClue(label) {
            actual.renderText(false) shouldBe expected.renderText(false)
            actual shouldBe expected
            actual.exitCode shouldBe expected.exitCode
        }
    }

    /** A seeded random graph: classes `g.C0..`, static methods `m0..`, static int fields `f0..`. */
    private data class Graph(val classes: Int, val methods: Int, val jar: Path)

    private fun randomGraph(seed: Int): Graph {
        val rnd = Random(seed)
        val classes = 3 + rnd.nextInt(4)
        val methods = 1 + rnd.nextInt(3)
        val entries = LinkedHashMap<String, ByteArray>()
        for (c in 0 until classes) {
            val superName = if (c > 0 && rnd.nextInt(3) == 0) "g/C${rnd.nextInt(c)}" else "java/lang/Object"
            entries["g/C$c.class"] = buildClass("g/C$c", superName = superName) {
                field(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "f0", "I", null, null)
                for (m in 0 until methods) {
                    method(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "m$m", "()V", null, null) {
                        repeat(rnd.nextInt(5)) {
                            val target = rnd.nextInt(classes)
                            when (rnd.nextInt(4)) {
                                0, 1 -> invoke(Opcodes.INVOKESTATIC, "g/C$target", "m${rnd.nextInt(methods)}", "()V")
                                2 -> fieldInsn(Opcodes.GETSTATIC, "g/C$target", "f0", "I")
                                else -> typeInsn(Opcodes.NEW, "g/C$target")
                            }
                        }
                    }
                }
            }
        }
        val jar = ArtifactTestJars.craftJar(tempDir.resolve("gen-$seed.jar"), entries)
        return Graph(classes, methods, jar)
    }

    private fun queries(g: Graph): List<Pair<String, () -> ServiceOutcome>> = buildList {
        for (c in 0 until g.classes) {
            add("usages g.C$c" to { JdxService.usages("g.C$c", roots(g.jar)) })
            add("usages g.C$c#f0" to { JdxService.usages("g.C$c#f0", roots(g.jar)) })
            for (m in 0 until g.methods) {
                add("callers g.C$c#m$m" to { JdxService.callers("g.C$c#m$m", roots(g.jar)) })
                add("calls g.C$c#m$m()" to { JdxService.calls("g.C$c#m$m()", roots(g.jar)) })
            }
        }
    }

    @Test
    fun `generated call graphs answer identically cache-off, cold and warm`() {
        for (seed in 1..4) {
            val g = randomGraph(seed)
            val qs = queries(g)
            val expected = qs.map { (_, q) -> live(q) }
            val dir = tempDir.resolve("edges-gen-$seed")
            withCache(dir) {
                // first pass: the first query is cold, the rest warm on the same file
                qs.forEachIndexed { i, (label, q) -> assertSame(q(), expected[i], "seed $seed cold/warm $label") }
                qs.forEachIndexed { i, (label, q) -> assertSame(q(), expected[i], "seed $seed warm $label") }
            }
            edgeFiles(dir).size shouldBe 1
        }
    }

    private fun edgeFiles(dir: Path): List<Path> =
        Files.list(dir).use { s -> s.filter { it.fileName.toString().endsWith(".edges") }.sorted().toList() }

    private fun superFiles(dir: Path): List<Path> =
        Files.list(dir).use { s -> s.filter { it.fileName.toString().endsWith(".supers") }.sorted().toList() }

    /** Rewrites the 8-byte big-endian CRC32 trailer so only the structure is wrong. */
    private fun fixCrc(bytes: ByteArray): ByteArray {
        if (bytes.size < 8) return bytes
        val crc = CRC32().apply { update(bytes, 0, bytes.size - 8) }.value
        for (i in 0 until 8) bytes[bytes.size - 1 - i] = (crc ushr (8 * i)).toByte()
        return bytes
    }

    /** Named ways to damage a cache file, from crude to CRC-preserving. */
    private val mutations: List<Pair<String, (ByteArray) -> ByteArray>> = listOf(
        "empty" to { _ -> ByteArray(0) },
        "garbage" to { b -> Random(7).nextBytes(b.size) },
        "truncated-half" to { b -> b.copyOf(b.size / 2) },
        "truncated-trailer" to { b -> b.copyOf(b.size - 3) },
        "bit-flip" to { b -> b.copyOf().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 0x10).toByte() } },
        "trailing-junk" to { b -> b + byteArrayOf(1, 2, 3) },
        "trailing-junk-crc-fixed" to { b -> fixCrc(b.copyOf(b.size - 8) + byteArrayOf(1, 2, 3) + ByteArray(8)) },
        "body-cut-crc-fixed" to { b -> fixCrc(b.copyOf(b.size - 8).copyOf((b.size - 8) * 3 / 4) + ByteArray(8)) },
    )

    @Test
    fun `damaged edge files fall back to the live scan and are rewritten`() {
        val jar = buildCallsCaseJar(tempDir)
        val usagesJar = buildUsagesCaseJar(tempDir)
        val qs: List<Pair<String, () -> ServiceOutcome>> = listOf(
            "callers" to { JdxService.callers("c.Lib#greet", roots(jar)) },
            "calls" to { JdxService.calls("c.App#run()", roots(jar)) },
            "usages" to { JdxService.usages("u.Lib", roots(usagesJar)) },
            "usages-member" to { JdxService.usages("u.Lib#greet", roots(usagesJar)) },
        )
        val expected = qs.map { (_, q) -> live(q) }
        for ((name, mutate) in mutations) {
            val dir = tempDir.resolve("edges-fault-$name")
            withCache(dir) { qs.forEach { (_, q) -> q() } }
            val files = edgeFiles(dir)
            files.size shouldBe 2
            val pristine = files.associateWith { Files.readAllBytes(it) }
            files.forEach { Files.write(it, mutate(Files.readAllBytes(it))) }
            withCache(dir) {
                qs.forEachIndexed { i, (label, q) -> assertSame(q(), expected[i], "$name $label") }
            }
            // the fallback rewrote a good file: same bytes as the first write, warm answers still agree
            files.forEach { f -> withClue("$name rewrite ${f.fileName}") { Files.readAllBytes(f).contentEquals(pristine[f]) shouldBe true } }
            withCache(dir) {
                qs.forEachIndexed { i, (label, q) -> assertSame(q(), expected[i], "$name rewarm $label") }
            }
        }
    }

    @Test
    fun `damaged supertype files fall back to the live walk`() {
        val jar = buildHierarchyCaseJar(tempDir)
        val q = { JdxService.hierarchy("h.Iface", roots(jar)) }
        val qBase = { JdxService.hierarchy("h.Base", roots(jar)) }
        val expected = live(q)
        val expectedBase = live(qBase)
        for ((name, mutate) in mutations) {
            val dir = tempDir.resolve("supers-fault-$name")
            withCache(dir) { q() }
            val files = superFiles(dir)
            files.size shouldBe 1
            files.forEach { Files.write(it, mutate(Files.readAllBytes(it))) }
            withCache(dir) {
                assertSame(q(), expected, "$name h.Iface")
                assertSame(qBase(), expectedBase, "$name h.Base")
            }
        }
    }

    @Test
    fun `a jar replaced after caching is rescanned, not served stale`() {
        val jar = tempDir.resolve("swap/lib.jar")
        Files.createDirectories(jar.parent)
        val first = randomGraph(101).jar
        val second = randomGraph(202).jar
        Files.copy(first, jar)
        val dir = tempDir.resolve("edges-swap")
        val probe = { JdxService.callers("g.C0#m0", roots(jar)) }
        val usages = { JdxService.usages("g.C1", roots(jar)) }
        withCache(dir) { probe(); usages() }
        val mtime = Files.getLastModifiedTime(jar).toMillis()
        Files.copy(second, jar, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        Files.setLastModifiedTime(jar, FileTime.fromMillis(mtime + 5_000))
        val expectedProbe = live(probe)
        val expectedUsages = live(usages)
        withCache(dir) {
            assertSame(probe(), expectedProbe, "swapped callers")
            assertSame(usages(), expectedUsages, "swapped usages")
        }
        // same size and mtime but different content would be served stale by design
        // (size+mtime is the documented key); only the changed-stamp case is asserted.
    }

    @Test
    fun `a corrupt jar answers the same with and without the cache`() {
        val good = buildCallsCaseJar(tempDir)
        val broken = tempDir.resolve("broken/broken.jar")
        Files.createDirectories(broken.parent)
        Files.write(broken, Files.readAllBytes(good).copyOf(Files.size(good).toInt() / 2))
        val qs: List<Pair<String, () -> ServiceOutcome>> = listOf(
            "callers-broken" to { JdxService.callers("c.Lib#greet", roots(broken)) },
            "callers-both" to { JdxService.callers("c.Lib#greet", roots(good, broken)) },
            "usages-both" to { JdxService.usages("c.Lib", roots(good, broken)) },
        )
        val expected = qs.map { (_, q) -> live(q) }
        val dir = tempDir.resolve("edges-broken")
        withCache(dir) {
            qs.forEachIndexed { i, (label, q) -> assertSame(q(), expected[i], "cold $label") }
            qs.forEachIndexed { i, (label, q) -> assertSame(q(), expected[i], "warm $label") }
        }
    }

    @Test
    fun `usages over throws, annotations, inherited members and unnameable classes answer identically cache-off, cold and warm`() {
        val annoWriter = org.objectweb.asm.ClassWriter(0).apply {
            visit(
                Opcodes.V21,
                Opcodes.ACC_PUBLIC or Opcodes.ACC_INTERFACE or Opcodes.ACC_ABSTRACT or Opcodes.ACC_ANNOTATION,
                "m/Tag",
                null,
                "java/lang/Object",
                arrayOf("java/lang/annotation/Annotation"),
            )
            visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_ABSTRACT, "value", "()Ljava/lang/String;", null, null).visitEnd()
            visitEnd()
        }
        val exClass = buildClass("m/Boom", superName = "java/lang/Exception") {}
        val baseClass = buildClass("m/Base") {
            method(Opcodes.ACC_PUBLIC, "work", "()V", null, null) {
                code(Opcodes.RETURN to null)
            }
        }
        val subClass = buildClass("m/Sub", superName = "m/Base") {}
        val callerOfInherited = buildClass("m/Client") {
            method(Opcodes.ACC_PUBLIC, "go", "(Lm/Sub;)V", null, null) {
                code(Opcodes.ALOAD to 1)
                invoke(Opcodes.INVOKEVIRTUAL, "m/Sub", "work", "()V")
                code(Opcodes.RETURN to null)
            }
        }
        val throwsAndAnno = org.objectweb.asm.ClassWriter(0).apply {
            visit(Opcodes.V21, Opcodes.ACC_PUBLIC, "m/User", null, "java/lang/Object", null)
            visitAnnotation("Lm/Tag;", true).apply {
                visit("value", "ok")
                visitEnd()
            }
            val m = visitMethod(Opcodes.ACC_PUBLIC, "fail", "()V", null, arrayOf("m/Boom"))
            m.visitCode()
            m.visitInsn(Opcodes.RETURN)
            m.visitMaxs(0, 1)
            m.visitEnd()
            visitEnd()
        }
        val unnameable = buildClass("m/User\$\$Synthetic") {
            method(Opcodes.ACC_PUBLIC, "x", "()V", null, null) {
                code(Opcodes.RETURN to null)
            }
        }
        val jar = ArtifactTestJars.craftJar(
            tempDir.resolve("meta-indexed.jar"),
            mapOf(
                "m/Tag.class" to annoWriter.toByteArray(),
                "m/Boom.class" to exClass,
                "m/Base.class" to baseClass,
                "m/Sub.class" to subClass,
                "m/Client.class" to callerOfInherited,
                "m/User.class" to throwsAndAnno.toByteArray(),
                "m/User\$\$Synthetic.class" to unnameable,
                "m/Bad.class" to byteArrayOf(1, 2, 3, 4),
            ),
        )
        val r = roots(jar)
        val qs: List<Pair<String, () -> ServiceOutcome>> = listOf(
            "usages-boom-all" to { JdxService.usages("m.Boom", r) },
            "usages-boom-throw" to {
                JdxService.usages("m.Boom", r, JdxService.UsageOptions(kind = JdxService.UsageKindFilter.THROW))
            },
            "usages-tag-all" to { JdxService.usages("m.Tag", r) },
            "usages-tag-anno" to {
                JdxService.usages("m.Tag", r, JdxService.UsageOptions(kind = JdxService.UsageKindFilter.ANNOTATION))
            },
            "annotated-tag-where" to { JdxService.annotated("@m.Tag(value=ok)", r) },
            "usages-inherited-member" to { JdxService.usages("m.Base#work", r) },
            "usages-sub-inherited" to { JdxService.usages("m.Sub#work", r) },
        )
        val expected = qs.map { (_, q) -> live(q) }
        val dir = tempDir.resolve("edges-meta-indexed")
        withCache(dir) {
            qs.forEachIndexed { i, (label, q) -> assertSame(q(), expected[i], "cold $label") }
            qs.forEachIndexed { i, (label, q) -> assertSame(q(), expected[i], "warm $label") }
        }
    }

    /** Asserts every query answers the same cache-off, cold (its own empty cache) and warm; returns the live answers. */
    private fun assertCacheInvisible(name: String, qs: List<Pair<String, () -> ServiceOutcome>>): List<ServiceOutcome> =
        qs.mapIndexed { i, (label, q) ->
            val expected = live(q)
            withCache(tempDir.resolve("edges-$name-$i")) {
                assertSame(q(), expected, "$name cold $label")
                assertSame(q(), expected, "$name warm $label")
            }
            expected
        }

    private fun warningSubjects(outcome: ServiceOutcome, code: WarningCode): List<String?> =
        (outcome as ServiceOutcome.UsageList).listing.warnings.filter { it.code == code }.map { it.subject }

    /** Class [name] with a constructor and a `run()`; `run()` calls each `owner to method` as `()V`. */
    private fun runner(name: String, superName: String = "java/lang/Object", vararg calls: Pair<String, String>): ByteArray =
        buildClass(name, superName = superName) {
            method(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null) {
                code(Opcodes.RETURN to null)
            }
            method(Opcodes.ACC_PUBLIC, "run", "()V", null, null) {
                for ((owner, member) in calls) {
                    typeInsn(Opcodes.NEW, owner)
                    invoke(if (member == "<init>") Opcodes.INVOKESPECIAL else Opcodes.INVOKEVIRTUAL, owner, member, "()V")
                }
                code(Opcodes.RETURN to null)
            }
        }

    /** Breaks the deflate stream of [entry] in [jar], so listing it works and reading it throws. */
    private fun makeUnreadable(jar: Path, entry: String) {
        val bytes = Files.readAllBytes(jar)
        val name = entry.toByteArray()
        // First match is the local header: 30 fixed bytes, the name, the extra field, the data.
        val nameAt = (0..bytes.size - name.size).first { at -> name.indices.all { bytes[at + it] == name[it] } }
        val extraLength = (bytes[nameAt - 2].toInt() and 0xff) or ((bytes[nameAt - 1].toInt() and 0xff) shl 8)
        bytes[nameAt + name.size + extraLength] = 0xff.toByte() // reserved deflate block type
        Files.write(jar, bytes)
    }

    @Test
    fun `constructor usages warn about unnameable inlined classes and supertypes with the cache on`() {
        val inlined = "p/Host\$go\$\$inlined\$map\$1"
        val inlinedBase = "p/Host\$go\$\$inlined\$base\$1"
        val jar = ArtifactTestJars.craftJar(
            tempDir.resolve("inlined.jar"),
            mapOf(
                "p/T.class" to runner("p/T"),
                "p/Host.class" to runner("p/Host", calls = arrayOf("p/T" to "<init>", inlined to "<init>", "p/Grandkid" to "<init>")),
                "$inlined.class" to runner(inlined),
                "$inlinedBase.class" to runner(inlinedBase),
                // An unnameable superclass makes p.Kid unloadable; p.Grandkid loads, and warns on the way up.
                "p/Kid.class" to runner("p/Kid", superName = inlinedBase),
                "p/Grandkid.class" to runner("p/Grandkid", superName = "p/Kid"),
            ),
        )
        val (live) = assertCacheInvisible("inlined", listOf("p.T#<init>" to { JdxService.usages("p.T#<init>", roots(jar)) }))
        warningSubjects(live, WarningCode.UNNAMEABLE_CLASS).toSet() shouldBe setOf(inlined.replace('/', '.'), "p.Kid")
    }

    @Test
    fun `calls expands classes stored under a path that is not their name`() {
        val q = runner("p/Q", calls = arrayOf("p/R" to "run"))
        val t = runner("p/T")
        val moved = runner("p/R", calls = arrayOf("p/T" to "run"))
        val movedOnly = ArtifactTestJars.craftJar(
            tempDir.resolve("moved.jar"),
            mapOf("p/Q.class" to q, "p/T.class" to t, "classes/p/R.class" to moved),
        )
        val both = ArtifactTestJars.craftJar(
            tempDir.resolve("moved-both.jar"),
            mapOf(
                "p/Q.class" to q,
                "p/T.class" to t,
                "classes/p/R.class" to moved,
                "p/R.class" to runner("p/R", calls = arrayOf("p/T" to "<init>")),
            ),
        )
        val deep = JdxService.CallOptions(depth = 3)
        val answers = assertCacheInvisible(
            "moved",
            listOf(
                "moved only" to { JdxService.calls("p.Q#run", roots(movedOnly), deep) },
                "both copies" to { JdxService.calls("p.Q#run", roots(both), deep) },
                "two roots" to { JdxService.calls("p.Q#run", roots(both, movedOnly), deep) },
            ),
        )
        for (answer in answers) {
            answer.exitCode shouldBe 0
            answer.renderText(false) shouldContain "p.T#run()"
        }
        answers[1].renderText(false) shouldContain "p.T#<init>()"
    }

    @Test
    fun `warnings keep class entry order when unreadable, corrupt and unnameable classes mix`() {
        val garbage = byteArrayOf(1, 2, 3, 4)
        val late = "p/T\$\$z"
        val early = "p/T\$\$a"
        val jar = ArtifactTestJars.craftJar(
            tempDir.resolve("mixed-warnings.jar"),
            mapOf(
                "p/A.class" to runner("p/A", calls = arrayOf(late to "run")),
                "p/B.class" to runner("p/B"),
                "p/C.class" to runner("p/C", calls = arrayOf("p/Kaputt" to "run")),
                "p/D.class" to runner("p/D", calls = arrayOf(early to "run")),
                "p/E.class" to runner("p/E", calls = arrayOf("p/T" to "run")),
                "p/Aa.class" to garbage,
                "p/Kaputt.class" to garbage,
                "p/T.class" to runner("p/T"),
                "$early.class" to runner(early, superName = "p/T"),
                "$late.class" to runner(late, superName = "p/T"),
                "p/Z.class" to runner("p/Z"),
            ),
        )
        makeUnreadable(jar, "p/B.class")
        makeUnreadable(jar, "p/Z.class")
        val (type, member) = assertCacheInvisible(
            "mixed-warnings",
            listOf(
                "type" to { JdxService.usages("p.T", roots(jar)) },
                "member" to { JdxService.usages("p.T#run", roots(jar)) },
            ),
        )
        // Pins that the fixture really interleaves the kinds; a live scan reports in entry order.
        warningSubjects(type, WarningCode.CORRUPT_CLASS) shouldBe listOf("p.Aa", "p.B", "p.Kaputt", "p.Z")
        warningSubjects(member, WarningCode.CORRUPT_CLASS) shouldBe listOf("p.B", "p.Kaputt", "p.Z")
        warningSubjects(member, WarningCode.UNNAMEABLE_CLASS) shouldBe listOf("p.T\$\$z", "p.T\$\$a")
    }

    @Test
    fun `a warm member query reads no class outside the target's own subtypes`() {
        val classes = tempDir.resolve("selective/classes")
        val files = mapOf(
            "p/T.class" to runner("p/T"),
            "p/Sub.class" to runner("p/Sub", superName = "p/T"),
            "p/Caller.class" to runner("p/Caller", calls = arrayOf("p/Sub" to "run", "p/T" to "run")),
            // same member name on an unrelated owner: a live scan loads p.Other to rule it out
            "p/OtherCaller.class" to runner("p/OtherCaller", calls = arrayOf("p/Other" to "run")),
            "p/Other.class" to runner("p/Other"),
            "p/Bystander.class" to runner("p/Bystander"),
        )
        for ((name, bytes) in files) {
            val file = classes.resolve(name)
            Files.createDirectories(file.parent)
            Files.write(file, bytes)
        }
        val query = { JdxService.usages("p.T#run", roots(classes)) }
        val expected = live(query)
        expected.exitCode shouldBe 0
        val dir = tempDir.resolve("edges-selective")
        withCache(dir) { assertSame(query(), expected, "cold") }
        // Ruin every class a selective query has no business reading, keeping its cache stamp.
        ruinKeepingStamp(classes, files.keys - setOf("p/T.class", "p/Sub.class"))
        (live(query) == expected) shouldBe false
        withCache(dir) { assertSame(query(), expected, "warm") }
    }

    @Test
    fun `samples, Object members and annotated recipes answer identically cache-off, cold and warm`() {
        fun withToString(name: String, deprecated: Boolean) = buildClass(name) {
            if (deprecated) annotate("Ljava/lang/Deprecated;", true).visitEnd()
            method(Opcodes.ACC_PUBLIC, "toString", "()Ljava/lang/String;", null, null) {
                code(Opcodes.ACONST_NULL to null, Opcodes.ARETURN to null)
            }
        }
        val jar = ArtifactTestJars.craftJar(
            tempDir.resolve("shapes.jar"),
            mapOf(
                "java/lang/Object.class" to withToString("java/lang/Object", deprecated = false),
                "java/lang/Deprecated.class" to buildClass(
                    "java/lang/Deprecated",
                    access = Opcodes.ACC_PUBLIC or Opcodes.ACC_INTERFACE or Opcodes.ACC_ABSTRACT or Opcodes.ACC_ANNOTATION,
                    interfaces = arrayOf("java/lang/annotation/Annotation"),
                ),
                "q/Lib.class" to runner("q/Lib"),
                "q/Overrides.class" to withToString("q/Overrides", deprecated = true),
                "q/App.class" to buildClass("q/App") {
                    method(Opcodes.ACC_PUBLIC, "go", "()V", null, null) {
                        annotation("Ljava/lang/Deprecated;", true).visitEnd()
                        for (owner in listOf("q/Overrides", "q/Lib", "java/lang/Object")) {
                            typeInsn(Opcodes.NEW, owner)
                            invoke(Opcodes.INVOKEVIRTUAL, owner, "toString", "()Ljava/lang/String;")
                            code(Opcodes.POP to null)
                        }
                        typeInsn(Opcodes.NEW, "q/Lib")
                        invoke(Opcodes.INVOKEVIRTUAL, "q/Lib", "run", "()V")
                        code(Opcodes.RETURN to null)
                    }
                },
            ),
        )
        val answers = assertCacheInvisible(
            "shapes",
            listOf(
                "samples" to { JdxService.samples("q.Lib#run", roots(jar)) },
                "samples type" to { JdxService.samples("q.Lib", roots(jar)) },
                "Object#toString" to { JdxService.usages("java.lang.Object#toString", roots(jar)) },
                "annotated deprecated" to { JdxService.annotated("deprecated", roots(jar)) },
            ),
        )
        answers.map { it.exitCode } shouldBe listOf(0, 0, 0, 0)
    }

    @Test
    fun `scala object, operator and unnameable names answer identically cache-off, cold and warm`() {
        assumeTrue(ScalaFixtureJars.available(), "no Scala fixture corpus")
        val base = "dev.jdx.scalafix"
        for (version in listOf(2, 3)) {
            val entries = ArtifactLoader.openJar(ScalaFixtureJars.jar(version).toPath()).use { root ->
                root.classEntryPaths().associateWith { path -> root.openClass(path).use { it.readBytes() } }
            }.toMutableMap()
            // A broken signature must not surface in a graph answer: warm runs load fewer classes.
            val holder = ClassNode().also { ClassReader(entries.getValue("dev/jdx/scalafix/Overloads.class")).accept(it, 0) }
            holder.visibleAnnotations?.firstOrNull { it.desc == "Lscala/reflect/ScalaSignature;" }?.let { it.values[1] = "garbage" }
            entries["dev/jdx/scalafix/Overloads.class"] = ClassWriter(0).also(holder::accept).toByteArray()

            val jar = ArtifactTestJars.craftJar(tempDir.resolve("scala-$version.jar"), entries)
            val answers = assertCacheInvisible(
                "scala-$version",
                listOf(
                    "object" to { JdxService.usages("$base.Shape$", roots(jar)) },
                    "object member" to { JdxService.usages("$base.Shape$#Default", roots(jar)) },
                    "operator class" to { JdxService.usages("$base.\$bar\$greater", roots(jar)) },
                    "operator class member" to { JdxService.usages("$base.\$bar\$greater#run", roots(jar)) },
                    "class" to { JdxService.usages("$base.Shape#area", roots(jar)) },
                ),
            )
            answers.map { it.exitCode } shouldBe List(answers.size) { 0 }
            // The type-level query reports every class it could not name, and only those.
            val unnameable = warningSubjects(answers[0], WarningCode.UNNAMEABLE_CLASS)
            unnameable.contains("$base.Anonymous\$\$anon\$1") shouldBe true
            unnameable.all { "$$" in it.orEmpty() } shouldBe true
            answers[1].renderText(false) shouldContain "$base.\$bar\$greater#run()"
            for (answer in answers) warningSubjects(answer, WarningCode.SCALA_SIGNATURE_UNREADABLE) shouldBe emptyList()

            val trees = assertCacheInvisible(
                "scala-$version-hierarchy",
                listOf(
                    "class" to { JdxService.hierarchy("$base.Shape", roots(jar)) },
                    "object" to { JdxService.hierarchy("$base.Unit1$", roots(jar)) },
                    "operator class" to { JdxService.hierarchy("$base.\$bar\$greater", roots(jar)) },
                ),
            )
            trees[0].renderText(false) shouldContain "$base.Unit1$"
            for (tree in trees) {
                val subjects = (tree as ServiceOutcome.Hierarchy).listing.warnings
                    .filter { it.code == WarningCode.UNNAMEABLE_CLASS }.map { it.subject }
                subjects.contains("$base.Anonymous\$\$anon\$1") shouldBe true
            }
        }
    }

    @Test
    fun `scala objects keep their kind in search and hierarchy cache-off, cold and warm`() {
        assumeTrue(ScalaFixtureJars.available(), "no Scala fixture corpus")
        // The real library: enough matches that `search` answers from the class table.
        for ((version, library) in listOf(2 to ScalaFixtureJars.scala2Library(), 3 to ScalaFixtureJars.scala3Library())) {
            val roots = roots(library.toPath())
            val objects = JdxService.SearchOptions(kind = JdxService.SearchKindFilter.OBJECT, limit = 100_000)
            val (all, onlyObjects) = assertCacheInvisible(
                "scala-library-$version",
                listOf(
                    "all kinds" to { JdxService.search("*", roots, JdxService.SearchOptions(limit = 100_000)) },
                    "objects" to { JdxService.search("*", roots, objects) },
                    "hierarchy" to { JdxService.hierarchy("scala.Option", roots) },
                    "hierarchy of an interface" to { JdxService.hierarchy("scala.Function1", roots) },
                ),
            )
            val kinds = (all as ServiceOutcome.SearchList).listing.hits.associate { it.ref to it.kind }
            kinds["scala.Predef$"] shouldBe "object"
            kinds["scala.Option"] shouldBe "class"
            val found = (onlyObjects as ServiceOutcome.SearchList).listing.hits.map { it.ref }
            found.contains("scala.None$") shouldBe true
            found.toSet() shouldBe kinds.filterValues { it == "object" }.keys
        }
    }

    @Test
    fun `hierarchy keeps the warnings of classes it cannot load with the cache on`() {
        val inlined = "p/Host\$go\$\$inlined\$map\$1"
        val garbage = byteArrayOf(1, 2, 3, 4)
        val entries = mapOf(
            "p/T.class" to runner("p/T"),
            "p/Sub.class" to runner("p/Sub", superName = "p/T"),
            "p/SubSub.class" to runner("p/SubSub", superName = "p/Sub"),
            "$inlined.class" to runner(inlined),
            // Kid cannot be loaded; Grandkid can, and a live walk warns about Kid on the way up.
            "p/Kid.class" to runner("p/Kid", superName = inlined),
            "p/Grandkid.class" to runner("p/Grandkid", superName = "p/Kid"),
            "p/Bad.class" to garbage,
            "p/Alone.class" to runner("p/Alone"),
            "p/Face.class" to buildClass(
                "p/Face",
                access = Opcodes.ACC_PUBLIC or Opcodes.ACC_INTERFACE or Opcodes.ACC_ABSTRACT,
            ),
            "p/FaceImpl.class" to buildClass("p/FaceImpl", interfaces = arrayOf("p/Face")),
        )
        val jar = ArtifactTestJars.craftJar(tempDir.resolve("hierarchy-warnings.jar"), entries)
        val unreadable = ArtifactTestJars.craftJar(tempDir.resolve("hierarchy-unreadable.jar"), entries)
        makeUnreadable(unreadable, "p/Alone.class")
        val direct = JdxService.HierarchyOptions(directOnly = true)
        val answers = assertCacheInvisible(
            "hierarchy-warnings",
            listOf(
                "class" to { JdxService.hierarchy("p.T", roots(jar)) },
                "leaf" to { JdxService.hierarchy("p.Alone", roots(jar)) },
                "interface" to { JdxService.hierarchy("p.Face", roots(jar)) },
                "direct" to { JdxService.hierarchy("p.T", roots(jar), direct) },
                "two roots" to { JdxService.hierarchy("p.T", roots(jar, unreadable)) },
                "unreadable" to { JdxService.hierarchy("p.T", roots(unreadable)) },
            ),
        )
        for ((i, answer) in answers.withIndex()) {
            val warnings = (answer as ServiceOutcome.Hierarchy).listing.warnings
            warnings.filter { it.code == WarningCode.UNNAMEABLE_CLASS }.map { it.subject }.toSet() shouldBe
                setOf(inlined.replace('/', '.'), "p.Kid")
            warnings.filter { it.code == WarningCode.CORRUPT_CLASS }.map { it.subject } shouldBe
                if (i == answers.lastIndex) listOf("p.Alone", "p.Bad") else listOf("p.Bad")
        }
    }

    @Test
    fun `a warm hierarchy loads no class that cannot reach the target`() {
        val classes = tempDir.resolve("selective-hierarchy/classes")
        val files = mapOf(
            "p/T.class" to runner("p/T"),
            "p/Sub.class" to runner("p/Sub", superName = "p/T"),
            "p/Other.class" to runner("p/Other"),
            "p/OtherSub.class" to runner("p/OtherSub", superName = "p/Other"),
        )
        for ((name, bytes) in files) {
            val file = classes.resolve(name)
            Files.createDirectories(file.parent)
            Files.write(file, bytes)
        }
        val query = { JdxService.hierarchy("p.T", roots(classes)) }
        val expected = live(query)
        val dir = tempDir.resolve("supers-selective")
        withCache(dir) { assertSame(query(), expected, "cold") }
        ruinKeepingStamp(classes, listOf("p/Other.class", "p/OtherSub.class"))
        (live(query) == expected) shouldBe false
        withCache(dir) { assertSame(query(), expected, "warm") }
    }

    /** Zeroes class files without changing the size and mtime a class directory's cache key is built from. */
    private fun ruinKeepingStamp(classes: Path, names: Collection<String>) {
        for (name in names) {
            val file = classes.resolve(name)
            val stamp = Files.getLastModifiedTime(file)
            Files.write(file, ByteArray(Files.size(file).toInt()))
            Files.setLastModifiedTime(file, stamp)
        }
    }

    private val interfaceAccess = Opcodes.ACC_PUBLIC or Opcodes.ACC_INTERFACE or Opcodes.ACC_ABSTRACT

    /** Enough classes of every kind for `search` to answer from the class table (issue #356). */
    private fun kindsCorpus(): Map<String, ByteArray> = buildMap {
        for (i in 0 until 200) {
            val name = "s/K%03d".format(i)
            val access = when (i % 5) {
                0 -> interfaceAccess
                1 -> Opcodes.ACC_PUBLIC or Opcodes.ACC_ENUM
                2 -> interfaceAccess or Opcodes.ACC_ANNOTATION
                else -> Opcodes.ACC_PUBLIC
            }
            put("$name.class", buildClass(name, access = access))
        }
    }

    @Test
    fun `search answers identically cache-off, cold and warm for every kind and unloadable classes`() {
        val inlined = "s/K001\$\$inlined\$map\$1"
        val jar = ArtifactTestJars.craftJar(
            tempDir.resolve("kinds.jar"),
            kindsCorpus() + mapOf(
                "$inlined.class" to buildClass(inlined),
                "s/K1Bad.class" to byteArrayOf(1, 2, 3, 4),
                "s/K1Unreadable.class" to buildClass("s/K1Unreadable"),
            ),
        )
        makeUnreadable(jar, "s/K1Unreadable.class")
        val small = ArtifactTestJars.craftJar(tempDir.resolve("kinds-small.jar"), mapOf("s/K000.class" to buildClass("s/K000")))
        fun options(kind: JdxService.SearchKindFilter = JdxService.SearchKindFilter.ALL) =
            JdxService.SearchOptions(kind = kind, limit = 1000)
        val answers = assertCacheInvisible(
            "kinds",
            JdxService.SearchKindFilter.entries.map { kind ->
                "kind $kind" to { JdxService.search("*K*", roots(jar), options(kind)) }
            } + listOf(
                "substring" to { JdxService.search("k1", roots(jar), options()) },
                "regex" to { JdxService.search("K1.*", roots(jar), options().copy(regex = true)) },
                "fuzzy" to { JdxService.search("Kx11", roots(jar), options().copy(fuzzy = true)) },
                "limited" to { JdxService.search("*K*", roots(jar), options().copy(limit = 3)) },
                "shadowed" to { JdxService.search("*K*", roots(small, jar), options()) },
            ),
        )
        val all = (answers[JdxService.SearchKindFilter.ALL.ordinal] as ServiceOutcome.SearchList).listing
        all.warnings.map { it.subject } shouldBe listOf("s.K1Bad", "s.K1Unreadable", inlined.replace('/', '.'))
        all.hits.map { it.kind }.toSet() shouldBe setOf("annotation", "class", "enum", "interface")
    }

    private fun writeClasses(name: String, files: Map<String, ByteArray>): Path {
        val classes = tempDir.resolve("$name/classes")
        for ((entry, bytes) in files) {
            val file = classes.resolve(entry)
            Files.createDirectories(file.parent)
            Files.write(file, bytes)
        }
        return classes
    }

    @Test
    fun `a warm search with many matches parses no class`() {
        val files = kindsCorpus()
        val classes = writeClasses("search-selective", files)
        val query = { JdxService.search("*K*", roots(classes), JdxService.SearchOptions(limit = 1000)) }
        val expected = live(query)
        val dir = tempDir.resolve("table-search")
        withCache(dir) { assertSame(query(), expected, "cold") }
        ruinKeepingStamp(classes, files.keys)
        (live(query) == expected) shouldBe false
        withCache(dir) { assertSame(query(), expected, "warm") }
    }

    /** A class whose `go()` creates one method reference per interface in [interfaces]. */
    private fun capturing(name: String, vararg interfaces: String): ByteArray = buildClass(name) {
        val metafactory = Handle(
            Opcodes.H_INVOKESTATIC,
            "java/lang/invoke/LambdaMetafactory",
            "metafactory",
            "(Ljava/lang/invoke/MethodHandles\$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;" +
                "Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodHandle;Ljava/lang/invoke/MethodType;)" +
                "Ljava/lang/invoke/CallSite;",
            false,
        )
        val sam = Type.getMethodType("()V")
        method(Opcodes.ACC_PUBLIC, "go", "()V", null, null) {
            for (target in interfaces) {
                invokeDynamic("run", "()L$target;", metafactory, sam, Handle(Opcodes.H_INVOKESTATIC, name, "body", "()V", false), sam)
                code(Opcodes.POP to null)
            }
            code(Opcodes.RETURN to null)
        }
    }

    @Test
    fun `hierarchy lambdas answer identically cache-off, cold and warm and warm reads only matching classes`() {
        val hidden = "p/Face\$\$x"
        val files = mapOf(
            "p/Face.class" to buildClass("p/Face", access = interfaceAccess),
            "p/SubFace.class" to buildClass("p/SubFace", access = interfaceAccess, interfaces = arrayOf("p/Face")),
            "p/Other.class" to buildClass("p/Other", access = interfaceAccess),
            // Cannot be loaded, so a lambda typed as it never matches, but asking for it warns.
            "$hidden.class" to buildClass(hidden, access = interfaceAccess, interfaces = arrayOf("p/Face")),
            "p/Direct.class" to capturing("p/Direct", "p/Face"),
            "p/ViaSub.class" to capturing("p/ViaSub", "p/Other", "p/SubFace", "missing/Face"),
            "p/Hidden.class" to capturing("p/Hidden", hidden),
            "p/OtherOnly.class" to capturing("p/OtherOnly", "p/Other"),
            "p/A\$\$inlined.class" to capturing("p/A\$\$inlined", "p/Face"),
            "p/Plain.class" to runner("p/Plain"),
        )
        val jar = ArtifactTestJars.craftJar(tempDir.resolve("lambdas.jar"), files)
        val unreadable = ArtifactTestJars.craftJar(tempDir.resolve("lambdas-unreadable.jar"), files)
        makeUnreadable(unreadable, "p/Direct.class")
        val answers = assertCacheInvisible(
            "lambdas",
            listOf(
                "all" to { JdxService.hierarchy("p.Face", roots(jar)) },
                "direct" to { JdxService.hierarchy("p.Face", roots(jar), JdxService.HierarchyOptions(directOnly = true)) },
                "none" to { JdxService.hierarchy("p.Plain", roots(jar)) },
                "filtered" to { JdxService.hierarchy("p.Face", roots(jar), JdxService.HierarchyOptions(exclude = "lambdas.jar")) },
                "unreadable" to { JdxService.hierarchy("p.Face", roots(unreadable)) },
            ),
        )
        answers[0].renderText(false) shouldContain "p.ViaSub"

        val classes = writeClasses("lambdas-selective", files)
        val query = { JdxService.hierarchy("p.Face", roots(classes)) }
        val expected = live(query)
        val dir = tempDir.resolve("table-lambdas")
        withCache(dir) { assertSame(query(), expected, "cold") }
        ruinKeepingStamp(classes, listOf("p/OtherOnly.class", "p/Plain.class", "p/Other.class"))
        (live(query) == expected) shouldBe false
        withCache(dir) { assertSame(query(), expected, "warm") }
    }

    @Test
    fun `a groovy trait answers identically cache-off, cold and warm, and stays an interface`() {
        assumeTrue(GroovyFixtureJars.available(), "no Groovy fixture jar")
        val roots = roots(GroovyFixtureJars.jar().toPath())
        val base = "dev.jdx.groovyfix"
        val answers = assertCacheInvisible(
            "groovy",
            listOf(
                "interfaces" to {
                    JdxService.search("*", roots, JdxService.SearchOptions(kind = JdxService.SearchKindFilter.INTERFACE, limit = 1000))
                },
                "usages" to { JdxService.usages("$base.Flying", roots) },
                "usages of a member" to { JdxService.usages("$base.Flying#fly", roots) },
                "hierarchy" to { JdxService.hierarchy("$base.Flying", roots) },
            ),
        )
        answers[0].renderText(false) shouldContain "$base.Flying"
        answers[3].renderText(false) shouldContain "$base.Bird"
    }
}

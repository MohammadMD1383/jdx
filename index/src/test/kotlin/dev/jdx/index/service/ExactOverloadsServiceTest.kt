package dev.jdx.index.service

import dev.jdx.index.artifact.ArtifactTestJars
import dev.jdx.index.service.JdxService.RootsSpec
import dev.jdx.index.service.JdxService.ServiceOutcome
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * A parameter list names one overload: a qualified type is that type and no namesake, and
 * an overload the type inherits is not mistaken for a looser match it declares.
 */
@Tag("tier2")
class ExactOverloadsServiceTest {

    @TempDir
    private lateinit var tempDir: Path

    private val sources = mapOf(
        "Dates" to """
            package a;
            import java.util.Date;
            import java.util.Map;
            public class Dates {
                /** Doc util. */
                public void m(Date d) { String mark = "util"; }
                /** Doc sql. */
                public void m(java.sql.Date d) { String mark = "sql"; }
                public void m(Date[] d) { String mark = "util array"; }
                public Dates(Date d) { String mark = "new util"; }
                public Dates(java.sql.Date d) { String mark = "new sql"; }
                public void one(Date d) { String mark = "one"; }
                public void entry(Map.Entry<String, String> e) { String mark = "entry"; }
                public <T> void generic(T t) { String mark = "generic"; }
            }
        """,
        "Names" to """
            package a;
            public class Names {
                public void list(java.util.List<String> l) { String mark = "util list"; }
                public void list(java.awt.List l) { String mark = "awt list"; }
                public void awt(java.awt.List l) { String mark = "awt only"; }
                public void both(int i) { String mark = "int"; }
                public void both(Integer i) { String mark = "Integer"; }
                public void boxed(Integer i) { String mark = "boxed"; }
                public void array(int i) { String mark = "no array"; }
                public void array(int[] i) { String mark = "array"; }
                public void text(String s) { String mark = "text"; }
                public void any(Object o) { String mark = "any"; }
                public void entry(java.util.Map.Entry<String, String> e) { String mark = "entry"; }
            }
        """,
        "Base" to """
            package a;
            public class Base {
                public void put(int v) { String mark = "base int"; }
            }
        """,
        "Mid" to """
            package a;
            public class Mid extends Base {
                public void put(int[][] v) { String mark = "mid int[][]"; }
            }
        """,
        "Sub" to """
            package a;
            public class Sub extends Mid {
                public void put(int[] v) { String mark = "sub int[]"; }
                public void own(int[] v) { String mark = "own"; }
            }
        """,
        "Leaf" to """
            package a;
            public class Leaf extends Mid { }
        """,
        "Caller" to """
            package a;
            public class Caller {
                void util(Dates d) { d.m(new java.util.Date()); }
                void sql(Dates d) { d.m(new java.sql.Date(0)); }
                void plain(Sub s) { s.put(1); }
                void array(Sub s) { s.put(new int[0]); }
                void leaf(Leaf l) { l.put(1); }
                void leafDeep(Leaf l) { l.put(new int[0][]); }
            }
        """,
    ).mapValues { it.value.trimIndent() }

    private fun roots(): RootsSpec {
        val src = tempDir.resolve("src/a").also { Files.createDirectories(it) }
        val files = sources.map { (name, text) -> src.resolve("$name.java").also { Files.writeString(it, text) }.toString() }
        val classes = tempDir.resolve("classes").also { Files.createDirectories(it) }
        val status = javax.tools.ToolProvider.getSystemJavaCompiler()
            .run(null, null, null, "--release", "17", "-d", classes.toString(), *files.toTypedArray())
        check(status == 0) { "javac failed: $status" }
        val jar = ArtifactTestJars.craftJar(
            tempDir.resolve("exact.jar"),
            sources.keys.associate { "a/$it.class" to Files.readAllBytes(classes.resolve("a/$it.class")) },
        )
        ArtifactTestJars.craftJar(
            tempDir.resolve("exact-sources.jar"),
            sources.entries.associate { "a/${it.key}.java" to it.value.toByteArray() },
        )
        return RootsSpec(jarSpecs = listOf(jar.toString()), includeJdk = false)
    }

    private fun signatureRefs(ref: String, roots: RootsSpec): List<String> =
        (JdxService.signature(ref, roots) as ServiceOutcome.SignatureList).block.signatures.map { it.canonicalRef }

    @Test
    fun `a qualified parameter type is that type only`() {
        val roots = roots()
        for ((type, mark) in listOf("java.util.Date" to "util", "java.sql.Date" to "sql", "java.util.Date[]" to "util array")) {
            val ref = "a.Dates#m($type)"
            withClue(ref) {
                signatureRefs(ref, roots) shouldBe listOf(ref)
                val body = JdxService.body(ref, roots)
                body.exitCode shouldBe 0
                body.renderText(false) shouldContain "\"$mark\""
            }
        }
        JdxService.doc("a.Dates#m(java.sql.Date)", roots).renderText(false) shouldContain "Doc sql."
        JdxService.body("a.Dates#<init>(java.sql.Date)", roots).renderText(false) shouldContain "\"new sql\""
        val callers = JdxService.callers("a.Dates#m(java.util.Date)", roots).renderText(false)
        callers shouldContain "a.Caller#util("
        callers shouldNotContain "a.Caller#sql("
    }

    @Test
    fun `a qualified type no overload takes is not found, and the answer names the real one`() {
        val roots = roots()
        for (outcome in listOf(
            JdxService.signature("a.Dates#one(java.sql.Date)", roots),
            JdxService.body("a.Dates#one(java.sql.Date)", roots),
            JdxService.usages("a.Dates#one(java.sql.Date)", roots),
        )) {
            outcome.exitCode shouldBe 1
            outcome.renderText(false) shouldContain "a.Dates#one(java.util.Date)"
        }
    }

    @Test
    fun `a simple name stays generous and never guesses`() {
        val roots = roots()
        val body = JdxService.body("a.Dates#m(Date)", roots)
        body.exitCode shouldBe 2
        body.renderText(false) shouldContain "a.Dates#m(java.util.Date)"
        body.renderText(false) shouldContain "a.Dates#m(java.sql.Date)"
        body.renderText(false) shouldNotContain "Date[]"
        val spellings = mapOf(
            "one(Date)" to "one",
            "one(java.util.Date)" to "one",
            "entry(java.util.Map\$Entry)" to "entry",
            "entry(java.util.Map.Entry)" to "entry",
            "entry(Map.Entry)" to "entry",
            "entry(Entry)" to "entry",
            "generic(T)" to "generic",
            "generic(java.lang.Object)" to "generic",
            "generic(Object)" to "generic",
        )
        for ((spelling, mark) in spellings) {
            withClue(spelling) {
                val outcome = JdxService.body("a.Dates#$spelling", roots)
                outcome.exitCode shouldBe 0
                outcome.renderText(false) shouldContain "\"$mark\""
            }
        }
    }

    @Test
    fun `a qualified kotlin built-in is its JVM type and no namesake`() {
        val roots = roots()
        val spellings = mapOf(
            "list(kotlin.collections.List)" to "util list",
            "list(kotlin.collections.MutableList)" to "util list",
            "list(java.util.List)" to "util list",
            "list(java.awt.List)" to "awt list",
            "boxed(kotlin.Int)" to "boxed",
            "array(kotlin.Int)" to "no array",
            "array(kotlin.IntArray)" to "array",
            "array(kotlin.Int[])" to "array",
            "text(kotlin.String)" to "text",
            "any(kotlin.Any)" to "any",
            "entry(kotlin.collections.Map.Entry)" to "entry",
        )
        for ((spelling, mark) in spellings) {
            withClue(spelling) {
                val body = JdxService.body("a.Names#$spelling", roots)
                body.exitCode shouldBe 0
                body.renderText(false) shouldContain "\"$mark\""
            }
        }
        JdxService.body("a.Names#awt(kotlin.collections.List)", roots).exitCode shouldBe 1
        // `Int` or `Int?`: the ref does not say, so neither is guessed.
        val both = JdxService.body("a.Names#both(kotlin.Int)", roots)
        both.exitCode shouldBe 2
        both.renderText(false) shouldContain "a.Names#both(java.lang.Integer)"
        // The array rule for inherited members sees through the Kotlin spelling too.
        JdxService.callers("a.Sub#put(kotlin.Int)", roots).renderText(false) shouldContain "a.Caller#plain("
        JdxService.callers("a.Sub#put(kotlin.IntArray)", roots).renderText(false) shouldContain "a.Caller#array("
    }

    @Test
    fun `an inherited overload is not mistaken for a declared array overload`() {
        val roots = roots()
        fun callers(ref: String) = JdxService.callers(ref, roots).renderText(false)
        fun usedFrom(ref: String) =
            (JdxService.usages(ref, roots) as ServiceOutcome.UsageList).listing.hits.map { it.fromRef }.toSet()

        usedFrom("a.Sub#put(int)") shouldBe setOf("a.Caller#plain(a.Sub)")
        usedFrom("a.Sub#put(int[])") shouldBe setOf("a.Caller#array(a.Sub)")
        // Two levels up, past a looser match in between.
        usedFrom("a.Leaf#put(int)") shouldBe setOf("a.Caller#leaf(a.Leaf)")
        callers("a.Sub#put(int)") shouldContain "a.Caller#plain("
        callers("a.Sub#put(int)") shouldNotContain "a.Caller#array("
        // Commands that only answer for declared members say so instead of showing another one.
        val body = JdxService.body("a.Sub#put(int)", roots)
        body.exitCode shouldBe 1
        body.renderText(false) shouldContain "a.Sub#put(int[])"
        JdxService.source("a.Sub", roots, JdxService.SourceOptions(aroundRef = "a.Sub#put(int)")).exitCode shouldBe 1
        // Nothing inherited fits better here, so the loose spelling still works.
        JdxService.body("a.Sub#own(int)", roots).renderText(false) shouldContain "\"own\""
    }
}

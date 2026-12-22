package dev.jdx.index.service

import dev.jdx.index.artifact.ArtifactTestJars
import dev.jdx.index.service.JdxService.RootsSpec
import dev.jdx.index.service.JdxService.ServiceOutcome
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * Issue #353: overloads that differ only in array dimensions are told apart when the ref
 * names one exactly, while looser spellings (varargs as an array or as the element, simple
 * names, type variables) keep finding a method nothing else matches better.
 */
@Tag("tier2")
class ArrayOverloadsServiceTest {

    @TempDir
    private lateinit var tempDir: Path

    /** Every overload of `put`, by the parameter type its canonical ref prints. */
    private val overloads = listOf(
        "int" to "int v",
        "int[]" to "int[] v",
        "int[][]" to "int[][] v",
        "java.lang.String" to "String v",
        "java.lang.String[]" to "String... v",
        "java.lang.Object" to "Object v",
        "java.lang.Object[]" to "T[] v",
        "java.util.List" to "java.util.List<String> v",
        "java.util.List[]" to "java.util.List<String>[] v",
    )

    private val source = buildString {
        appendLine("package a;")
        appendLine("public class Overloads<T> {")
        for ((canonical, parameter) in overloads) {
            appendLine("    /** Doc of $canonical. */")
            appendLine("    public void put($parameter) { String mark = \"put $canonical\"; }")
        }
        appendLine("    public Overloads(int v) { String mark = \"new int\"; }")
        appendLine("    public Overloads(int[] v) { String mark = \"new int[]\"; }")
        appendLine("    public void only(int... v) { String mark = \"only\"; }")
        appendLine("    public void deep(int[][] v) { String mark = \"deep\"; }")
        appendLine("    void callers() { put(1); put(new int[0]); only(1); }")
        appendLine("}")
    }

    /** Compiles [source] into a jar with a paired sources jar. */
    private fun roots(): RootsSpec {
        val file = tempDir.resolve("src/a/Overloads.java")
        Files.createDirectories(file.parent)
        Files.writeString(file, source)
        val classes = tempDir.resolve("classes").also { Files.createDirectories(it) }
        val status = javax.tools.ToolProvider.getSystemJavaCompiler()
            .run(null, null, null, "--release", "17", "-Xlint:none", "-d", classes.toString(), file.toString())
        check(status == 0) { "javac failed: $status" }
        val jar = ArtifactTestJars.craftJar(
            tempDir.resolve("overloads.jar"),
            mapOf("a/Overloads.class" to Files.readAllBytes(classes.resolve("a/Overloads.class"))),
        )
        ArtifactTestJars.craftJar(tempDir.resolve("overloads-sources.jar"), mapOf("a/Overloads.java" to source.toByteArray()))
        return RootsSpec(jarSpecs = listOf(jar.toString()), includeJdk = false)
    }

    private fun signatureRefs(outcome: ServiceOutcome): List<String> =
        Regex("a\\.Overloads#[^\\s\"]+\\)").findAll(outcome.toJson("signature").substringAfter("\"result\""))
            .map { it.value }.distinct().toList()

    @Test
    fun `every canonical ref names one overload in signature, body and doc`() {
        val roots = roots()
        for ((canonical, _) in overloads) {
            val ref = "a.Overloads#put($canonical)"
            withClue(ref) {
                signatureRefs(JdxService.signature(ref, roots)) shouldBe listOf(ref)
                val body = JdxService.body(ref, roots)
                body.exitCode shouldBe 0
                body.renderText(false) shouldContain "\"put $canonical\""
                val doc = JdxService.doc(ref, roots)
                doc.exitCode shouldBe 0
                doc.renderText(false) shouldContain "Doc of $canonical."
            }
        }
        for (param in listOf("int", "int[]")) {
            JdxService.body("a.Overloads#<init>($param)", roots).renderText(false) shouldContain "\"new $param\""
        }
    }

    @Test
    fun `usages and callers of one overload leave out the others`() {
        val roots = roots()
        for (param in listOf("int", "int[]")) {
            val ref = "a.Overloads#put($param)"
            val usages = JdxService.usages(ref, roots) as ServiceOutcome.UsageList
            usages.listing.hits.map { it.targetRef } shouldBe listOf(ref)
            JdxService.callers(ref, roots).renderText(false) shouldContain "a.Overloads#callers()"
        }
        JdxService.callers("a.Overloads#put(int[][])", roots).exitCode shouldBe 1
    }

    @Test
    fun `looser spellings still find the method`() {
        val roots = roots()
        val spellings = mapOf(
            "put(String)" to "put java.lang.String",
            "put(String...)" to "put java.lang.String[]",
            "put(String[])" to "put java.lang.String[]",
            "put(T[])" to "put java.lang.Object[]",
            "put(List)" to "put java.util.List",
            "put([I)V" to "put int[]",
            // Nothing takes a plain int, so the array is what can be meant.
            "only(int)" to "only",
            "only(int...)" to "only",
            "deep(int)" to "deep",
            "deep(int[])" to "deep",
        )
        for ((spelling, mark) in spellings) {
            withClue(spelling) {
                val body = JdxService.body("a.Overloads#$spelling", roots)
                body.exitCode shouldBe 0
                body.renderText(false) shouldContain "\"$mark\""
            }
        }
    }
}

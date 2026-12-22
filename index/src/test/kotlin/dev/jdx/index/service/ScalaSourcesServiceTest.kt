package dev.jdx.index.service

import dev.jdx.core.model.Origin
import dev.jdx.core.model.WarningCode
import dev.jdx.index.service.JdxService.BodyOptions
import dev.jdx.index.service.JdxService.RootsSpec
import dev.jdx.index.service.JdxService.ServiceOutcome
import dev.jdx.testsupport.fixtures.ScalaFixtureJars
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.random.Random
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** `body`, `source` and `doc` over real `.scala` files, by the positions scalac recorded (issue #351). */
@Tag("tier2")
class ScalaSourcesServiceTest {

    private val base = "dev.jdx.scalafix"

    private fun roots(version: Int): RootsSpec {
        assumeTrue(ScalaFixtureJars.available(), "no Scala fixture corpus")
        return RootsSpec(jarSpecs = listOf(ScalaFixtureJars.jar(version).absolutePath), includeJdk = false)
    }

    private fun body(ref: String, roots: RootsSpec, options: BodyOptions = BodyOptions()) =
        withClue(ref) { (JdxService.body("$base.$ref", roots, options) as ServiceOutcome.Body).block }

    @Test
    fun `scala 3 bodies are the source text`() {
        val roots = roots(3)
        for ((ref, text) in listOf(
            "Overloads#curried" to "def curried(a: Int)(b: Int)(c: => Int): Int = a + b + c",
            "Overloads#put(java.lang.String)" to "def put(x: String): String = prefix + x",
            "Shape\$Builder#withSize" to "def withSize(size: Int = 10): Builder = { this.size = size; this }",
            "Shape#largest" to "rest.foldLeft(first)((a, b) => ord.max(a, b))",
            "Shape#label" to "sealed abstract class Shape(val label: String) {",
            "Shape#counter" to "var counter: Int = 0",
            "Overloads#<init>" to "class Overloads(prefix: String) {",
            "Annotated#<init>" to "@SerialVersionUID(1L)\nclass Annotated:",
            "Annotated#marked" to "@inline\n  final def marked: Int = 1",
            "Scala3Only#second" to "def second: Option[A] = xs.drop(1).headOption",
            "Scala3Only\$package#topLevel" to "def topLevel(n: Int, by: Int = 2): Int = n * by",
        )) {
            val block = body(ref, roots)
            block.renderText() shouldContain text
            block.provenance.single().origin shouldBe Origin.SOURCES
        }
    }

    @Test
    fun `a member the compiler made up is reconstructed`() {
        body("Circle#hashCode", roots(3)).provenance.single().origin shouldNotBe Origin.SOURCES
    }

    @Test
    fun `scala 2 bodies come from the lexer and say so`() {
        val roots = roots(2)
        for ((ref, text) in listOf(
            "Overloads#curried" to "def curried(a: Int)(b: Int)(c: => Int): Int = a + b + c",
            "Shape\$Builder#withSize" to "def withSize(size: Int = 10): Builder = { this.size = size; this }",
            "Shape#largest" to "rest.foldLeft(first)((a, b) => ord.max(a, b))",
            "Shape#label" to "sealed abstract class Shape(val label: String) {",
            "Shape#counter" to "var counter: Int = 0",
            "Repo#::" to "def ::[B](b: B): List[B] = List(b)",
            "Overloads#<init>" to "class Overloads(prefix: String) {",
            "Scala2Only#intToCircle" to "implicit def intToCircle(n: Int): Circle = Circle(n.toDouble)",
        )) {
            val block = body(ref, roots)
            block.renderText() shouldContain text
            block.renderText() shouldContain "lexer output, not parsed source"
            block.provenance.single().origin shouldBe Origin.LEXER
        }
        JdxService.source("$base.Repo", roots).renderText(false) shouldContain "trait Repo[F[_], +A, -K] {"
        JdxService.doc("$base.Shape\$Builder", roots).renderText(false) shouldContain "A type that lives only inside an object."
    }

    @Test
    fun `scala 2 overloads are told apart by the line their code starts at`() {
        val roots = roots(2)
        body("Overloads#put(java.lang.String)", roots).renderText() shouldContain "def put(x: String): String = prefix + x"
        body("Overloads#put(scala.collection.immutable.List)", roots).renderText() shouldContain "def put(x: List[Int]): String = prefix + x"
    }

    @Test
    fun `scala 2 overloads on one line are ambiguous and reconstructed, not picked`() {
        val block = body("OneLine#same(java.lang.String)", roots(2))
        block.provenance.single().origin shouldNotBe Origin.LEXER
        block.warnings.single { it.code == WarningCode.SCALA_LEXER_DEGRADED }.message shouldContain "ambiguous: 2 declarations of same with 1 parameters"
    }

    @Test
    fun `a scala 2 file whose code has moved is refused`(@TempDir temp: Path) {
        assumeTrue(ScalaFixtureJars.available(), "no Scala fixture corpus")
        val jar = Files.copy(ScalaFixtureJars.jar(2).toPath(), temp.resolve("moved.jar"))
        rewriteSources(temp.resolve("moved-sources.jar"), version = 2) { "\n\n\n$it" }
        val block = body("Overloads#curried", RootsSpec(jarSpecs = listOf(jar.toString()), includeJdk = false))
        block.provenance.single().origin shouldNotBe Origin.LEXER
        block.warnings.map { it.code } shouldContain WarningCode.SCALA_LEXER_DEGRADED
    }

    @Test
    fun `source shows the whole scala file`() {
        val outcome = JdxService.source("$base.Repo", roots(3))
        outcome.exitCode shouldBe 0
        outcome.renderText(false) shouldContain "trait Repo[F[_], +A, -K] {"
    }

    @Test
    fun `scaladoc needs no sources jar`(@TempDir temp: Path) {
        assumeTrue(ScalaFixtureJars.available(), "no Scala fixture corpus")
        val alone = Files.copy(ScalaFixtureJars.jar(3).toPath(), temp.resolve("alone.jar"))
        val roots = RootsSpec(jarSpecs = listOf(alone.toString()), includeJdk = false)
        JdxService.doc("$base.Shape", roots).renderText(false) shouldContain "A sealed family with a case class, a case object and a companion."
        JdxService.doc("$base.Shape\$Builder", roots).renderText(false) shouldContain "A type that lives only inside an object."
        val undocumented = JdxService.doc("$base.Shape#area", roots)
        undocumented.exitCode shouldBe 1
        undocumented.renderText(false) shouldContain "no scaladoc comment"
        JdxService.doc("$base.Shape#area", roots(2)).renderText(false) shouldContain "Scala 2 class files do not keep it"
    }

    @Test
    fun `an edited source file is refused, wherever the edit is`(@TempDir temp: Path) {
        assumeTrue(ScalaFixtureJars.available(), "no Scala fixture corpus")
        val jar = Files.copy(ScalaFixtureJars.jar(3).toPath(), temp.resolve("edited.jar"))
        val roots = RootsSpec(jarSpecs = listOf(jar.toString()), includeJdk = false)
        val random = Random(351)
        repeat(12) { round ->
            rewriteSources(temp.resolve("edited-sources.jar")) { text ->
                val at = random.nextInt(text.length)
                if (round % 2 == 0) text.substring(0, at) + "x" + text.substring(at) else text.removeRange(at, at + 1)
            }
            val block = body("Overloads#curried", roots)
            withClue("round $round") {
                block.provenance.single().origin shouldNotBe Origin.SOURCES
                block.warnings.map { it.code } shouldContain WarningCode.SOURCES_VERSION_MISMATCH
            }
        }
        rewriteSources(temp.resolve("edited-sources.jar")) { it }
        body("Overloads#curried", roots).provenance.single().origin shouldBe Origin.SOURCES
    }

    private fun rewriteSources(target: Path, version: Int = 3, edit: (String) -> String) {
        ZipFile(ScalaFixtureJars.sourcesJar(version)).use { zip ->
            ZipOutputStream(Files.newOutputStream(target)).use { out ->
                for (entry in zip.entries().asSequence().filter { it.name.endsWith(".scala") }) {
                    val text = zip.getInputStream(entry).use { it.readBytes().toString(Charsets.UTF_8) }
                    out.putNextEntry(ZipEntry(entry.name))
                    out.write((if (entry.name.endsWith("Shapes.scala")) edit(text) else text).toByteArray())
                    out.closeEntry()
                }
            }
        }
    }
}

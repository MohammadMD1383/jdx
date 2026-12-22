package dev.jdx.index.service

import dev.jdx.core.ref.SymbolRefParseResult
import dev.jdx.core.ref.SymbolRefParser
import dev.jdx.core.ref.SymbolRefPrinter
import dev.jdx.decompile.DecompilerId
import dev.jdx.index.service.JdxService.MemberFilters
import dev.jdx.index.service.JdxService.MemberView
import dev.jdx.index.service.JdxService.RootsSpec
import dev.jdx.index.service.JdxService.ServiceOutcome
import dev.jdx.index.service.JdxService.SignatureOptions
import dev.jdx.testsupport.fixtures.ScalaFixtureJars
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/**
 * The Scala view through the service (issue #30), the same checks for both
 * compilers: which declarations come back, that refs round-trip through every
 * member command, and that `--view jvm` is the plain class file.
 */
@Tag("tier2")
class ScalaViewsServiceTest {

    private val base = "dev.jdx.scalafix"

    private fun roots(version: Int): RootsSpec {
        assumeTrue(ScalaFixtureJars.available(), "no Scala fixture corpus")
        return RootsSpec(jarSpecs = listOf(ScalaFixtureJars.jar(version).absolutePath), includeJdk = false)
    }

    private fun ok(outcome: ServiceOutcome): String {
        outcome.exitCode shouldBe 0
        return outcome.renderText(false)
    }

    @ParameterizedTest
    @ValueSource(ints = [2, 3])
    fun `overloads resolve to the declaration with the same erasure`(version: Int) {
        val roots = roots(version)
        fun put(parameters: String) = ok(JdxService.signature("$base.Overloads#put($parameters)", roots))
        put("int") shouldContain "def put(x: Int): java.lang.String"
        put("java.lang.String") shouldContain "def put(x: java.lang.String): java.lang.String"
        put("scala.collection.immutable.List") shouldContain "def put(x: scala.collection.immutable.List[Int]): java.lang.String"
        put("int[]") shouldContain "def put(x: Array[Int]): java.lang.String"
        // The spelling the Scala view prints works too.
        put("Int") shouldBe put("int")
        put("scala.Int") shouldBe put("int")
        put("scala.Predef.String") shouldBe put("java.lang.String")
        put("scala.List") shouldBe put("scala.collection.immutable.List")
        // Another package's `List` is no namesake of it (issue #366).
        JdxService.signature("$base.Overloads#put(java.util.List)", roots).exitCode shouldBe 1
    }

    @ParameterizedTest
    @ValueSource(ints = [2, 3])
    fun `an array overload is told apart from its element type`(version: Int) {
        // Issue #353: `put(Int)` also listed `put(Array[Int])`, and its body was ambiguous.
        val roots = roots(version)
        fun refs(parameters: String): List<String> {
            val outcome = JdxService.signature("$base.Overloads#put($parameters)", roots)
            return (outcome as ServiceOutcome.SignatureList).block.signatures.map { it.canonicalRef }
        }
        for (spelling in listOf("int", "Int")) refs(spelling) shouldBe listOf("$base.Overloads#put(int)")
        for (spelling in listOf("int[]", "Int[]")) refs(spelling) shouldBe listOf("$base.Overloads#put(int[])")
        // `javap`, because the decompiled text of this fixture does not parse (its `a name` method).
        val javap = JdxService.BodyOptions(engine = DecompilerId.JAVAP)
        ok(JdxService.body("$base.Overloads#put(Int)", roots, javap)) shouldContain "descriptor: (I)Ljava/lang/String;"
        ok(JdxService.body("$base.Overloads#put(Int[])", roots, javap)) shouldContain "descriptor: ([I)Ljava/lang/String;"
    }

    @ParameterizedTest
    @ValueSource(ints = [2, 3])
    fun `scala only shapes are visible`(version: Int) {
        val roots = roots(version)
        val overloads = ok(JdxService.outline("$base.Overloads", roots))
        overloads shouldContain "def curried(a: Int)(b: Int)(c: => Int): Int"
        overloads shouldContain "def withDefaults(a: Int, b: java.lang.String = ..., c: scala.Option[Int] = ...): Int"
        overloads shouldContain "def tuple(t: (Int, java.lang.String)): (java.lang.String, Int)"
        overloads shouldNotContain "\$default$"
        val shape = ok(JdxService.outline("$base.Shape", roots))
        shape shouldContain "static def largest[A <: dev.jdx.scalafix.Shape](first: A, rest: A*)(implicit ord: scala.math.Ordering[A]): A"
        shape shouldContain "property val label: java.lang.String"
        shape shouldContain "property static var counter: Int"
        shape shouldNotContain "counter_\$eq"
    }

    @ParameterizedTest
    @ValueSource(ints = [2, 3])
    fun `a symbolic method answers to its scala name`(version: Int) {
        val roots = roots(version)
        val text = ok(JdxService.signature("$base.Repo#::", roots))
        text shouldContain "def ::[B](b: B): scala.collection.immutable.List[B]"
        ok(JdxService.signature("$base.Repo#\$colon\$colon", roots)) shouldBe text
        ok(JdxService.signature("$base.Repo#+", roots)) shouldContain "def +(n: Int): Int"
    }

    @ParameterizedTest
    @ValueSource(ints = [2, 3])
    fun `an object is a type of its own`(version: Int) {
        val roots = roots(version)
        ok(JdxService.show("$base.Shape$", roots)) shouldContain "object dev.jdx.scalafix.Shape$"
        val nested = ok(JdxService.outline("$base.Shape\$Nested$", roots))
        nested shouldContain "def deep(x: Long): Long"
    }

    @ParameterizedTest
    @ValueSource(ints = [2, 3])
    fun `every listed ref finds its own member again`(version: Int) {
        val roots = roots(version)
        for (type in listOf("Shape", "Shape$", "Circle", "Repo", "Overloads", "Util", "Meters")) {
            val listing = (JdxService.outline("$base.$type", roots) as ServiceOutcome.MemberList).listing
            for (row in listing.groups.flatMap { it.rows }) {
                val parsed = (SymbolRefParser.parse(row.canonicalRef) as SymbolRefParseResult.Ok).ref
                SymbolRefPrinter.print(parsed) shouldBe row.canonicalRef
                val block = (JdxService.signature(row.canonicalRef, roots) as ServiceOutcome.SignatureList).block
                block.signatures.map { it.canonicalRef to it.signature } shouldContain (row.canonicalRef to row.signature)
            }
        }
    }

    @ParameterizedTest
    @ValueSource(ints = [2, 3])
    fun `the jvm view is the class file`(version: Int) {
        val roots = roots(version)
        val text = ok(JdxService.outline("$base.Shape", roots, MemberFilters(view = MemberView.JVM)))
        text shouldContain "public static int counter()"
        text shouldContain "counter_\$eq(int"
        text shouldNotContain "def "
        ok(JdxService.signature("$base.Shape#label()", roots, SignatureOptions(view = MemberView.JVM))) shouldContain
            "public java.lang.String label()"
    }

    @ParameterizedTest
    @ValueSource(ints = [2, 3])
    fun `a val has a body and callers like any method`(version: Int) {
        val roots = roots(version)
        val body = JdxService.body("$base.Circle#radius", roots)
        ok(body) shouldContain "radius()"
        ok(JdxService.body("$base.Repo#+", roots)) shouldContain "\$plus"
        ok(JdxService.callers("$base.Circle#radius", roots)) shouldContain "area"
    }
}

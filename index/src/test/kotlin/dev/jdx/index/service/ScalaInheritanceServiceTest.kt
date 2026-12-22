package dev.jdx.index.service

import dev.jdx.index.service.JdxService.MemberFilters
import dev.jdx.index.service.JdxService.MemberView
import dev.jdx.index.service.JdxService.RootsSpec
import dev.jdx.index.service.JdxService.ServiceOutcome
import dev.jdx.testsupport.fixtures.ScalaFixtureJars
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/** Inherited and mixed-in Scala members in the target's own terms (issue #352), for both compilers. */
@Tag("tier2")
class ScalaInheritanceServiceTest {

    private val base = "dev.jdx.scalafix"

    private fun roots(version: Int): RootsSpec {
        assumeTrue(ScalaFixtureJars.available(), "no Scala fixture corpus")
        return RootsSpec(jarSpecs = listOf(ScalaFixtureJars.jar(version).absolutePath), includeJdk = false)
    }

    private fun members(type: String, roots: RootsSpec, declaredBy: String? = null): List<String> {
        val listing = (JdxService.members("$base.$type", roots) as ServiceOutcome.MemberList).listing
        return listing.groups.filter { declaredBy == null || it.declaringType.binaryName == "$base.$declaredBy" }
            .flatMap { it.rows }.map { it.signature }
    }

    @ParameterizedTest
    @ValueSource(ints = [2, 3])
    fun `mixed-in members read in the class's terms`(version: Int) {
        val own = members("Ints", roots(version), declaredBy = "Ints")
        own shouldContain "def put(a: Int, n: Int = ...): scala.collection.immutable.List[Int]"
        own shouldContain "def pair[X](x: X, a: Int): (Int, X)"
        own shouldContain "def widen[B >: Int](b: => B): B"
        own shouldContain "def tag: java.lang.String"
        own shouldContain "def own: Int"
        own.none { "\$default$" in it } shouldBe true
    }

    @ParameterizedTest
    @ValueSource(ints = [2, 3])
    fun `an inherited abstract member reads in the target's terms`(version: Int) {
        val inherited = members("Ints", roots(version), declaredBy = "Container")
        inherited shouldContain "abstract def all: scala.collection.immutable.List[Int]"
        inherited shouldContain "abstract def convert[B](f: Int => B): scala.collection.immutable.List[B]"
    }

    @ParameterizedTest
    @ValueSource(ints = [2, 3])
    fun `arguments follow the whole chain and never capture a method's own parameter`(version: Int) {
        val roots = roots(version)
        val named = members("Named", roots)
        named shouldContain "def pair[X1](x: X1, a: (java.lang.String, scala.collection.immutable.List[X])): " +
            "((java.lang.String, scala.collection.immutable.List[X]), X1)"
        val leaf = members("Leaf", roots)
        leaf shouldContain "abstract def lookup(key: java.lang.String): scala.collection.immutable.List[Double]"
        leaf shouldContain "val origin: scala.Option[java.lang.String]"
        leaf shouldContain "abstract def all: scala.Option[(java.lang.String, scala.collection.immutable.List[Double])]"
    }

    @ParameterizedTest
    @ValueSource(ints = [2, 3])
    fun `linearisation picks the trait a mixed-in method comes from`(version: Int) {
        members("Picked", roots(version), declaredBy = "Picked") shouldContain "override def pick(high: Int): Int"
    }

    @ParameterizedTest
    @ValueSource(ints = [2, 3])
    fun `signature and outline agree on a mixed-in member`(version: Int) {
        val roots = roots(version)
        val listing = (JdxService.outline("$base.Ints", roots) as ServiceOutcome.MemberList).listing
        for (row in listing.groups.flatMap { it.rows }) {
            val block = (JdxService.signature(row.canonicalRef, roots) as ServiceOutcome.SignatureList).block
            block.signatures.map { it.canonicalRef to it.signature } shouldContain (row.canonicalRef to row.signature)
        }
        val jvm = JdxService.outline("$base.Ints", roots, MemberFilters(view = MemberView.JVM)).renderText(false)
        jvm shouldContain "java.lang.Object put(java.lang.Object"
        jvm shouldNotContain "def "
    }
}

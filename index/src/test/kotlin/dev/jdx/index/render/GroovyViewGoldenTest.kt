package dev.jdx.index.render

import dev.jdx.core.model.Origin
import dev.jdx.core.model.Provenance
import dev.jdx.core.model.Visibility
import dev.jdx.core.ref.SymbolRefParseResult
import dev.jdx.core.ref.SymbolRefParser
import dev.jdx.index.service.JdxService
import dev.jdx.index.service.JdxService.MemberFilters
import dev.jdx.index.service.JdxService.MemberView
import dev.jdx.index.service.JdxService.RootsSpec
import dev.jdx.index.service.JdxService.ServiceOutcome
import dev.jdx.testsupport.fixtures.GroovyFixtureJars
import dev.jdx.testsupport.golden.GoldenFiles
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.io.File
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail

/** The Groovy view over classes the real groovyc compiled (issue #30). */
@Tag("tier2")
class GroovyViewGoldenTest {

    private val names = listOf("Person", "Flying", "Bird", "Fast", "Mixed", "Point", "Pair", "Level")

    private fun roots(): RootsSpec {
        assumeTrue(GroovyFixtureJars.available(), "no Groovy fixture jar")
        return RootsSpec(jarSpecs = listOf(GroovyFixtureJars.jar().absolutePath), includeJdk = false)
    }

    @Test
    fun `text and json goldens`() {
        val roots = roots()
        val provenance = listOf(Provenance(artifact = "groovy-fixtures.jar", origin = Origin.BYTECODE))
        val contents = buildMap {
            for (name in names) {
                val binary = "dev.jdx.groovyfix.$name"
                val filters = MemberFilters(access = Visibility.entries.toSet())
                val listing = (JdxService.outline(binary, roots, filters) as? ServiceOutcome.MemberList)?.listing ?: fail("$binary: no list")
                val card = (JdxService.show(binary, roots) as? ServiceOutcome.Card)?.card ?: fail("$binary: no card")
                put("$name.outline.txt", listing.copy(provenance = provenance).renderText())
                put("$name.outline.json", listing.copy(provenance = provenance).toJson("outline"))
                put("$name.show.txt", card.copy(provenance = provenance).renderText())
                put("$name.show.json", card.copy(provenance = provenance).toJson("show"))
            }
        }
        GoldenFiles.verifyAll(File("src/test/resources/golden/groovy"), contents)
    }

    @Test
    fun `every listed ref finds its own member again`() {
        val roots = roots()
        for (name in names) {
            val listing = (JdxService.outline("dev.jdx.groovyfix.$name", roots) as ServiceOutcome.MemberList).listing
            for (row in listing.groups.flatMap { it.rows }) {
                // `def 'a quoted name'()` is legal Groovy and has no ref syntax.
                if (SymbolRefParser.parse(row.canonicalRef) !is SymbolRefParseResult.Ok) {
                    row.memberName shouldBe "a quoted name"
                    continue
                }
                val block = (JdxService.signature(row.canonicalRef, roots) as ServiceOutcome.SignatureList).block
                block.signatures.map { it.canonicalRef to it.signature } shouldContain (row.canonicalRef to row.signature)
            }
        }
    }

    @Test
    fun `the jvm view shows what groovyc generated`() {
        val outcome = JdxService.outline("dev.jdx.groovyfix.Person", roots(), MemberFilters(view = MemberView.JVM))
        val text = outcome.renderText(false)
        text shouldContain "public java.lang.String getName()"
        text shouldContain "getMetaClass()"
        text shouldNotContain "= ..."
    }

    @Test
    fun `a property has a body and its accessor has callers`() {
        val roots = roots()
        JdxService.body("dev.jdx.groovyfix.Person#name", roots).exitCode shouldBe 0
        JdxService.usages("dev.jdx.groovyfix.Person#getName", roots).exitCode shouldBe 1 // resolved; nothing calls it
    }
}

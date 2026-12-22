package dev.jdx.index.render

import dev.jdx.core.model.Origin
import dev.jdx.core.model.Provenance
import dev.jdx.core.model.Visibility
import dev.jdx.index.service.JdxService
import dev.jdx.index.service.JdxService.MemberFilters
import dev.jdx.index.service.JdxService.RootsSpec
import dev.jdx.index.service.JdxService.ServiceOutcome
import dev.jdx.testsupport.fixtures.ScalaFixtureJars
import dev.jdx.testsupport.golden.GoldenFiles
import java.io.File
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail

/**
 * Goldens for the Scala view (issue #30): `outline` and `show` over the fixtures as
 * Scala 2 and as Scala 3 compiled them. The shared sources are the same, so where the
 * two directories differ, the compilers do.
 */
@Tag("tier2")
class ScalaViewGoldenTest {

    @Test
    fun `scala 2 text and json goldens`() = verify(2, listOf("Shape", "Shape$", "Circle", "Repo", "Overloads", "Overloads\$Inner", "Util", "Meters", "Scala2Only", "Holder"))

    @Test
    fun `scala 3 text and json goldens`() = verify(3, listOf("Shape", "Shape$", "Circle", "Repo", "Overloads", "Overloads\$Inner", "Util", "Meters", "Scala3Only", "Scala3Only\$package", "Colour", "Show", "Show$"))

    private fun verify(version: Int, names: List<String>) {
        assumeTrue(ScalaFixtureJars.available(), "no Scala fixture corpus")
        val roots = RootsSpec(jarSpecs = listOf(ScalaFixtureJars.jar(version).absolutePath), includeJdk = false)
        val contents = buildMap {
            for (name in names) {
                val binary = "dev.jdx.scalafix.$name"
                val filters = MemberFilters(access = Visibility.entries.toSet())
                val listing = (JdxService.outline(binary, roots, filters) as? ServiceOutcome.MemberList)?.listing
                    ?: fail("$binary: expected a member list")
                val card = (JdxService.show(binary, roots) as? ServiceOutcome.Card)?.card ?: fail("$binary: expected a card")
                val key = name.replace('$', '_')
                val provenance = listOf(Provenance(artifact = "scala-fixtures.jar", origin = Origin.BYTECODE))
                put("$key.outline.txt", listing.copy(provenance = provenance).renderText())
                put("$key.outline.json", listing.copy(provenance = provenance).toJson("outline"))
                put("$key.show.txt", card.copy(provenance = provenance).renderText())
                put("$key.show.json", card.copy(provenance = provenance).toJson("show"))
            }
        }
        GoldenFiles.verifyAll(File("src/test/resources/golden/scala$version"), contents)
    }
}

package dev.jdx.index.service

import dev.jdx.index.refs.EdgeCache
import dev.jdx.index.service.JdxService.CallOptions
import dev.jdx.index.service.JdxService.RootsSpec
import dev.jdx.index.service.JdxService.ServiceOutcome
import dev.jdx.index.service.JdxService.UsageKindFilter
import dev.jdx.index.service.JdxService.UsageOptions
import io.kotest.matchers.shouldBe
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test

/**
 * Differential family for the opt-in edge cache (issue #225, slice 1 of #5): every
 * graph query answers byte-identically with the cache off, on a cold cache, and on
 * a warm one — text and structured outcome alike.
 */
@Tag("tier2")
class EdgeCacheServiceTest {

    private val tempDir: Path = Files.createTempDirectory("edge-cache-service-test")

    private fun roots(vararg jars: Path): RootsSpec =
        RootsSpec(jarSpecs = jars.map { it.toString() }, includeJdk = false)

    /** Runs [query] cache-off, cold and warm; all three must agree. */
    private fun assertSameWithCache(name: String, query: () -> ServiceOutcome) {
        JdxService.edgeCacheOverride = null
        val off = query()
        val cache = EdgeCache(tempDir.resolve("edges-$name"))
        try {
            JdxService.edgeCacheOverride = cache
            val cold = query()
            val files = Files.list(tempDir.resolve("edges-$name")).use { it.count() }
            val warm = query()
            cold.renderText(false) shouldBe off.renderText(false)
            warm.renderText(false) shouldBe off.renderText(false)
            cold shouldBe off
            warm shouldBe off
            cold.exitCode shouldBe off.exitCode
            (files > 0) shouldBe true
        } finally {
            JdxService.edgeCacheOverride = null
        }
    }

    @Test
    fun `usages answers identically with the cache`() {
        val jar = buildUsagesCaseJar(tempDir)
        assertSameWithCache("usages-type") { JdxService.usages("u.Lib", roots(jar)) }
        assertSameWithCache("usages-member") { JdxService.usages("u.Lib#greet", roots(jar)) }
        assertSameWithCache("usages-call") {
            JdxService.usages("u.Lib", roots(jar), UsageOptions(kind = UsageKindFilter.CALL))
        }
        assertSameWithCache("usages-in") {
            JdxService.usages("u.Lib", roots(jar), UsageOptions(inArtifact = "nothing*"))
        }
    }

    @Test
    fun `usages keeps file and line from cached edges`() {
        val jar = buildLinedUsagesJar(tempDir)
        assertSameWithCache("lined") { JdxService.usages("lined.Lib#greet", roots(jar)) }
        assertSameWithCache("lined-context") {
            JdxService.usages("lined.Lib#greet", roots(jar), UsageOptions(contextLines = 1))
        }
    }

    @Test
    fun `callers and calls answer identically with the cache`() {
        val jar = buildCallsCaseJar(tempDir)
        assertSameWithCache("calls") { JdxService.calls("c.App#run()", roots(jar)) }
        assertSameWithCache("calls-external") {
            JdxService.calls("c.App#run()", roots(jar), CallOptions(externalOnly = true))
        }
        val inherited = buildInheritedCallsCaseJar(tempDir)
        assertSameWithCache("callers-inherited") {
            JdxService.callers("c.Lib#greet", roots(jar, inherited))
        }
    }

    @Test
    fun `samples answer identically with the cache`() {
        val jar = buildSamplesCaseJar(tempDir)
        assertSameWithCache("samples") { JdxService.samples("s.Lib#greet", roots(jar)) }
    }
}

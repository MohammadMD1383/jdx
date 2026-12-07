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

    /** Unpacks [jar]'s entries into a fresh class directory (issue #251). */
    private fun unpack(jar: Path, name: String): Path {
        val dir = tempDir.resolve(name)
        java.util.zip.ZipFile(jar.toFile()).use { zip ->
            for (entry in zip.entries()) {
                if (entry.isDirectory) continue
                val out = dir.resolve(entry.name)
                Files.createDirectories(out.parent)
                zip.getInputStream(entry).use { Files.copy(it, out) }
            }
        }
        return dir
    }

    @Test
    fun `class directories answer identically with the cache`() {
        val dir = unpack(buildUsagesCaseJar(tempDir), "usages-classes")
        assertSameWithCache("dir-usages-type") { JdxService.usages("u.Lib", roots(dir)) }
        assertSameWithCache("dir-usages-member") { JdxService.usages("u.Lib#greet", roots(dir)) }
        val hdir = unpack(buildHierarchyCaseJar(tempDir), "hier-classes")
        assertSameWithCache("dir-hier") { JdxService.hierarchy("h.Base", roots(hdir)) }
    }

    @Test
    fun `hierarchy down answers identically with the supertype index`() {
        val jar = buildHierarchyCaseJar(tempDir)
        for (ref in listOf("h.Base", "h.Iface", "h.Middle", "h.Other", "h.Orphan")) {
            assertSameWithCache("hier-$ref") { JdxService.hierarchy(ref, roots(jar)) }
        }
        assertSameWithCache("hier-direct") {
            JdxService.hierarchy("h.Iface", roots(jar), JdxService.HierarchyOptions(directOnly = true))
        }
        assertSameWithCache("hier-in") {
            JdxService.hierarchy("h.Base", roots(jar), JdxService.HierarchyOptions(inArtifact = "nothing*"))
        }
        val supers = Files.list(tempDir.resolve("edges-hier-h.Base")).use { s ->
            s.filter { it.fileName.toString().endsWith(".supers") }.count()
        }
        supers shouldBe 1L
    }

    @Test
    fun `hierarchy over the JDK answers identically with the supertype index`() {
        val jdk = RootsSpec(jarSpecs = emptyList(), includeJdk = true)
        assertSameWithCache("hier-jdk") {
            JdxService.hierarchy("java.util.AbstractList", jdk, JdxService.HierarchyOptions(up = false, depth = 2))
        }
    }

    @Test
    fun `a corrupt supertype index falls back to the live walk`() {
        val jar = buildHierarchyCaseJar(tempDir)
        val dir = tempDir.resolve("edges-hier-corrupt")
        JdxService.edgeCacheOverride = null
        val off = JdxService.hierarchy("h.Iface", roots(jar))
        try {
            JdxService.edgeCacheOverride = EdgeCache(dir)
            JdxService.hierarchy("h.Iface", roots(jar))
            Files.list(dir).use { s -> s.filter { it.fileName.toString().endsWith(".supers") }.toList() }
                .forEach { Files.write(it, Files.readAllBytes(it).also { b -> b[b.size / 2] = (b[b.size / 2] + 1).toByte() }) }
            JdxService.hierarchy("h.Iface", roots(jar)) shouldBe off
        } finally {
            JdxService.edgeCacheOverride = null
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

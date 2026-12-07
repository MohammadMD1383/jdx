package dev.jdx.index.cache

import io.kotest.matchers.shouldBe
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** Issue #236: the edge-cache size `daemon status` / `health` report as `indexedArtifacts`. */
class EdgeCacheStatsTest {

    @TempDir
    private lateinit var cacheRoot: Path

    private fun edges(): Path = Files.createDirectories(cacheRoot.resolve("index").resolve("edges"))

    @Test
    fun `a missing edges directory is empty`() {
        EdgeCacheStats.under(cacheRoot) shouldBe EdgeCacheStats(0, 0)
        EdgeCacheStats.under(cacheRoot.resolve("does-not-exist")) shouldBe EdgeCacheStats()
    }

    @Test
    fun `counts edges files and their bytes only`() {
        val dir = edges()
        Files.write(dir.resolve("aaaa.edges"), ByteArray(100))
        Files.write(dir.resolve("bbbb.edges"), ByteArray(23))
        // A write in progress, an unrelated file and a directory never count.
        Files.write(dir.resolve("cccc.edges.tmp"), ByteArray(1000))
        Files.write(dir.resolve("notes.txt"), ByteArray(7))
        Files.createDirectories(dir.resolve("dddd.edges"))
        EdgeCacheStats.under(cacheRoot) shouldBe EdgeCacheStats(entries = 2, bytes = 123)
    }

    @Test
    fun `an edges path that is a file reads as empty, never throws`() {
        Files.createDirectories(cacheRoot.resolve("index"))
        Files.write(cacheRoot.resolve("index").resolve("edges"), ByteArray(5))
        EdgeCacheStats.under(cacheRoot) shouldBe EdgeCacheStats()
    }

    @Test
    fun `clear empties the stats`() {
        val dir = edges()
        Files.write(dir.resolve("aaaa.edges"), ByteArray(10))
        EdgeCacheStats.under(cacheRoot).entries shouldBe 1
        val service = CacheService(cacheRoot = cacheRoot, isDbPresent = { false })
        (service.clear() is CacheResult.Ok) shouldBe true
        EdgeCacheStats.under(cacheRoot) shouldBe EdgeCacheStats()
    }
}

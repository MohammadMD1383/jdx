package dev.jdx.index.cache

import dev.jdx.index.artifact.ArtifactLoader
import dev.jdx.index.artifact.ArtifactTestJars
import dev.jdx.index.asm.buildClass
import dev.jdx.index.refs.EdgeCache
import io.kotest.matchers.shouldBe
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.Opcodes

/**
 * Issue #236: the edge-cache size `daemon status` / `health` report as `indexedArtifacts`.
 * Issue #257: only files the next query would serve count; the rest are `stale`.
 */
@Tag("tier2")
class EdgeCacheStatsTest {

    @TempDir
    private lateinit var tempDir: Path

    private val cacheRoot: Path get() = tempDir.resolve("cache")

    private fun edges(): Path = Files.createDirectories(EdgeCache.dirUnder(cacheRoot))

    private fun jar(name: String): Path = ArtifactTestJars.craftJar(
        tempDir.resolve(name),
        mapOf(
            "app/A.class" to buildClass("app/A") {
                method(Opcodes.ACC_PUBLIC, "run", "()V", null, null) {
                    invoke(Opcodes.INVOKESTATIC, "lib/X", "m", "()V")
                    code(Opcodes.RETURN to null)
                }
            },
        ),
    )

    /** Scans [path] through the cache so its edge file exists; returns that file. */
    private fun cached(path: Path): Path {
        val cache = EdgeCache(edges())
        return ArtifactLoader.open(path).use { root ->
            val key = cache.keyFor(root, null)!!
            cache.scan(root, key) { _, _ -> }
            cache.fileFor(key).also { Files.isRegularFile(it) shouldBe true }
        }
    }

    @Test
    fun `a missing edges directory is empty`() {
        EdgeCacheStats.under(cacheRoot) shouldBe EdgeCacheStats(0, 0)
        EdgeCacheStats.under(cacheRoot.resolve("does-not-exist")) shouldBe EdgeCacheStats()
    }

    @Test
    fun `counts live edges files and their bytes`() {
        val a = cached(jar("a.jar"))
        val b = cached(jar("b.jar"))
        EdgeCacheStats.under(cacheRoot) shouldBe
            EdgeCacheStats(entries = 2, bytes = Files.size(a) + Files.size(b), stale = 0)
    }

    @Test
    fun `garbage, temp files, foreign files and directories`() {
        val dir = edges()
        val live = cached(jar("live.jar"))
        // Not a cache file the next query could serve: stale.
        Files.write(dir.resolve("aaaa.edges"), ByteArray(100))
        Files.write(dir.resolve("bbbb.edges"), ByteArray(3))
        // A write in progress, an unrelated file and a directory never count at all.
        Files.write(dir.resolve("cccc.edges.tmp"), ByteArray(1000))
        Files.write(dir.resolve("notes.txt"), ByteArray(7))
        Files.createDirectories(dir.resolve("dddd.edges"))
        EdgeCacheStats.under(cacheRoot) shouldBe EdgeCacheStats(entries = 1, bytes = Files.size(live), stale = 2)
    }

    @Test
    fun `a deleted or rebuilt jar moves its file to stale, gc brings it back to live only`() {
        val keepJar = jar("keep.jar")
        val keep = cached(keepJar)
        val goneJar = jar("gone.jar")
        cached(goneJar)
        val touchedJar = jar("touched.jar")
        cached(touchedJar)
        Files.delete(goneJar)
        Files.setLastModifiedTime(
            touchedJar,
            FileTime.fromMillis(Files.getLastModifiedTime(touchedJar).toMillis() + 5_000),
        )
        EdgeCacheStats.under(cacheRoot) shouldBe EdgeCacheStats(entries = 1, bytes = Files.size(keep), stale = 2)

        val service = CacheService(cacheRoot = cacheRoot, isDbPresent = { false })
        (service.gc(dryRun = false) is CacheResult.Ok) shouldBe true
        EdgeCacheStats.under(cacheRoot) shouldBe EdgeCacheStats(entries = 1, bytes = Files.size(keep), stale = 0)
    }

    @Test
    fun `a file renamed away from its identity is stale`() {
        val file = cached(jar("moved.jar"))
        Files.move(file, file.resolveSibling("0000000000000000.edges"))
        EdgeCacheStats.under(cacheRoot) shouldBe EdgeCacheStats(entries = 0, bytes = 0, stale = 1)
    }

    @Test
    fun `an edges path that is a file reads as empty, never throws`() {
        Files.createDirectories(cacheRoot.resolve("index"))
        Files.write(cacheRoot.resolve("index").resolve("edges"), ByteArray(5))
        EdgeCacheStats.under(cacheRoot) shouldBe EdgeCacheStats()
    }

    @Test
    fun `clear empties the stats`() {
        cached(jar("c.jar"))
        EdgeCacheStats.under(cacheRoot).entries shouldBe 1
        val service = CacheService(cacheRoot = cacheRoot, isDbPresent = { false })
        (service.clear() is CacheResult.Ok) shouldBe true
        EdgeCacheStats.under(cacheRoot) shouldBe EdgeCacheStats()
    }
}

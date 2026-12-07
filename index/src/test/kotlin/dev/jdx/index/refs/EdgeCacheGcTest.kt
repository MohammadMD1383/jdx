package dev.jdx.index.refs

import dev.jdx.index.artifact.ArtifactLoader
import dev.jdx.index.artifact.ArtifactTestJars
import dev.jdx.index.asm.buildClass
import dev.jdx.index.cache.CacheResult
import dev.jdx.index.cache.CacheService
import dev.jdx.index.cache.EdgeFileDeleted
import dev.jdx.index.cache.GcReport
import dev.jdx.index.workspace.InMemoryWorkspaceStore
import io.kotest.matchers.shouldBe
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.Opcodes

/**
 * `jdx cache gc` over the edge cache (issue #232, slice of #5): only files that can
 * never be hit again are swept, valid ones survive, `--dry-run` deletes nothing.
 */
@Tag("tier2")
class EdgeCacheGcTest {

    @TempDir
    private lateinit var tempDir: Path

    private val cacheRoot: Path get() = tempDir.resolve("cache")
    private val edgesDir: Path get() = EdgeCache.dirUnder(cacheRoot)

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
        val cache = EdgeCache(edgesDir)
        return ArtifactLoader.open(path).use { root ->
            val key = cache.keyFor(root, null)!!
            cache.scan(root, key) { _, _ -> }
            cache.fileFor(key).also { Files.isRegularFile(it) shouldBe true }
        }
    }

    private fun gc(dryRun: Boolean = false): GcReport {
        val result = CacheService(cacheRoot, InMemoryWorkspaceStore()).gc(dryRun)
        return (result as CacheResult.Ok).value
    }

    @Test
    fun `a valid edge file is kept and a deleted jar's file is swept`() {
        val keep = cached(jar("keep.jar"))
        val goneJar = jar("gone.jar")
        val gone = cached(goneJar)
        Files.delete(goneJar)
        val report = gc()
        report.edgeFiles.deleted shouldBe listOf(EdgeFileDeleted(gone.fileName.toString(), "source gone"))
        (report.edgeFiles.bytesFreed > 0) shouldBe true
        Files.exists(gone) shouldBe false
        Files.exists(keep) shouldBe true
        gc().edgeFiles.deleted shouldBe emptyList()
    }

    @Test
    fun `a changed jar's file is stale and dry-run deletes nothing`() {
        val path = jar("changed.jar")
        val file = cached(path)
        Files.setLastModifiedTime(path, FileTime.fromMillis(Files.getLastModifiedTime(path).toMillis() + 5_000))
        val size = Files.size(file)
        val dry = gc(dryRun = true)
        dry.edgeFiles.deleted shouldBe listOf(EdgeFileDeleted(file.fileName.toString(), "source changed"))
        dry.edgeFiles.bytesFreed shouldBe size
        Files.exists(file) shouldBe true
        gc().edgeFiles.deleted.size shouldBe 1
        Files.exists(file) shouldBe false
    }

    @Test
    fun `corrupt files and abandoned temp files go, fresh temps and foreign files stay`() {
        Files.createDirectories(edgesDir)
        val corrupt = edgesDir.resolve("deadbeef.edges").also { Files.write(it, ByteArray(40) { 7 }) }
        val oldTmp = edgesDir.resolve("abc.edges123.tmp").also { Files.write(it, ByteArray(5)) }
        Files.setLastModifiedTime(oldTmp, FileTime.fromMillis(System.currentTimeMillis() - 2 * EdgeCache.ABANDONED_TMP_MILLIS))
        val freshTmp = edgesDir.resolve("abc.edges456.tmp").also { Files.write(it, ByteArray(5)) }
        val other = edgesDir.resolve("README").also { Files.write(it, ByteArray(3)) }
        val report = gc()
        report.edgeFiles.deleted shouldBe listOf(
            EdgeFileDeleted("abc.edges123.tmp", "abandoned temp file"),
            EdgeFileDeleted("deadbeef.edges", "corrupt"),
        )
        report.edgeFiles.bytesFreed shouldBe 45
        Files.exists(corrupt) shouldBe false
        Files.exists(oldTmp) shouldBe false
        Files.exists(freshTmp) shouldBe true
        Files.exists(other) shouldBe true
    }

    @Test
    fun `no edges directory sweeps nothing`() {
        gc().edgeFiles.deleted shouldBe emptyList()
    }
}

package dev.jdx.index.refs

import dev.jdx.index.artifact.ArtifactLoader
import dev.jdx.index.artifact.ArtifactRoot
import dev.jdx.index.asm.buildClass
import dev.jdx.index.cache.CacheResult
import dev.jdx.index.cache.CacheService
import dev.jdx.index.cache.EdgeFileDeleted
import dev.jdx.index.workspace.InMemoryWorkspaceStore
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.Opcodes

/**
 * Class directories in the edge cache (issue #251, slice of #5): keyed by the real path
 * plus release, stamped by a listing hash over every class file's path, size and mtime —
 * so a hit equals the live scan, and any added, rewritten or deleted class is a miss.
 */
class ClassDirEdgeCacheTest {

    @TempDir
    private lateinit var tempDir: Path

    private fun caller(name: String, vararg targets: String): ByteArray = buildClass(name) {
        source("${name.substringAfterLast('/')}.java")
        method(Opcodes.ACC_PUBLIC, "run", "()V", null, null) {
            targets.forEachIndexed { index, target ->
                line(10 + index)
                invoke(Opcodes.INVOKESTATIC, target, "m$index", "()V")
            }
            code(Opcodes.RETURN to null)
        }
    }

    private fun writeClass(dir: Path, entry: String, bytes: ByteArray) {
        val file = dir.resolve(entry)
        Files.createDirectories(file.parent)
        Files.write(file, bytes)
    }

    private fun classDir(): Path = tempDir.resolve("classes").also { dir ->
        writeClass(dir, "app/A.class", caller("app/A", "lib/X", "lib/Y"))
        writeClass(dir, "app/B.class", caller("app/B", "lib/Z"))
        writeClass(dir, "app/sub/C.class", caller("app/sub/C"))
        writeClass(dir, "broken/Bad.class", ByteArray(12) { 3 })
        Files.write(dir.resolve("app/notes.txt"), "not a class".toByteArray())
    }

    private fun live(root: ArtifactRoot): List<Pair<String, ClassEdges>> =
        root.classEntryPaths().map { entry ->
            entry to try {
                ClassEdges.Read(ReferenceExtractor.extract(root.openClass(entry).use { it.readBytes() }))
            } catch (e: Exception) {
                ClassEdges.Unreadable(e.message ?: e.javaClass.simpleName)
            }
        }

    /** Scans [dir] through [cache]; returns what was seen, the key, and whether it was a hit. */
    private fun scan(cache: EdgeCache, dir: Path): Triple<List<Pair<String, ClassEdges>>, EdgeCache.Key, Boolean> =
        ArtifactLoader.open(dir).use { root ->
            val key = cache.keyFor(root, null) ?: error("class dir is not cacheable")
            val hit = cache.readValid(key) != null
            val seen = mutableListOf<Pair<String, ClassEdges>>()
            cache.scan(root, key) { entry, edges -> seen.add(entry to edges) }
            seen.toList() shouldBe live(root)
            Triple(seen, key, hit)
        }

    @Test
    fun `cold and warm scans of a class dir equal the live scan`() {
        val dir = classDir()
        val cache = EdgeCache(tempDir.resolve("edges"))
        val (cold, key, coldHit) = scan(cache, dir)
        coldHit shouldBe false
        Files.isRegularFile(cache.fileFor(key)) shouldBe true
        key.identity shouldBe "dir\n${dir.toRealPath()}\n${Runtime.version().feature()}"
        key.size shouldBe 4L
        val (warm, warmKey, warmHit) = scan(cache, dir)
        warmHit shouldBe true
        warmKey shouldBe key
        warm shouldBe cold
    }

    @Test
    fun `release is part of the identity and the stamp is deterministic`() {
        val dir = classDir()
        val cache = EdgeCache(tempDir.resolve("edges"))
        ArtifactLoader.open(dir).use { root ->
            val a = cache.keyFor(root, 17)!!
            val b = cache.keyFor(root, 21)!!
            (a.fileName == b.fileName) shouldBe false
            a.mtime shouldBe b.mtime
            cache.keyFor(root, 17) shouldBe a
        }
    }

    @Test
    fun `adding a class is a miss`() {
        val dir = classDir()
        val cache = EdgeCache(tempDir.resolve("edges"))
        val (_, before, _) = scan(cache, dir)
        writeClass(dir, "app/D.class", caller("app/D", "lib/W"))
        val (seen, after, hit) = scan(cache, dir)
        hit shouldBe false
        after.fileName shouldBe before.fileName
        after shouldNotBe before
        seen.map { it.first }.contains("app/D.class") shouldBe true
        scan(cache, dir).third shouldBe true
    }

    @Test
    fun `rewriting a class is a miss even with the same size`() {
        val dir = classDir()
        val cache = EdgeCache(tempDir.resolve("edges"))
        val (before, _, _) = scan(cache, dir)
        val file = dir.resolve("app/B.class")
        val oldTime = Files.getLastModifiedTime(file).toMillis()
        // Same size, different call target: only the mtime (and content) moves.
        Files.write(file, caller("app/B", "lib/Q"))
        Files.setLastModifiedTime(file, FileTime.fromMillis(oldTime + 5_000))
        val (seen, _, hit) = scan(cache, dir)
        hit shouldBe false
        // scan() already pinned the result to the live scan; the edges really moved.
        seen.first { it.first == "app/B.class" } shouldNotBe before.first { it.first == "app/B.class" }
    }

    @Test
    fun `deleting a class is a miss`() {
        val dir = classDir()
        val cache = EdgeCache(tempDir.resolve("edges"))
        scan(cache, dir)
        Files.delete(dir.resolve("app/sub/C.class"))
        val (seen, key, hit) = scan(cache, dir)
        hit shouldBe false
        key.size shouldBe 3L
        seen.map { it.first }.contains("app/sub/C.class") shouldBe false
    }

    @Test
    fun `a non-class file does not invalidate`() {
        val dir = classDir()
        val cache = EdgeCache(tempDir.resolve("edges"))
        scan(cache, dir)
        Files.write(dir.resolve("app/more.txt"), "resource".toByteArray())
        scan(cache, dir).third shouldBe true
    }

    @Test
    fun `gc keeps a live class dir's file and drops it once the dir is gone`() {
        val cacheRoot = tempDir.resolve("cache")
        val dir = classDir()
        val cache = EdgeCache(EdgeCache.dirUnder(cacheRoot))
        val (_, key, _) = scan(cache, dir)
        val file = cache.fileFor(key)
        fun gc() = (CacheService(cacheRoot, InMemoryWorkspaceStore()).gc(false) as CacheResult.Ok).value
        gc().edgeFiles.deleted shouldBe emptyList()
        Files.exists(file) shouldBe true
        dir.toFile().deleteRecursively() shouldBe true
        gc().edgeFiles.deleted shouldBe listOf(EdgeFileDeleted(file.fileName.toString(), "source gone"))
        Files.exists(file) shouldBe false
    }
}

package dev.jdx.index.refs

import dev.jdx.index.artifact.ArtifactLoader
import dev.jdx.index.artifact.ArtifactRoot
import dev.jdx.index.artifact.ArtifactTestJars
import dev.jdx.index.asm.buildClass
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.property.Arb
import io.kotest.property.arbitrary.enum
import io.kotest.property.arbitrary.list
import io.kotest.property.checkAll
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.Opcodes

/**
 * Invalidation property tests for the edge cache (issue #259, slice of #5): random
 * sequences of edits to a cached jar or class directory. After every step:
 *
 * - an edit (touch, resize, replace; add/remove/modify a class) is a miss: the file is
 *   rewritten, and the next scan with no edit is served from it;
 * - no edit is a hit: the file is neither rewritten nor re-read from the artifact;
 * - the scan always equals the live extractor, and there is one cache file per artifact.
 */
@Tag("tier2")
class EdgeCacheInvalidationPropertyTest {

    @TempDir
    private lateinit var tempDir: Path

    private enum class JarEdit { NONE, TOUCH, RESIZE, REPLACE }

    private enum class DirEdit { NONE, TOUCH, ADD, REMOVE, MODIFY }

    private fun caller(name: String, targets: Int): ByteArray = buildClass(name) {
        source("${name.substringAfterLast('/')}.java")
        method(Opcodes.ACC_PUBLIC, "run", "()V", null, null) {
            repeat(targets) { index ->
                line(10 + index)
                invoke(Opcodes.INVOKESTATIC, "lib/T$index", "m$index", "()V")
            }
            code(Opcodes.RETURN to null)
        }
    }

    private fun live(root: ArtifactRoot): List<Pair<String, ClassEdges>> =
        root.classEntryPaths().map { entry ->
            entry to try {
                ClassEdges.Read(ReferenceExtractor.extract(root.openClass(entry).use { it.readBytes() }))
            } catch (e: Exception) {
                ClassEdges.Unreadable(e.message ?: e.javaClass.simpleName)
            }
        }

    /** The cache file's identity on disk: a rewrite is a temp file moved into place. */
    private data class FileState(val fileKey: Any?, val bytes: List<Byte>)

    private fun state(file: Path): FileState =
        FileState(Files.readAttributes(file, BasicFileAttributes::class.java).fileKey(), Files.readAllBytes(file).toList())

    /**
     * Scans [artifact] through [cache], checks it against the live extractor, and returns
     * whether it was a hit (the file was valid before the scan and was not rewritten).
     */
    private fun scanIsHit(cache: EdgeCache, artifact: Path): Boolean = ArtifactLoader.open(artifact).use { root ->
        val key = cache.keyFor(root, null) ?: error("not cacheable: $artifact")
        val file = cache.fileFor(key)
        val validBefore = cache.readValid(key) != null
        val before = if (Files.isRegularFile(file)) state(file) else null
        val seen = mutableListOf<Pair<String, ClassEdges>>()
        cache.scan(root, key) { entry, edges -> seen.add(entry to edges) }
        seen.toList() shouldBe live(root)
        cache.readValid(key) shouldNotBe null
        val after = state(file)
        // A valid file is served as is; an invalid one is always rewritten.
        (before == after) shouldBe validBefore
        validBefore
    }

    private fun fileCount(dir: Path): Long = Files.list(dir).use { s -> s.filter { it.toString().endsWith(".edges") }.count() }

    @Test
    fun `jar edits are misses, no edit is a hit`(): Unit = runBlocking {
        var run = 0
        checkAll(8, Arb.list(Arb.enum<JarEdit>(), 1..8)) { edits ->
            run++
            val jar = tempDir.resolve("p$run.jar")
            val edgesDir = tempDir.resolve("edges-jar-$run")
            val cache = EdgeCache(edgesDir)
            var classes = 1
            var targets = 1
            var mtime = 1_700_000_000_000L
            fun write() {
                ArtifactTestJars.craftJar(jar, (0 until classes).associate { "app/C$it.class" to caller("app/C$it", targets) })
                Files.setLastModifiedTime(jar, FileTime.fromMillis(mtime))
            }
            write()
            scanIsHit(cache, jar) shouldBe false
            scanIsHit(cache, jar) shouldBe true
            for (edit in edits) {
                when (edit) {
                    JarEdit.NONE -> Unit
                    JarEdit.TOUCH -> {
                        mtime += 5_000
                        Files.setLastModifiedTime(jar, FileTime.fromMillis(mtime))
                    }
                    // Size changes, mtime restored: size alone must invalidate.
                    JarEdit.RESIZE -> {
                        classes++
                        write()
                    }
                    JarEdit.REPLACE -> {
                        targets++
                        mtime += 5_000
                        write()
                    }
                }
                scanIsHit(cache, jar) shouldBe (edit == JarEdit.NONE)
                scanIsHit(cache, jar) shouldBe true
                fileCount(edgesDir) shouldBe 1L
            }
        }
    }

    @Test
    fun `class dir edits are misses, no edit is a hit`(): Unit = runBlocking {
        var run = 0
        checkAll(20, Arb.list(Arb.enum<DirEdit>(), 1..8)) { edits ->
            run++
            val dir = Files.createDirectories(tempDir.resolve("classes-$run"))
            val edgesDir = tempDir.resolve("edges-dir-$run")
            val cache = EdgeCache(edgesDir)
            var next = 0
            var mtime = 1_700_000_000_000L
            val present = sortedSetOf<Int>()
            fun write(index: Int, targets: Int) {
                val file = dir.resolve("app/C$index.class")
                Files.createDirectories(file.parent)
                Files.write(file, caller("app/C$index", targets))
                mtime += 5_000
                Files.setLastModifiedTime(file, FileTime.fromMillis(mtime))
                present.add(index)
            }
            write(next++, 1)
            write(next++, 2)
            scanIsHit(cache, dir) shouldBe false
            scanIsHit(cache, dir) shouldBe true
            for (edit in edits) {
                val effective = if (edit == DirEdit.REMOVE && present.size < 2) DirEdit.ADD else edit
                when (effective) {
                    DirEdit.NONE -> Unit
                    DirEdit.TOUCH -> {
                        mtime += 5_000
                        Files.setLastModifiedTime(dir.resolve("app/C${present.first()}.class"), FileTime.fromMillis(mtime))
                    }
                    DirEdit.ADD -> write(next++, 1)
                    DirEdit.REMOVE -> {
                        val gone = present.last()
                        Files.delete(dir.resolve("app/C$gone.class"))
                        present.remove(gone)
                    }
                    DirEdit.MODIFY -> write(present.first(), 3 + next++)
                }
                scanIsHit(cache, dir) shouldBe (effective == DirEdit.NONE)
                scanIsHit(cache, dir) shouldBe true
                fileCount(edgesDir) shouldBe 1L
            }
        }
    }
}

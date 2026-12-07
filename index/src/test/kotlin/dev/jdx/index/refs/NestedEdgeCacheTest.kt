package dev.jdx.index.refs

import dev.jdx.index.artifact.ArtifactLoader
import dev.jdx.index.artifact.ArtifactRoot
import dev.jdx.index.artifact.ArtifactTestJars
import dev.jdx.index.artifact.NestedJarArtifact
import dev.jdx.index.artifact.NestedJars
import dev.jdx.index.asm.buildClass
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import org.junit.jupiter.api.Test
import org.objectweb.asm.Opcodes

/**
 * Edge cache for jar-in-jar libraries (issue #249, slice of #5): nested roots are keyed by
 * outer jar + nested path chain and stamped by their content, so a warm scan equals the live
 * extractor and any change to the nested library is a miss.
 */
class NestedEdgeCacheTest {

    private val tempDir: Path = Files.createTempDirectory("nested-edge-cache-test")

    private fun callerClass(name: String, vararg targets: String): ByteArray = buildClass(name) {
        source("${name.substringAfterLast('/')}.java")
        method(Opcodes.ACC_PUBLIC, "run", "()V", null, null) {
            targets.forEachIndexed { index, target ->
                line(10 + index)
                invoke(Opcodes.INVOKESTATIC, target, "m$index", "()V")
            }
            code(Opcodes.RETURN to null)
        }
    }

    private fun jarBytes(name: String, entries: Map<String, ByteArray>): ByteArray =
        Files.readAllBytes(ArtifactTestJars.craftJar(tempDir.resolve("parts/$name"), entries))

    private fun live(root: ArtifactRoot): List<Pair<String, ClassEdges>> =
        root.classEntryPaths().map { entry ->
            entry to try {
                ClassEdges.Read(ReferenceExtractor.extract(root.openClass(entry).use { it.readBytes() }))
            } catch (e: Exception) {
                ClassEdges.Unreadable(e.message ?: e.javaClass.simpleName)
            }
        }

    private fun scanned(cache: EdgeCache, root: ArtifactRoot): List<Pair<String, ClassEdges>> {
        val key = cache.keyFor(root, null) ?: error("root is not cacheable")
        val seen = mutableListOf<Pair<String, ClassEdges>>()
        cache.scan(root, key) { entry, edges -> seen.add(entry to edges) }
        return seen
    }

    private fun outer(name: String, libTargets: Array<String>, innerTargets: Array<String> = arrayOf("deep/Z")): Path {
        val inner = jarBytes("$name-inner.jar", mapOf("deep/D.class" to callerClass("deep/D", *innerTargets)))
        val lib = jarBytes(
            "$name-lib.jar",
            mapOf(
                "lib/L.class" to callerClass("lib/L", *libTargets),
                "lib/M.class" to callerClass("lib/M"),
                "META-INF/jars/inner.jar" to inner,
            ),
        )
        return ArtifactTestJars.craftJar(
            tempDir.resolve("$name.jar"),
            mapOf("app/A.class" to callerClass("app/A", "lib/L"), "META-INF/jars/lib.jar" to lib),
        )
    }

    @Test
    fun `nested and doubly nested jars are cached and equal the live scan`() {
        val path = outer("a", arrayOf("x/X", "x/Y"))
        val cache = EdgeCache(tempDir.resolve("edges-a"))
        ArtifactLoader.open(path).use { root ->
            val nested = NestedJars.openAll(root)
            nested.size shouldBe 2
            nested.forEach { n ->
                n as NestedJarArtifact
                val key = cache.keyFor(n, null)
                key shouldNotBe null
                key!!.identity.startsWith("nested\n${path.toRealPath()}\n") shouldBe true
                val expected = live(n)
                scanned(cache, n) shouldBe expected
                Files.isRegularFile(cache.fileFor(key)) shouldBe true
                cache.readValid(key) shouldNotBe null
                scanned(cache, n) shouldBe expected
            }
            (nested[1] as NestedJarArtifact).nestedChain shouldBe "META-INF/jars/lib.jar!META-INF/jars/inner.jar"
            // two nested roots plus nothing else: the outer jar was not scanned here
            Files.list(tempDir.resolve("edges-a")).use { it.count() } shouldBe 2L
        }
    }

    @Test
    fun `changing the nested library is a miss even when the outer jar keeps its mtime`() {
        val path = outer("b", arrayOf("x/X"))
        val cache = EdgeCache(tempDir.resolve("edges-b"))
        val mtime = FileTime.fromMillis(1_700_000_000_000)
        Files.setLastModifiedTime(path, mtime)
        val oldKey = ArtifactLoader.open(path).use { root ->
            val lib = NestedJars.openAll(root).first()
            scanned(cache, lib)
            cache.keyFor(lib, null)!!
        }
        // Same outer path and mtime; different nested content.
        outer("b", arrayOf("x/Changed", "x/More"))
        Files.setLastModifiedTime(path, mtime)
        ArtifactLoader.open(path).use { root ->
            val lib = NestedJars.openAll(root).first()
            val newKey = cache.keyFor(lib, null)!!
            newKey.fileName shouldBe oldKey.fileName
            newKey shouldNotBe oldKey
            cache.readValid(newKey) shouldBe null
            val expected = live(lib)
            expected.flatMap { (it.second as ClassEdges.Read).edges }.any { it.toOwner.endsWith("Changed") } shouldBe true
            scanned(cache, lib) shouldBe expected
            cache.readValid(newKey) shouldNotBe null
            cache.readValid(oldKey) shouldBe null
        }
    }

    @Test
    fun `gc keeps nested files while the outer jar exists and sweeps them once it is gone`() {
        val path = outer("c", arrayOf("x/X"))
        val cache = EdgeCache(tempDir.resolve("edges-c"))
        val file = ArtifactLoader.open(path).use { root ->
            val lib = NestedJars.openAll(root).first()
            scanned(cache, lib)
            cache.fileFor(cache.keyFor(lib, null)!!)
        }
        EdgeCache.staleReason(file) shouldBe null
        Files.delete(path)
        EdgeCache.staleReason(file) shouldBe "source gone"
    }

    @Test
    fun `nested jars opened without an outer file are not cacheable`() {
        val bytes = jarBytes("loose.jar", mapOf("lib/L.class" to callerClass("lib/L")))
        val root = NestedJarArtifact.open("mem!META-INF/jars/loose.jar", bytes, null)
        EdgeCache(tempDir.resolve("edges-d")).keyFor(root, null) shouldBe null
    }
}

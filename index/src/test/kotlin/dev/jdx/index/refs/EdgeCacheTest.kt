package dev.jdx.index.refs

import dev.jdx.core.model.Warning
import dev.jdx.index.artifact.ArtifactKind
import dev.jdx.index.artifact.ArtifactLoader
import dev.jdx.index.artifact.ArtifactRoot
import dev.jdx.index.artifact.ArtifactTestJars
import dev.jdx.index.asm.buildClass
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.property.Arb
import io.kotest.property.arbitrary.Codepoint
import io.kotest.property.arbitrary.az
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.objectweb.asm.Opcodes

/**
 * The opt-in edge cache (issue #225, slice 1 of #5): a hit returns exactly what the
 * live extractor returns, and every way the file can go wrong — stale jar, other
 * extractor, corrupt or truncated bytes, unwritable directory — is a miss that
 * rescans live, never an error or a wrong answer.
 */
class EdgeCacheTest {

    private val tempDir: Path = Files.createTempDirectory("edge-cache-test")

    private fun callerClass(name: String, vararg targets: String): ByteArray = buildClass(name) {
        source("${name.substringAfterLast('/')}.java")
        method(Opcodes.ACC_PUBLIC, "run", "()V", null, null) {
            targets.forEachIndexed { index, target ->
                line(10 + index)
                invoke(Opcodes.INVOKESTATIC, target, "m$index", "()V")
            }
            fieldInsn(Opcodes.GETSTATIC, "lib/Holder", "VALUE", "I")
            typeInsn(Opcodes.NEW, "lib/Thing")
            code(Opcodes.RETURN to null)
        }
    }

    private fun jar(name: String, vararg classes: Pair<String, ByteArray>): Path =
        ArtifactTestJars.craftJar(tempDir.resolve(name), classes.toMap())

    /** Live reference: what every graph query saw before the cache existed. */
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

    @Test
    fun `cold and warm scans equal the live extractor and write one file`() {
        val path = jar("a.jar", "app/A.class" to callerClass("app/A", "lib/X", "lib/Y"), "app/B.class" to callerClass("app/B"))
        val cache = EdgeCache(tempDir.resolve("edges"))
        ArtifactLoader.open(path).use { root ->
            val expected = live(root)
            scanned(cache, root) shouldBe expected
            val file = cache.fileFor(cache.keyFor(root, null)!!)
            Files.isRegularFile(file) shouldBe true
            cache.readValid(cache.keyFor(root, null)!!) shouldNotBe null
            scanned(cache, root) shouldBe expected
            Files.list(tempDir.resolve("edges")).use { it.count() } shouldBe 1L
        }
    }

    @Test
    fun `a changed jar is a miss and its file is overwritten in place`() {
        val path = jar("b.jar", "app/A.class" to callerClass("app/A", "lib/X"))
        val cache = EdgeCache(tempDir.resolve("edges-b"))
        val firstFile = ArtifactLoader.open(path).use { root ->
            scanned(cache, root)
            cache.fileFor(cache.keyFor(root, null)!!)
        }
        jar("b.jar", "app/A.class" to callerClass("app/A", "lib/X", "lib/Z"))
        Files.setLastModifiedTime(path, FileTime.fromMillis(Files.getLastModifiedTime(path).toMillis() + 5_000))
        ArtifactLoader.open(path).use { root ->
            val key = cache.keyFor(root, null)!!
            cache.fileFor(key) shouldBe firstFile
            cache.readValid(key) shouldBe null
            val after = scanned(cache, root)
            after shouldBe live(root)
            (after.single().second as ClassEdges.Read).edges.map { it.toOwner }.toSet() shouldBe
                setOf("lib.X", "lib.Z", "lib.Holder", "lib.Thing")
            cache.readValid(key) shouldNotBe null
        }
        Files.list(tempDir.resolve("edges-b")).use { it.count() } shouldBe 1L
    }

    @Test
    fun `a stale size or mtime in the key is a miss`() {
        val path = jar("c.jar", "app/A.class" to callerClass("app/A", "lib/X"))
        val cache = EdgeCache(tempDir.resolve("edges-c"))
        ArtifactLoader.open(path).use { root ->
            scanned(cache, root)
            val key = cache.keyFor(root, null)!!
            cache.readValid(key.copy(mtime = key.mtime + 1)) shouldBe null
            cache.readValid(key.copy(size = key.size + 1)) shouldBe null
            cache.readValid(key) shouldNotBe null
        }
    }

    @Test
    fun `release is part of the identity`() {
        val path = jar("d.jar", "app/A.class" to callerClass("app/A"))
        val cache = EdgeCache(tempDir.resolve("edges-d"))
        ArtifactLoader.open(path).use { root ->
            cache.keyFor(root, 11)!!.fileName shouldNotBe cache.keyFor(root, 17)!!.fileName
            cache.keyFor(root, null)!!.fileName shouldBe cache.keyFor(root, Runtime.version().feature())!!.fileName
        }
    }

    @Test
    fun `every single-byte corruption or truncation is a miss, then a correct rescan`() {
        val path = jar("e.jar", "app/A.class" to callerClass("app/A", "lib/X", "lib/Y"))
        val cache = EdgeCache(tempDir.resolve("edges-e"))
        ArtifactLoader.open(path).use { root ->
            val expected = live(root)
            scanned(cache, root)
            val key = cache.keyFor(root, null)!!
            val file = cache.fileFor(key)
            val good = Files.readAllBytes(file)
            for (index in good.indices step maxOf(1, good.size / 64)) {
                val bad = good.copyOf()
                bad[index] = (bad[index].toInt() xor 0x5a).toByte()
                Files.write(file, bad)
                cache.readValid(key) shouldBe null
                scanned(cache, root) shouldBe expected
                Files.readAllBytes(file).contentEquals(good) shouldBe true
            }
            for (length in listOf(0, 3, good.size / 2, good.size - 1)) {
                Files.write(file, good.copyOf(length))
                cache.readValid(key) shouldBe null
                scanned(cache, root) shouldBe expected
            }
        }
    }

    @Test
    fun `an unwritable cache dir still answers live`() {
        val path = jar("f.jar", "app/A.class" to callerClass("app/A", "lib/X"))
        val blocker = Files.writeString(tempDir.resolve("not-a-dir"), "x")
        val cache = EdgeCache(blocker.resolve("edges"))
        ArtifactLoader.open(path).use { root ->
            scanned(cache, root) shouldBe live(root)
            scanned(cache, root) shouldBe live(root)
        }
    }

    @Test
    fun `class directories are cacheable and rootless artifacts are not`() {
        val dir = Files.createDirectories(tempDir.resolve("classes/app"))
        Files.write(dir.resolve("A.class"), callerClass("app/A"))
        val cache = EdgeCache(tempDir.resolve("edges-g"))
        ArtifactLoader.open(tempDir.resolve("classes")).use { root ->
            root.kind shouldBe ArtifactKind.CLASS_DIR
            cache.keyFor(root, null) shouldNotBe null // issue #251
        }
        cache.keyFor(FakeRoot(emptyMap()), null) shouldBe null
    }

    @Test
    fun `unreadable entries round-trip with their detail`() {
        val path = jar("h.jar", "app/A.class" to callerClass("app/A", "lib/X"))
        val cache = EdgeCache(tempDir.resolve("edges-h"))
        val entries = mapOf<String, ByteArray?>("app/A.class" to callerClass("app/A", "lib/X"), "app/Bad.class" to null)
        val root = FakeRoot(entries, libraryPath = path)
        val key = cache.keyFor(root, null)!!
        val cold = mutableListOf<Pair<String, ClassEdges>>()
        cache.scan(root, key) { entry, edges -> cold.add(entry to edges) }
        val warm = mutableListOf<Pair<String, ClassEdges>>()
        cache.scan(root, key) { entry, edges -> warm.add(entry to edges) }
        // The warm pass never listed (or opened) the root: it read the file.
        root.listings shouldBe 1
        warm shouldBe cold
        warm[1] shouldBe ("app/Bad.class" to ClassEdges.Unreadable("boom app/Bad.class"))
    }

    @Test
    fun `a visitor failure discards the half-written file`() {
        val path = jar("i.jar", "app/A.class" to callerClass("app/A"), "app/B.class" to callerClass("app/B"))
        val cache = EdgeCache(tempDir.resolve("edges-i"))
        ArtifactLoader.open(path).use { root ->
            val key = cache.keyFor(root, null)!!
            runCatching { cache.scan(root, key) { _, _ -> throw IllegalStateException("stop") } }
                .exceptionOrNull()?.message shouldBe "stop"
            Files.exists(cache.fileFor(key)) shouldBe false
            Files.list(tempDir.resolve("edges-i")).use { it.count() } shouldBe 0L
        }
    }

    @Test
    fun `generated call sets round-trip exactly through the file`(): Unit = runBlocking {
        val owner = Arb.string(1..8, Codepoint.az())
        checkAll(12, Arb.list(Arb.list(owner, 0..6), 1..5), Arb.int(0..1000)) { classes, seed ->
            val entries = classes.mapIndexed { index, targets ->
                "gen/C$index.class" to callerClass("gen/C$index", *targets.map { "t/$it" }.toTypedArray())
            }.toTypedArray()
            val path = jar("gen-$seed-${classes.size}.jar", *entries)
            val cache = EdgeCache(tempDir.resolve("edges-gen"))
            ArtifactLoader.open(path).use { root ->
                val expected = live(root)
                scanned(cache, root) shouldBe expected
                scanned(cache, root) shouldBe expected
            }
            Files.deleteIfExists(path)
        }
    }

    @Test
    fun `enable switch accepts the usual truthy spellings only`() {
        listOf("1", "true", "TRUE", " yes ", "on").forEach { EdgeCache.isEnabled(it) shouldBe true }
        listOf(null, "", "0", "false", "off", "no", "2").forEach { EdgeCache.isEnabled(it) shouldBe false }
        EdgeCache.extractorStamp.length shouldBe 32
    }

    /** A jar-kind root whose entries are in memory; a `null` entry fails to open. */
    private class FakeRoot(
        private val entries: Map<String, ByteArray?>,
        override val libraryPath: Path? = null,
    ) : ArtifactRoot {
        var listings = 0
        override val displayName: String = "fake.jar"
        override val kind: ArtifactKind = ArtifactKind.BINARY_JAR
        override val warnings: List<Warning> = emptyList()
        override fun classEntryPaths(): List<String> {
            listings++
            return entries.keys.toList()
        }
        override fun openClass(path: String): InputStream =
            ByteArrayInputStream(entries[path] ?: throw IOException("boom $path"))
        override fun stableId(): String = "fake"
        override fun close() {}
    }
}

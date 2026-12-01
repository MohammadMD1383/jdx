package dev.jdx.index.service

import dev.jdx.index.artifact.ArtifactReadException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.property.Arb
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/**
 * `--jars` root expansion on every filesystem (phase 5): `~`/`~\` home
 * spelling, drive/UNC-safe glob roots, case-insensitive `.jar`/`.zip`, and a
 * symlink-loop guard — all over `@TempDir`, never the real home.
 */
class ExpandJarSpecTest {

    @TempDir
    lateinit var tempDir: Path

    private fun jar(dir: Path, name: String): Path {
        Files.createDirectories(dir)
        return Files.write(dir.resolve(name), byteArrayOf(0x50, 0x4b))
    }

    /**
     * A glob spec under [dir] built by string concat, never `resolve`:
     * `resolve` parses the string into a `Path`, and `*?[{` are illegal path
     * characters on Windows (`InvalidPathException`) while legal on POSIX —
     * the spec under test is a string, not a path, until expansion splits it.
     */
    private fun globSpec(dir: Path, pattern: String): String =
        dir.toString() + java.io.File.separator + pattern

    @Test
    fun `tilde slash expands to the injected home`() {
        JdxService.expandUser("~/lib/a.jar", "/fake/home") shouldBe "/fake/home/lib/a.jar"
        JdxService.expandUser("~", "/fake/home") shouldBe "/fake/home"
    }

    @Test
    fun `tilde backslash expands like tilde slash`() {
        JdxService.expandUser("~\\lib\\a.jar", "C:\\Users\\ada") shouldBe "C:\\Users\\ada\\lib\\a.jar"
    }

    @Test
    fun `non-tilde specs pass through untouched`() {
        JdxService.expandUser("C:\\libs\\a.jar", "/fake/home") shouldBe "C:\\libs\\a.jar"
        JdxService.expandUser("/opt/libs/a.jar", "/fake/home") shouldBe "/opt/libs/a.jar"
        JdxService.expandUser("~other/a.jar", "/fake/home") shouldBe "~other/a.jar"
    }

    @Test
    fun `a tilde glob resolves under the injected home`() {
        val home = tempDir.resolve("home")
        jar(home.resolve("lib"), "a.jar")
        val hits = JdxService.expandJarSpec("~/lib/*.jar", home.toString())
        hits shouldBe listOf(home.resolve("lib/a.jar"))
    }

    @Test
    fun `a plain dir and a plain jar resolve without globbing`() {
        val dir = tempDir.resolve("classes").also { Files.createDirectories(it) }
        val file = jar(tempDir.resolve("libs"), "a.jar")
        JdxService.expandJarSpec(dir.toString(), tempDir.toString()) shouldBe listOf(dir)
        JdxService.expandJarSpec(file.toString(), tempDir.toString()) shouldBe listOf(file)
    }

    @Test
    fun `a missing root is an artifact error`() {
        shouldThrow<ArtifactReadException> {
            JdxService.expandJarSpec(tempDir.resolve("nope.jar").toString(), tempDir.toString())
        }
        shouldThrow<ArtifactReadException> {
            JdxService.expandJarSpec(globSpec(tempDir.resolve("nothing"), "*.jar"), tempDir.toString())
        }
    }

    @Test
    fun `an upper-case JAR matches a star glob`() {
        val dir = tempDir.resolve("mixed")
        jar(dir, "FOO.JAR")
        jar(dir, "bar.ZIP")
        jar(dir, "notes.txt")
        val hits = JdxService.expandJarSpec(globSpec(dir, "*"), tempDir.toString())
        hits.map { it.fileName.toString() }.sorted() shouldBe listOf("FOO.JAR", "bar.ZIP")
    }

    @Test
    fun `a symlink loop degrades to an error, never a hang`() {
        val dir = tempDir.resolve("loop")
        Files.createDirectories(dir.resolve("sub"))
        try {
            Files.createSymbolicLink(dir.resolve("sub/back"), dir)
        } catch (e: UnsupportedOperationException) {
            assumeTrue(false, "symlinks unsupported on this host/filesystem: ${e.message}")
        } catch (e: java.io.IOException) {
            assumeTrue(false, "symlinks need privilege on this host (Windows Developer Mode): ${e.message}")
        } catch (e: SecurityException) {
            assumeTrue(false, "symlinks blocked by security manager: ${e.message}")
        }
        jar(dir, "a.jar")
        // `*` matches the loop link itself; the walk must terminate.
        val hits = JdxService.expandJarSpec(globSpec(dir, "*"), tempDir.toString())
        (hits.map { it.fileName.toString() }.contains("a.jar")) shouldBe true
    }

    @Test
    fun `glob hits sort deterministically`() {
        val dir = tempDir.resolve("sorted")
        jar(dir, "c.jar")
        jar(dir, "a.jar")
        jar(dir, "b.jar")
        val hits = JdxService.expandJarSpec(globSpec(dir, "*.jar"), tempDir.toString())
        hits.map { it.fileName.toString() } shouldBe listOf("a.jar", "b.jar", "c.jar")
    }

    @Test
    fun `tilde expansion never leaves a leading tilde`() = runBlocking {
        checkAll(Arb.string(0..24)) { suffix ->
            val expanded = JdxService.expandUser("~/$suffix", "/fake/home")
            (expanded.startsWith("/fake/home/")) shouldBe true
        }
    }

    @Test
    fun `a folder of jars reads as the jars directly inside it`() {
        val mods = tempDir.resolve("mods")
        val b = jar(mods, "b-mod.jar")
        val a = jar(mods, "a-mod.JAR")
        Files.writeString(mods.resolve("readme.txt"), "not a jar")
        JdxService.expandJarSpec(mods.toString(), tempDir.toString()) shouldBe listOf(a, b)
    }

    @Test
    fun `a folder of jars also reads the jars in its subfolders`() {
        val mods = tempDir.resolve("mods")
        val top = jar(mods, "top-mod.jar")
        val client = jar(mods.resolve("client"), "client-mod.jar")
        val deep = jar(mods.resolve("1.21/extra"), "deep-mod.zip")
        Files.writeString(mods.resolve("client/notes.txt"), "not a jar")
        JdxService.expandJarSpec(mods.toString(), tempDir.toString()) shouldBe
            listOf(deep, client, top)
    }

    @Test
    fun `a folder whose jars are only in subfolders reads those jars`() {
        val instance = tempDir.resolve("instance")
        val nested = jar(instance.resolve("mods"), "only-mod.jar")
        JdxService.expandJarSpec(instance.toString(), tempDir.toString()) shouldBe listOf(nested)
    }

    @Test
    fun `a class file in any subfolder keeps the folder one class directory`() {
        val dir = tempDir.resolve("mixed")
        jar(dir.resolve("libs"), "lib.jar")
        Files.createDirectories(dir.resolve("classes/com/example"))
        Files.write(
            dir.resolve("classes/com/example/A.class"),
            byteArrayOf(0xCA.toByte(), 0xFE.toByte()),
        )
        JdxService.expandJarSpec(dir.toString(), tempDir.toString()) shouldBe listOf(dir)
    }

    @Test
    fun `a class directory that also holds a jar stays one class directory`() {
        val dir = tempDir.resolve("out")
        jar(dir, "extra.jar")
        Files.createDirectories(dir.resolve("com/example"))
        Files.write(dir.resolve("com/example/A.class"), byteArrayOf(0xCA.toByte(), 0xFE.toByte()))
        JdxService.expandJarSpec(dir.toString(), tempDir.toString()) shouldBe listOf(dir)
    }

    @Test
    fun `an empty folder stays a class directory`() {
        val dir = tempDir.resolve("empty").also { Files.createDirectories(it) }
        JdxService.expandJarSpec(dir.toString(), tempDir.toString()) shouldBe listOf(dir)
    }

    @Test
    fun `a pasted classpath string reads as its parts in order`() {
        val b = jar(tempDir.resolve("libs"), "b.jar")
        val a = jar(tempDir.resolve("libs"), "a.jar")
        val classes = tempDir.resolve("classes").also { Files.createDirectories(it) }
        val sep = java.io.File.pathSeparator
        val spec = "$b$sep$classes$sep$sep$a"
        JdxService.expandJarSpec(spec, tempDir.toString()) shouldBe listOf(b, classes, a)
    }

    @Test
    fun `a classpath string with a missing part is still no such artifact`() {
        val a = jar(tempDir.resolve("libs"), "a.jar")
        val sep = java.io.File.pathSeparator
        shouldThrow<ArtifactReadException> {
            JdxService.expandJarSpec("$a${sep}${tempDir.resolve("missing.jar")}", tempDir.toString())
        }
    }

    @Test
    fun `classpath parts honour an injected separator and tilde`() {
        val home = tempDir.resolve("home")
        val a = jar(home.resolve("lib"), "a.jar")
        val b = jar(home.resolve("lib"), "b.jar")
        JdxService.classpathParts("~/lib/a.jar;~/lib/b.jar", home.toString(), ';') shouldBe listOf(a, b)
        JdxService.classpathParts("~/lib/a.jar", home.toString(), ';') shouldBe null
    }
}

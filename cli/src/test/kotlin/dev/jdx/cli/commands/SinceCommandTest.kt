package dev.jdx.cli.commands

import com.github.ajalt.clikt.core.parse
import dev.jdx.index.since.JdkSince
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** In-process tests for `jdx since` (issue #266): output and exit codes, on the test JVM's own ct.sym. */
class SinceCommandTest {

    private data class Run(val output: String, val exit: Int)

    private class Terminate(val code: Int) : RuntimeException()

    private fun run(vararg args: String, since: JdkSince = JdkSince()): Run {
        var exit = 0
        val buf = ByteArrayOutputStream()
        val previous = System.out
        System.setOut(PrintStream(buf))
        try {
            SinceCommand(since = since, terminate = { code ->
                exit = code
                throw Terminate(code)
            }).parse(args.toList())
        } catch (_: Terminate) {
            // expected
        } finally {
            System.setOut(previous)
        }
        return Run(buf.toString().trimEnd(), exit)
    }

    @Test
    fun `text answer names the release and the source`() {
        val r = run("java.lang.String#isBlank")
        r.exit shouldBe 0
        r.output shouldStartWith "java.lang.String#isBlank()  since 11\nsource: ct.sym of JDK "
    }

    @Test
    fun `json answer is an envelope`() {
        val r = run("java.lang.String", "--json")
        r.exit shouldBe 0
        r.output shouldContain "\"command\":\"since\""
        r.output shouldContain "{\"ref\":\"java.lang.String\",\"kind\":\"class\",\"since\":8,\"orEarlier\":true}"
    }

    @Test
    fun `inherited member and preview release`() {
        val r = run("java.util.ArrayList#stream")
        r.exit shouldBe 0
        r.output shouldStartWith "inherited: java.util.ArrayList (since 8 (or earlier)) does not declare stream; found on java.util.Collection\n" +
            "java.util.Collection#stream()  since 8 (or earlier)"
        run("java.lang.Record").output shouldStartWith "java.lang.Record  since 14 (preview; final in 16)"
        run("java.lang.Record", "--json").output shouldContain "\"since\":14,\"orEarlier\":false,\"preview\":true,\"finalSince\":16}"
    }

    @Test
    fun `override added later answers the inherited release`() {
        val r = run("java.util.ArrayList#hashCode")
        r.exit shouldBe 0
        r.output shouldStartWith "java.util.ArrayList#hashCode()  since 8 (or earlier) (inherited from java.util.AbstractList before 11)\n"
        run("java.util.ArrayList#hashCode", "--json").output shouldContain
            "\"since\":8,\"orEarlier\":true,\"declaredSince\":11,\"inheritedFrom\":\"java.util.AbstractList\"}"
    }

    @Test
    fun `exit codes`() {
        run("java.lang.String#nope").exit shouldBe 1
        run("String").exit shouldBe 3
        run("java.lang.String", since = JdkSince(ctSym = Path.of("/nonexistent/ct.sym"))).exit shouldBe 5
    }

    /** Two versions of a tiny library: 1.0 is empty, 2.0 holds this test class (issue #27). */
    private fun libraryVersions(dir: Path): List<Path> {
        val self = this::class.java
        val entry = self.name.replace('.', '/') + ".class"
        val bytes = self.classLoader.getResourceAsStream(entry)!!.use { it.readBytes() }
        fun jar(name: String, withClass: Boolean): Path = dir.resolve(name).also { p ->
            java.util.zip.ZipOutputStream(java.nio.file.Files.newOutputStream(p)).use { z ->
                z.putNextEntry(java.util.zip.ZipEntry(if (withClass) entry else "META-INF/MANIFEST.MF"))
                z.write(if (withClass) bytes else "Manifest-Version: 1.0\n".toByteArray())
                z.closeEntry()
            }
        }
        return listOf(jar("tiny-1.0.jar", false), jar("tiny-2.0.jar", true))
    }

    @Test
    fun `history answers for a library from the listed jars`(@TempDir dir: Path) {
        val (v1, v2) = libraryVersions(dir)
        val r = run("dev.jdx.cli.commands.SinceCommandTest", "--history", v1.toString(), "--history", v2.toString())
        r.exit shouldBe 0
        r.output shouldBe "dev.jdx.cli.commands.SinceCommandTest  since 2.0\nsource: 2 versions (1.0 .. 2.0) from tiny-1.0.jar .. tiny-2.0.jar"
        val dirRun = run("dev.jdx.cli.commands.SinceCommandTest", "--history", dir.toString(), "--json")
        dirRun.output shouldContain "\"since\":\"2.0\",\"orEarlier\":false"
        run("com.example.Nope", "--history", v2.toString()).exit shouldBe 1
        run("com.example.Nope", "--history", dir.resolve("gone-1.0.jar").toString()).exit shouldBe 5
    }
}

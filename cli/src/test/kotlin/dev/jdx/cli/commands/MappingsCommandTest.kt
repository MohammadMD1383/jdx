package dev.jdx.cli.commands

import com.github.ajalt.clikt.core.parse
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** In-process tests for `jdx mappings` (issue #230): flag plumbing, output and exit codes. */
class MappingsCommandTest {

    @TempDir
    lateinit var dir: Path

    private data class Run(val output: String, val exit: Int)

    private class Terminate(val code: Int) : RuntimeException()

    private fun run(vararg args: String): Run {
        var exit = 0
        val buf = ByteArrayOutputStream()
        val previous = System.out
        System.setOut(PrintStream(buf))
        try {
            MappingsCommand(terminate = { code ->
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

    private fun tiny(): String {
        val file = dir.resolve("m.tiny")
        Files.writeString(
            file,
            "tiny\t2\t0\tofficial\tintermediary\tnamed\n" +
                "c\ta\tnet/minecraft/class_1297\tnet/minecraft/entity/Entity\n" +
                "\tm\t()V\ta\tmethod_5773\ttick\n",
        )
        return file.toString()
    }

    @Test
    fun `text answer prints every namespace and exits 0`() {
        val r = run("method_5773", "--mappings", tiny())
        r.exit shouldBe 0
        r.output shouldBe "mappings matching 'method_5773'\n" +
            "method net.minecraft.entity.Entity#tick()\n" +
            "  official      a#a()\n" +
            "  intermediary  net.minecraft.class_1297#method_5773()\n" +
            "  named         net.minecraft.entity.Entity#tick()\n" +
            "source: m.tiny (tiny v2: official, intermediary, named)"
    }

    @Test
    fun `from, to and json are passed through`() {
        val r = run("a", "--mappings", tiny(), "--from", "official", "--to", "named", "--json")
        r.exit shouldBe 0
        r.output shouldStartWith "{\"jdx\":1,\"ok\":true,\"command\":\"mappings\",\"query\":\"a\""
        r.output shouldContain "{\"namespace\":\"named\",\"name\":\"net.minecraft.entity.Entity#tick()\",\"descriptor\":\"()V\"}"
        r.output.contains("\"namespace\":\"official\"") shouldBe false
    }

    @Test
    fun `limit truncates`() {
        val r = run("a", "--mappings", tiny(), "--limit", "1")
        r.output shouldContain "1 of 2 matches shown (--limit 2 to see more)"
    }

    @Test
    fun `miss exits 1, bad namespace exits 3, missing file exits 3, bad file exits 5`() {
        run("nope", "--mappings", tiny()).exit shouldBe 1
        run("a", "--mappings", tiny(), "--to", "yarn").let {
            it.exit shouldBe 3
            it.output shouldContain "unknown --to namespace 'yarn'"
        }
        run("a", "--mappings", dir.resolve("none.tiny").toString()).exit shouldBe 3
        val bad = dir.resolve("bad.txt").also { Files.writeString(it, "hello\n") }
        run("a", "--mappings", bad.toString()).exit shouldBe 5
    }
}

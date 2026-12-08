package dev.jdx.cli.commands

import com.github.ajalt.clikt.core.parse
import dev.jdx.core.model.Origin
import dev.jdx.core.model.Provenance
import dev.jdx.core.render.buildBodyBlock
import dev.jdx.decompile.DecompilerId
import dev.jdx.sources.KotlinMode
import dev.jdx.index.service.JdxService
import dev.jdx.index.workspace.InMemoryWorkspaceStore
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import org.junit.jupiter.api.Test

/**
 * In-process tests for `jdx body` (T-022).
 *
 * No disk, no jars: the service query and the process exit are both injected, so every
 * path — including the non-zero exits — runs in tier 1. Real-artifact behaviour (the
 * fixture jar, goldens) is tier 2 in `BodyCommandsServiceTest` and `BodyGoldenTest`.
 */
class BodyCommandTest {

    private class TestExit(val code: Int) : RuntimeException()

    private val noExit: (Int) -> Nothing = { throw TestExit(it) }

    private val noDiscovery: ProjectDiscoveryFn = { _, _, _, _ -> null }

    // Hermetic roots (T-066/T-070): an empty in-memory store and an empty environment,
    // so the contributor's ambient `~/.config/jdx/active-workspace` (e.g. `fx`) and
    // `JDX_WORKSPACE` can never re-root these assertions.
    private val noEnv: (String) -> String? = { null }

    private fun bodyBlock() = JdxService.ServiceOutcome.Body(
        buildBodyBlock(
            canonicalRef = "com.example.Point#getX()",
            declaringType = "com.example.Point",
            file = "com/example/Point.java",
            fileLines = listOf("public int getX() {", "return x;", "}"),
            startLine = 1,
            endLine = 3,
            provenance = listOf(Provenance(artifact = "app-sources.jar", origin = Origin.SOURCES)),
        ),
    )

    private data class Run(val output: String, val exit: Int, val options: JdxService.BodyOptions?)

    private fun run(args: List<String>): Run {
        var seen: JdxService.BodyOptions? = null
        val query: BodyQuery = { _, _, options ->
            seen = options
            bodyBlock()
        }
        val original = System.out
        val buffer = ByteArrayOutputStream()
        System.setOut(PrintStream(buffer))
        val exit = try {
            BodyCommand(
                query = query,
                terminate = noExit,
                store = InMemoryWorkspaceStore(),
                getenv = noEnv,
                discover = noDiscovery,
            ).parse(listOf("--jars", "app.jar") + args)
            0
        } catch (e: TestExit) {
            e.code
        } finally {
            System.setOut(original)
        }
        return Run(buffer.toString(Charsets.UTF_8), exit, seen)
    }

    @Test
    fun `body prints the block text and exits 0`() {
        val run = run(listOf("com.example.Point#getX()"))
        run.exit shouldBe 0
        run.output shouldContain "com.example.Point#getX()"
        run.output shouldContain "return x;"
    }

    @Test
    fun `mappings translates a named member ref and prints provenance`() {
        val file = java.nio.file.Files.createTempFile("jdx-map", ".tiny")
        java.nio.file.Files.writeString(
            file,
            "tiny\t2\t0\tintermediary\tnamed\nc\tcom/example/Point\tcom/named/Location\n" +
                "\tm\t()I\tgetX\tlongitude\n",
        )
        val seen = mutableListOf<String>()
        val original = System.out
        val buffer = ByteArrayOutputStream()
        System.setOut(PrintStream(buffer))
        try {
            BodyCommand(
                query = { ref, _, _ ->
                    seen += ref
                    if (ref == "com.example.Point#getX") bodyBlock()
                    else JdxService.ServiceOutcome.Failure(dev.jdx.core.render.ErrorResult.notFound(ref))
                },
                terminate = noExit,
                store = InMemoryWorkspaceStore(),
                getenv = noEnv,
                discover = noDiscovery,
            ).parse(listOf("--jars", "app.jar", "com.named.Location#longitude", "--mappings", file.toString()))
        } finally {
            System.setOut(original)
            java.nio.file.Files.delete(file)
        }
        seen shouldBe listOf("com.named.Location#longitude", "com.example.Point#getX")
        val output = buffer.toString(Charsets.UTF_8)
        output shouldContain "mapped: com.named.Location#longitude (named) -> com.example.Point#getX (intermediary)"
        output shouldContain "return x;"
    }

    @Test
    fun `context line-numbers and max-lines reach the service`() {
        val run = run(listOf("com.example.Point#getX()", "--context", "3", "--line-numbers", "--max-lines", "10"))
        run.exit shouldBe 0
        run.options shouldBe JdxService.BodyOptions(contextLines = 3, lineNumbers = true, maxLines = 10)
    }

    @Test
    fun `both engines reach the service`() {
        val forced = run(listOf("com.example.Point#getX()", "--engine", "vineflower"))
        forced.exit shouldBe 0
        forced.options?.engine shouldBe DecompilerId.VINEFLOWER
        val raw = run(listOf("com.example.Point#getX()", "--engine", "javap"))
        raw.exit shouldBe 0
        raw.options?.engine shouldBe DecompilerId.JAVAP
    }

    @Test
    fun `kotlin-mode reaches the service`() {
        val lexer = run(listOf("com.example.Point#getX()", "--kotlin-mode", "lexer"))
        lexer.exit shouldBe 0
        lexer.options shouldBe JdxService.BodyOptions(kotlinMode = KotlinMode.LEXER)
        val auto = run(listOf("com.example.Point#getX()", "--kotlin-mode", "AUTO"))
        auto.exit shouldBe 0
        auto.options shouldBe JdxService.BodyOptions(kotlinMode = KotlinMode.AUTO)
        val psi = run(listOf("com.example.Point#getX()", "--kotlin-mode", "psi"))
        psi.exit shouldBe 0
        psi.options shouldBe JdxService.BodyOptions()
    }

    @Test
    fun `with-doc reaches the service`() {
        val run = run(listOf("com.example.Point#getX()", "--with-doc"))
        run.exit shouldBe 0
        run.options shouldBe JdxService.BodyOptions(withDoc = true)
    }

    @Test
    fun `with-signature reaches the service`() {
        val run = run(listOf("com.example.Point#getX()", "--with-signature"))
        run.exit shouldBe 0
        run.options shouldBe JdxService.BodyOptions(withSignature = true)
    }

    @Test
    fun `negative context and max-lines are usage errors`() {
        run(listOf("com.example.Point#getX()", "--context", "-1")).exit shouldBe 3
        run(listOf("com.example.Point#getX()", "--max-lines", "-1")).exit shouldBe 3
    }

    @Test
    fun `json flag renders the envelope`() {
        val run = run(listOf("com.example.Point#getX()", "--json"))
        run.exit shouldBe 0
        run.output shouldContain "\"command\":\"body\""
        run.output shouldContain "\"ok\":true"
    }

    @Test
    fun `validateBodyFlags accepts the defaults`() {
        validateBodyFlags(context = 0, maxLines = 200, engine = null, withDoc = false) shouldBe null
        validateBodyFlags(context = 0, maxLines = 200, engine = null, withDoc = false, kotlinMode = "lexer") shouldBe null
        validateBodyFlags(context = 0, maxLines = 200, engine = null, withDoc = false, kotlinMode = "nope") shouldBe
            "usage error: --kotlin-mode 'nope' is not valid (psi|lexer|auto)"
    }
}

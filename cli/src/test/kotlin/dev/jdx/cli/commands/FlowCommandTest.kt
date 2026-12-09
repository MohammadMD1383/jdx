package dev.jdx.cli.commands

import com.github.ajalt.clikt.core.parse
import dev.jdx.core.model.Origin
import dev.jdx.core.model.Provenance
import dev.jdx.core.render.ErrorResult
import dev.jdx.core.render.FlowExit
import dev.jdx.core.render.FlowValue
import dev.jdx.core.render.buildFlowReport
import dev.jdx.index.service.JdxService
import dev.jdx.index.workspace.InMemoryWorkspaceStore
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import org.junit.jupiter.api.Test

/** In-process tests for `jdx flow` (issue #288): service query and exit injected, tier 1. */
class FlowCommandTest {

    private class TestExit(val code: Int) : RuntimeException()

    private val noExit: (Int) -> Nothing = { throw TestExit(it) }

    private val noDiscovery: ProjectDiscoveryFn = { _, _, _, _ -> null }

    private val noEnv: (String) -> String? = { null }

    private fun report() = JdxService.ServiceOutcome.Flow(
        buildFlowReport(
            query = "com.example.Parser#parse(java.lang.String)",
            declaringType = "com.example.Parser",
            file = "Parser.java",
            hasCode = true,
            declaredThrows = listOf("java.io.IOException"),
            exits = listOf(
                FlowExit(
                    "throw",
                    listOf(FlowValue("new", "java.lang.IllegalArgumentException", "java.lang.IllegalArgumentException")),
                    "java.lang.IllegalArgumentException",
                    12,
                ),
                FlowExit("return", listOf(FlowValue("param", "s", "java.lang.String")), "java.lang.String", 14),
            ),
            handlers = emptyList(),
            provenance = listOf(Provenance(artifact = "app.jar", origin = Origin.BYTECODE)),
        ),
    )

    private data class Run(val output: String, val exit: Int, val ref: String?, val options: JdxService.FlowOptions?)

    private fun run(args: List<String>, outcome: JdxService.ServiceOutcome = report()): Run {
        var seenRef: String? = null
        var seen: JdxService.FlowOptions? = null
        val query: FlowQuery = { ref, _, options ->
            seenRef = ref
            seen = options
            outcome
        }
        val original = System.out
        val buffer = ByteArrayOutputStream()
        System.setOut(PrintStream(buffer))
        val exit = try {
            FlowCommand(
                query = query,
                terminate = noExit,
                store = InMemoryWorkspaceStore(),
                getenv = noEnv,
                discover = noDiscovery,
                daemonRuntimeDir = null,
            ).parse(listOf("--jars", "app.jar") + args)
            0
        } catch (e: TestExit) {
            e.code
        } finally {
            System.setOut(original)
        }
        return Run(buffer.toString(Charsets.UTF_8), exit, seenRef, seen)
    }

    @Test
    fun `flow prints the report and exits 0`() {
        val run = run(listOf("com.example.Parser#parse"))
        run.exit shouldBe 0
        run.ref shouldBe "com.example.Parser#parse"
        run.options shouldBe JdxService.FlowOptions()
        run.output shouldContain "flow of com.example.Parser#parse(java.lang.String)"
        run.output shouldContain "declared throws: java.io.IOException"
        run.output shouldContain
            "  throw  java.lang.IllegalArgumentException  new java.lang.IllegalArgumentException  Parser.java:12"
        run.output shouldContain "  return  param s  Parser.java:14"
    }

    @Test
    fun `limit reaches the service and a negative limit is a usage error`() {
        run(listOf("com.example.Parser#parse", "--limit", "7")).options shouldBe JdxService.FlowOptions(limit = 7)
        val bad = run(listOf("com.example.Parser#parse", "--limit", "-1"))
        bad.exit shouldBe 3
        bad.output shouldContain "--limit"
    }

    @Test
    fun `json flag renders the envelope`() {
        val run = run(listOf("com.example.Parser#parse", "--json"))
        run.exit shouldBe 0
        run.output shouldContain "\"command\":\"flow\""
        run.output shouldContain "\"exits\":[{\"kind\":\"throw\""
    }

    @Test
    fun `the daemon request carries the ref and limit`() {
        // issue #291: flow is forwarded to a running daemon like the other read commands
        val request = dev.jdx.cli.DaemonClient.flowRequest("com.example.Parser#parse", limit = 7)
        request.command shouldBe dev.jdx.core.rpc.RpcCommand.FLOW
        request.query shouldBe "com.example.Parser#parse"
        request.params shouldBe mapOf("limit" to "7")
        dev.jdx.cli.DaemonClient.flowRequest("a.B#c").params shouldBe mapOf("limit" to "50")
    }

    @Test
    fun `service failures keep their exit code`() {
        val ambiguous = JdxService.ServiceOutcome.Failure(
            ErrorResult.ambiguous(
                "com.example.Parser#parse",
                listOf("com.example.Parser#parse(int)", "com.example.Parser#parse(java.lang.String)"),
            ),
        )
        val run = run(listOf("com.example.Parser#parse"), ambiguous)
        run.exit shouldBe 2
        run.output shouldContain "com.example.Parser#parse(int)"
    }

    private fun mappedRun(args: List<String>, seen: MutableList<String>): Run {
        val file = java.nio.file.Files.createTempFile("jdx-map", ".tiny")
        java.nio.file.Files.writeString(
            file,
            "tiny\t2\t0\tintermediary\tnamed\nc\tcom/example/Parser\tcom/named/Reader\n" +
                "\tm\t(Ljava/lang/String;)Ljava/lang/String;\tparse\tread\n",
        )
        var opts: JdxService.FlowOptions? = null
        val query: FlowQuery = { ref, _, options ->
            seen += ref
            opts = options
            if (ref.startsWith("com.example.Parser#parse")) report()
            else JdxService.ServiceOutcome.Failure(ErrorResult.notFound(ref))
        }
        val original = System.out
        val buffer = ByteArrayOutputStream()
        System.setOut(PrintStream(buffer))
        val exit = try {
            FlowCommand(
                query = query,
                terminate = noExit,
                store = InMemoryWorkspaceStore(),
                getenv = noEnv,
                discover = noDiscovery,
                daemonRuntimeDir = null,
            ).parse(listOf("--jars", "app.jar") + args + listOf("--mappings", file.toString()))
            0
        } catch (e: TestExit) {
            e.code
        } finally {
            System.setOut(original)
            java.nio.file.Files.delete(file)
        }
        return Run(buffer.toString(Charsets.UTF_8), exit, seen.lastOrNull(), opts)
    }

    @Test
    fun `mappings translates a named method ref and keeps the limit`() {
        val seen = mutableListOf<String>()
        val run = mappedRun(listOf("com.named.Reader#read", "--limit", "7"), seen)
        run.exit shouldBe 0
        seen.first() shouldBe "com.named.Reader#read"
        seen.last() shouldBe "com.example.Parser#parse"
        run.options?.limit shouldBe 7
        run.output shouldContain "mapped: com.named.Reader#read (named) -> com.example.Parser#parse (intermediary)"
        run.output shouldContain "java.lang.IllegalArgumentException"
    }

    @Test
    fun `mappings json carries the mapping object and jar-namespace producers`() {
        val seen = mutableListOf<String>()
        val run = mappedRun(listOf("com.named.Reader#read", "--json"), seen)
        run.exit shouldBe 0
        run.output shouldContain "\"command\":\"flow\""
        run.output shouldContain "\"mapping\""
        run.output shouldContain "com.example.Parser#parse"
    }

    @Test
    fun `mappings with a ref the jar knows as typed runs it once unmapped`() {
        val seen = mutableListOf<String>()
        val run = mappedRun(listOf("com.example.Parser#parse"), seen)
        run.exit shouldBe 0
        seen shouldBe listOf("com.example.Parser#parse")
    }
}

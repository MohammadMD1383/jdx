package dev.jdx.cli.commands

import com.github.ajalt.clikt.core.parse
import dev.jdx.core.render.CallDirection
import dev.jdx.core.render.CallNode
import dev.jdx.core.render.buildCallListing
import dev.jdx.index.service.JdxService
import dev.jdx.index.workspace.InMemoryWorkspaceStore
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import org.junit.jupiter.api.Test

/**
 * In-process tests for `jdx callers` / `jdx calls` (T-033).
 *
 * No disk, no jars: the service query and the process exit are both injected, so every
 * path — including the non-zero exits — runs in tier 1. Real-artifact behaviour (the
 * fixture jar) is tier 2 in `CallCommandsServiceTest`.
 */
class CallCommandsTest {

    private class TestExit(val code: Int) : RuntimeException()

    private val noExit: (Int) -> Nothing = { throw TestExit(it) }

    private val noDiscovery: ProjectDiscoveryFn = { _, _, _, _ -> null }

    // Hermetic roots (T-066/T-070): an empty in-memory store and an empty environment,
    // so the contributor's ambient `~/.config/jdx/active-workspace` (e.g. `fx`) and
    // `JDX_WORKSPACE` can never re-root these assertions.
    private val noEnv: (String) -> String? = { null }

    private fun callOutcome(query: String, direction: CallDirection) = JdxService.ServiceOutcome.CallGraph(
        buildCallListing(
            query = query,
            targetRef = "com.example.Lib#greet",
            direction = direction,
            roots = listOf(
                CallNode(ref = "com.example.App#run()", artifact = "app.jar"),
            ),
        ),
    )

    private data class Run(val output: String, val exit: Int, val options: JdxService.CallOptions?)

    private fun runCallers(args: List<String>): Run {
        var seen: JdxService.CallOptions? = null
        val query: CallGraphQuery = { ref, _, options, _ ->
            seen = options
            callOutcome(ref, CallDirection.CALLERS)
        }
        val original = System.out
        val buffer = ByteArrayOutputStream()
        System.setOut(PrintStream(buffer))
        val exit = try {
            CallersCommand(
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

    private fun runCalls(args: List<String>): Run {
        var seen: JdxService.CallOptions? = null
        val query: CallGraphQuery = { ref, _, options, _ ->
            seen = options
            callOutcome(ref, CallDirection.CALLS)
        }
        val original = System.out
        val buffer = ByteArrayOutputStream()
        System.setOut(PrintStream(buffer))
        val exit = try {
            CallsCommand(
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
    fun `callers prints the tree text and exits 0`() {
        val run = runCallers(listOf("com.example.Lib#greet(java.lang.String)"))
        run.exit shouldBe 0
        run.output shouldContain "callers of 'com.example.Lib#greet(java.lang.String)'"
        run.output shouldContain "call com.example.App#run()"
    }

    @Test
    fun `calls prints the tree text and exits 0`() {
        val run = runCalls(listOf("com.example.App#run()"))
        run.exit shouldBe 0
        run.output shouldContain "calls from 'com.example.App#run()'"
        run.output shouldContain "call com.example.App#run()"
    }

    @Test
    fun `depth limit and artifact filters reach the service`() {
        val run = runCallers(
            listOf(
                "com.example.Lib#greet",
                "--depth", "3",
                "--limit", "10",
                "--in", "app*",
                "--exclude", "jdk*",
            ),
        )
        run.exit shouldBe 0
        run.options?.depth shouldBe 3
        run.options?.limit shouldBe 10
        run.options?.inArtifact shouldBe "app*"
        run.options?.exclude shouldBe "jdk*"
        run.options?.exact shouldBe false
    }

    @Test
    fun `exact reaches the service for callers`() {
        val run = runCallers(listOf("com.example.Lib#greet", "--exact"))
        run.exit shouldBe 0
        run.options?.exact shouldBe true
    }

    @Test
    fun `external-only reaches the service for calls only`() {
        val run = runCalls(listOf("com.example.App#run()", "--external-only"))
        run.exit shouldBe 0
        run.options?.externalOnly shouldBe true
        runCallers(listOf("com.example.Lib#greet")).options?.externalOnly shouldBe false
    }

    @Test
    fun `negative limit and zero depth exit 3 without querying`() {
        var queried = false
        val query: CallGraphQuery = { ref, _, _, _ ->
            queried = true
            callOutcome(ref, CallDirection.CALLERS)
        }
        val original = System.out
        System.setOut(PrintStream(ByteArrayOutputStream()))
        try {
            CallersCommand(
                query = query,
                terminate = noExit,
                store = InMemoryWorkspaceStore(),
                getenv = noEnv,
                discover = noDiscovery,
            ).parse(listOf("--jars", "app.jar", "com.example.Lib#greet", "--limit", "-1"))
        } catch (e: TestExit) {
            e.code shouldBe 3
        } finally {
            System.setOut(original)
        }
        queried shouldBe false
        val depthRun = runCalls(listOf("com.example.App#run()", "--depth", "0"))
        depthRun.exit shouldBe 3
        depthRun.output shouldContain "--depth must be >= 1"
    }

    private fun runMapped(
        direction: CallDirection,
        args: List<String>,
        seen: MutableList<String>,
        emptyTarget: Boolean = false,
    ): Run {
        val file = java.nio.file.Files.createTempFile("jdx-map", ".tiny")
        java.nio.file.Files.writeString(
            file,
            "tiny\t2\t0\tintermediary\tnamed\nc\tcom/example/Lib\tcom/named/Greeter\n" +
                "\tm\t(Ljava/lang/String;)V\tgreet\tsayHello\n",
        )
        var last: JdxService.CallOptions? = null
        val query: CallGraphQuery = { ref, _, options, dir ->
            seen += ref
            last = options
            dir shouldBe direction
            if (ref == "com.example.Lib#greet" && emptyTarget) {
                JdxService.ServiceOutcome.Failure(
                    dev.jdx.core.render.ErrorResult.notFound(
                        ref,
                        detail = "no calls from '$ref' in the workspace",
                        targetResolved = true,
                    ),
                )
            } else if (ref == "com.example.Lib#greet") callOutcome(ref, direction)
            else JdxService.ServiceOutcome.Failure(dev.jdx.core.render.ErrorResult.notFound(ref))
        }
        val original = System.out
        val buffer = ByteArrayOutputStream()
        System.setOut(PrintStream(buffer))
        val all = listOf("--jars", "app.jar") + args + listOf("--mappings", file.toString())
        val exit = try {
            if (direction == CallDirection.CALLERS) {
                CallersCommand(
                    query = query,
                    terminate = noExit,
                    store = InMemoryWorkspaceStore(),
                    getenv = noEnv,
                    discover = noDiscovery,
                ).parse(all)
            } else {
                CallsCommand(
                    query = query,
                    terminate = noExit,
                    store = InMemoryWorkspaceStore(),
                    getenv = noEnv,
                    discover = noDiscovery,
                ).parse(all)
            }
            0
        } catch (e: TestExit) {
            e.code
        } finally {
            System.setOut(original)
            java.nio.file.Files.delete(file)
        }
        return Run(buffer.toString(Charsets.UTF_8), exit, last)
    }

    @Test
    fun `callers mappings translates a named member ref and prints provenance`() {
        val seen = mutableListOf<String>()
        val run = runMapped(CallDirection.CALLERS, listOf("com.named.Greeter#sayHello", "--depth", "2"), seen)
        run.exit shouldBe 0
        seen shouldBe listOf("com.named.Greeter#sayHello", "com.example.Lib#greet")
        run.options?.depth shouldBe 2
        run.output shouldContain "mapped: com.named.Greeter#sayHello (named) -> com.example.Lib#greet (intermediary)"
        run.output shouldContain "com.example.App#run()"
    }

    @Test
    fun `calls mappings translates a named member ref and prints provenance`() {
        val seen = mutableListOf<String>()
        val run = runMapped(CallDirection.CALLS, listOf("com.named.Greeter#sayHello"), seen)
        run.exit shouldBe 0
        seen shouldBe listOf("com.named.Greeter#sayHello", "com.example.Lib#greet")
        run.output shouldContain "mapped: com.named.Greeter#sayHello (named) -> com.example.Lib#greet (intermediary)"
    }

    @Test
    fun `calls mappings on a method with no calls says no calls under the mapped line`() {
        // issue #294: was 'not found: com.named.Greeter#sayHello'
        val seen = mutableListOf<String>()
        val run = runMapped(CallDirection.CALLS, listOf("com.named.Greeter#sayHello"), seen, emptyTarget = true)
        run.exit shouldBe 1
        run.output shouldContain "mapped: com.named.Greeter#sayHello (named) -> com.example.Lib#greet (intermediary)"
        run.output shouldContain "no calls from 'com.example.Lib#greet' in the workspace"
        run.output shouldNotContain "not found: com.named.Greeter#sayHello"
    }
}

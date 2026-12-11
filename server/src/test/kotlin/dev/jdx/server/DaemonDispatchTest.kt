package dev.jdx.server

import dev.jdx.core.rpc.RPC_VERSION
import dev.jdx.core.rpc.RpcCommand
import dev.jdx.core.rpc.RpcRequest
import dev.jdx.index.mappings.MappedQuery
import dev.jdx.index.service.JdxService
import dev.jdx.index.service.toJsonWithWarmText
import dev.jdx.index.service.dispatch
import dev.jdx.index.workspace.InMemoryWorkspaceStore
import dev.jdx.index.workspace.WorkspaceDefinition
import dev.jdx.testsupport.paths.shortSocketDir
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.io.File
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/**
 * Tier 2: the daemon answers every read query over the live socket (T-082) —
 * the `jdxServiceHandler` wired the way `daemon run` wires it.
 *
 * The acceptance is socket parity: each [RpcCommand] round-tripped through the
 * unix socket returns the same bytes as the in-process
 * [JdxService.dispatch] call, so T-046 parity stays structural. `health` and
 * `version` stay on the transport internals; a missing workspace reads as an
 * exit-4 envelope, never a drop.
 */
@Tag("tier2")
class DaemonDispatchTest {

    @TempDir
    lateinit var tempDir: Path

    // Short socket scope: sun_path caps binds (104 macOS) while @TempDir
    // reads /var/folders/... there. Lazy — socket() must stay stable in-test.
    private val socketScope: Path by lazy { shortSocketDir("dispatch") }

    private fun fixtureJar(): File {
        val dir = System.getProperty("jdx.fixturesDir")?.let { File(it) }
            ?: fail("jdx.fixturesDir not set (root build wires it; see build.gradle.kts (#82))")
        return dir.listFiles { file ->
            file.isFile && file.name.startsWith("testfixtures-") && !file.name.endsWith("-sources.jar")
        }?.singleOrNull() ?: fail("expected exactly one binary fixture jar in $dir")
    }

    private fun fixtureRoots(): JdxService.RootsSpec =
        JdxService.RootsSpec(jarSpecs = listOf(fixtureJar().absolutePath), includeJdk = false)

    /** A server running the production dispatch handler over the `fx` workspace. */
    private fun dispatchServer(store: InMemoryWorkspaceStore = fixtureStore()): DaemonServer {
        val socket = DaemonPaths.socketPath(socketScope, "fx")
        lateinit var server: DaemonServer
        val handler = jdxServiceHandler(
            workspace = "fx",
            status = { server.snapshot() },
            appVersion = "test-0.0.0",
            store = store,
        )
        server = DaemonServer(
            workspace = "fx",
            socketPath = socket,
            pidPath = DaemonPaths.pidPath(socket),
            idleTimeout = null,
            appVersion = "test-0.0.0",
            handler = handler,
        )
        return server
    }

    private fun fixtureStore(): InMemoryWorkspaceStore =
        InMemoryWorkspaceStore().also {
            it.save(WorkspaceDefinition(name = "fx", jars = listOf(fixtureJar().absolutePath), includeJdk = false))
        }

    private fun socket(): Path = DaemonPaths.socketPath(socketScope, "fx")

    private fun req(command: RpcCommand, query: String = "", vararg params: Pair<String, String>): RpcRequest =
        RpcRequest(command, query, params.toMap())

    @Test
    fun `every read command round-trips the same bytes as the in-process call`() {
        val requests = listOf(
            req(RpcCommand.SHOW, "dev.jdx.fixtures.Generics"),
            req(RpcCommand.MEMBERS, "dev.jdx.fixtures.Generics", "kind" to "method", "limit" to "5"),
            req(RpcCommand.OUTLINE, "dev.jdx.fixtures.Generics"),
            req(RpcCommand.BODY, "dev.jdx.fixtures.Generics#identity(java.lang.Object)"),
            req(RpcCommand.SOURCE, "dev.jdx.fixtures.Generics", "maxLines" to "20"),
            req(RpcCommand.SIGNATURE, "dev.jdx.fixtures.Generics#identity"),
            req(RpcCommand.DOC, "dev.jdx.fixtures.Generics"),
            req(RpcCommand.SEARCH, "*Generic*"),
            req(RpcCommand.RESOLVE, "Generics"),
            req(RpcCommand.LS, "dev.jdx.fixtures"),
            req(RpcCommand.TREE, ""),
            req(RpcCommand.USAGES, "dev.jdx.fixtures.SealedHierarchy"),
            req(RpcCommand.HIERARCHY, "dev.jdx.fixtures.SealedHierarchy"),
            req(RpcCommand.IMPLEMENTORS, "dev.jdx.fixtures.SealedHierarchy"),
            req(RpcCommand.CALLERS, "dev.jdx.fixtures.Generics#identity"),
            req(RpcCommand.CALLS, "dev.jdx.fixtures.Generics#identity(java.lang.Object)"),
            req(RpcCommand.SAMPLES, "dev.jdx.fixtures.Generics#identity"),
        )
        val server = dispatchServer()
        server.start()
        try {
            val roots = fixtureRoots()
            for (request in requests) {
                val line = DaemonProbe.roundTrip(socket(), request)
                line shouldNotBe null
                line!! shouldNotContain "\n"
                line shouldBe JdxService.dispatch(request, roots).toJson(request.command.wire)
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun `warm answers carry the query command and exit-0 successes`() {
        val server = dispatchServer()
        server.start()
        try {
            val line = DaemonProbe.roundTrip(socket(), req(RpcCommand.SHOW, "dev.jdx.fixtures.Generics"))
            line shouldNotBe null
            line!! shouldContain "\"command\":\"show\""
            line shouldContain "\"ok\":true"
            val members = DaemonProbe.roundTrip(
                socket(), req(RpcCommand.MEMBERS, "dev.jdx.fixtures.Generics", "limit" to "3"),
            )
            members shouldNotBe null
            members!! shouldContain "\"command\":\"members\""
            members shouldContain "\"ok\":true"
        } finally {
            server.stop()
        }
    }

    @Test
    fun `a missing workspace reads as exit 4, not a drop`() {
        val server = dispatchServer(InMemoryWorkspaceStore())
        server.start()
        try {
            val line = DaemonProbe.roundTrip(socket(), req(RpcCommand.SHOW, "dev.jdx.fixtures.Generics"))
            line shouldNotBe null
            line!! shouldContain "\"ok\":false"
            line shouldContain "\"code\":4"
            line shouldContain "no such workspace 'fx'"
            // The daemon survives: health still answers on the next connection.
            DaemonProbe.health(socket()) shouldNotBe null
        } finally {
            server.stop()
        }
    }

    @Test
    fun `doctor is refused honestly, health and version stay internal`() {
        val server = dispatchServer()
        server.start()
        try {
            val doctor = DaemonProbe.roundTrip(socket(), req(RpcCommand.DOCTOR))
            doctor shouldNotBe null
            doctor!! shouldContain "\"ok\":false"
            doctor shouldContain "\"code\":6"
            doctor shouldContain "doctor"
            doctor shouldContain "run the same query without the daemon"
            doctor shouldContain "jdx doctor"
            val version = DaemonProbe.roundTrip(socket(), req(RpcCommand.VERSION))
            version shouldNotBe null
            version!! shouldContain "\"version\":\"test-0.0.0\""
            val snapshot = DaemonProbe.health(socket())
            snapshot shouldNotBe null
            snapshot!!.rpcVersion shouldBe RPC_VERSION
        } finally {
            server.stop()
        }
    }

    @Test
    fun `daemon status counts dispatched queries`() {
        val server = dispatchServer()
        server.start()
        try {
            val before = DaemonProbe.health(socket())!!.queryCount
            DaemonProbe.roundTrip(socket(), req(RpcCommand.SHOW, "dev.jdx.fixtures.Generics"))
            DaemonProbe.roundTrip(socket(), req(RpcCommand.SEARCH, "*Generic*"))
            val after = DaemonProbe.health(socket())!!.queryCount
            after shouldBe before + 3 // two reads plus the second health probe
        } finally {
            server.stop()
        }
    }

    @Test
    fun `a mappings param runs the ref query through MappedQuery server-side (issue 24)`() {
        val file = tempDir.resolve("mappings.tiny").toFile()
        file.writeText("tiny\t2\t0\tintermediary\tnamed\nc\tdev/jdx/fixtures/Generics\tcom/named/Box\n")
        val server = dispatchServer()
        server.start()
        try {
            val roots = fixtureRoots()
            for (command in listOf(RpcCommand.SHOW, RpcCommand.MEMBERS)) {
                val request = req(command, "com.named.Box", "mappings" to file.absolutePath)
                val line = DaemonProbe.roundTrip(socket(), request)!!
                val inner = request.copy(params = request.params - "mappings")
                val cold = MappedQuery.run("com.named.Box", file.toPath()) { ref ->
                    JdxService.dispatch(inner.copy(query = ref), roots)
                }
                line shouldBe cold.toJson(command.wire)
                line shouldContain "\"ok\":true"
                line shouldContain "\"mapping\":"
            }
            val text = req(RpcCommand.SHOW, "com.named.Box", "mappings" to file.absolutePath, "warmText" to "true")
            val warm = DaemonProbe.roundTrip(socket(), text)!!
            val cold = MappedQuery.run("com.named.Box", file.toPath()) { ref ->
                JdxService.dispatch(req(RpcCommand.SHOW, ref), roots)
            }
            warm shouldBe cold.toJsonWithWarmText("show", text.params)
            warm shouldContain "mapped: com.named.Box"
            // Without the param the named ref stays unknown (exit 1), as before.
            DaemonProbe.roundTrip(socket(), req(RpcCommand.SHOW, "com.named.Box"))!! shouldContain "\"ok\":false"
        } finally {
            server.stop()
        }
    }

    @Test
    fun `flow with a mappings param answers like the cold MappedQuery (issue 308)`() {
        val file = tempDir.resolve("flow-mappings.tiny").toFile()
        file.writeText(
            "tiny\t2\t0\tintermediary\tnamed\nc\tdev/jdx/fixtures/Generics\tcom/named/Box\n" +
                "\tm\t(Ljava/lang/Object;)Ljava/lang/Object;\tidentity\twrap\n",
        )
        val server = dispatchServer()
        server.start()
        try {
            val roots = fixtureRoots()
            val query = "com.named.Box#wrap(java.lang.Object)"
            val request = req(RpcCommand.FLOW, query, "limit" to "5", "mappings" to file.absolutePath)
            val line = DaemonProbe.roundTrip(socket(), request)!!
            val inner = request.copy(params = request.params - "mappings")
            val cold = MappedQuery.run(query, file.toPath()) { ref ->
                JdxService.dispatch(inner.copy(query = ref), roots)
            }
            line shouldBe cold.toJson("flow")
            line shouldContain "\"ok\":true"
            line shouldContain "\"mapping\":"
        } finally {
            server.stop()
        }
    }

    @Test
    fun `members with mappings and printNamespace answers like the cold MappedQuery (issue 286)`() {
        val file = tempDir.resolve("names-mappings.tiny").toFile()
        file.writeText(
            "tiny\t2\t0\tintermediary\tnamed\nc\tdev/jdx/fixtures/Generics\tcom/named/Box\n" +
                "\tm\t(Ljava/lang/Object;)Ljava/lang/Object;\tidentity\twrap\n",
        )
        val server = dispatchServer()
        server.start()
        try {
            val roots = fixtureRoots()
            val query = "dev.jdx.fixtures.Generics"
            val request = req(RpcCommand.MEMBERS, query, "mappings" to file.absolutePath, "printNamespace" to "named")
            val line = DaemonProbe.roundTrip(socket(), request)!!
            val inner = request.copy(params = request.params - "mappings" - "printNamespace")
            val cold = MappedQuery.run(query, file.toPath(), "named") { ref ->
                JdxService.dispatch(inner.copy(query = ref), roots)
            }
            line shouldBe cold.toJson("members")
            line shouldContain "\"names\":{"
            line shouldContain "com.named.Box#wrap(java.lang.Object)"
        } finally {
            server.stop()
        }
    }

    @Test
    fun `a batch line with printNamespace is renamed, and without mappings is a usage error (issue 286)`() {
        val file = tempDir.resolve("batch-names.tiny").toFile()
        file.writeText("tiny\t2\t0\tintermediary\tnamed\nc\tdev/jdx/fixtures/Generics\tcom/named/Box\n")
        val roots = fixtureRoots()
        val renamed = dispatchMappedLine(
            req(RpcCommand.SHOW, "dev.jdx.fixtures.Generics", "mappings" to file.absolutePath, "printNamespace" to "named"),
        ) { JdxService.dispatch(it, roots) }
        renamed.exitCode shouldBe 0
        renamed.toJson("show") shouldContain "com.named.Box"
        val alone = dispatchMappedLine(req(RpcCommand.SHOW, "dev.jdx.fixtures.Generics", "printNamespace" to "named")) {
            JdxService.dispatch(it, roots)
        }
        alone.exitCode shouldBe 3
    }
}

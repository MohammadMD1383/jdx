package dev.jdx.server

import dev.jdx.core.rpc.RPC_VERSION
import dev.jdx.core.rpc.RpcCommand
import dev.jdx.core.rpc.RpcRequest
import dev.jdx.index.cache.EdgeCacheStats
import dev.jdx.index.service.JdxService
import dev.jdx.index.service.dispatch
import dev.jdx.index.workspace.InMemoryWorkspaceStore
import dev.jdx.index.workspace.WorkspaceDefinition
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.io.File
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail
import org.junit.jupiter.api.io.TempDir

/**
 * Tier 2: the HTTP server answers over real TCP on an ephemeral port (T-044).
 *
 * The acceptance is body parity: each route returns the same bytes as the
 * in-process [JdxService.dispatch] call, so the T-046 proof stays structural —
 * only the status code is HTTP-new (pinned here via [statusForExit]).
 */
@Tag("tier2")
class HttpServerTest {

    private val client: HttpClient = HttpClient.newHttpClient()

    private fun fixtureJar(): File {
        val dir = System.getProperty("jdx.fixturesDir")?.let { File(it) }
            ?: fail("jdx.fixturesDir not set (root build wires it; see build.gradle.kts (#82))")
        return dir.listFiles { file ->
            file.isFile && file.name.startsWith("testfixtures-") && !file.name.endsWith("-sources.jar")
        }?.singleOrNull() ?: fail("expected exactly one binary fixture jar in $dir")
    }

    private fun fixtureStore(name: String = "fx"): InMemoryWorkspaceStore =
        InMemoryWorkspaceStore().also {
            it.save(WorkspaceDefinition(name = name, jars = listOf(fixtureJar().absolutePath), includeJdk = false))
        }

    private fun fixtureRoots(): JdxService.RootsSpec =
        JdxService.RootsSpec(jarSpecs = listOf(fixtureJar().absolutePath), includeJdk = false)

    /** A server on 127.0.0.1 with an ephemeral port; the caller stops it. */
    private fun httpServer(workspace: String = "fx", store: InMemoryWorkspaceStore = fixtureStore()): JdxHttpServer =
        JdxHttpServer(workspace = workspace, bind = "127.0.0.1", port = 0, appVersion = "test-0.0.0", store = store)

    private fun base(server: JdxHttpServer): String {
        val address = server.localAddress()
        return "http://${address.hostString}:${address.port}/v1"
    }

    private fun get(server: JdxHttpServer, path: String): HttpResponse<String> =
        client.send(
            HttpRequest.newBuilder(URI(base(server) + path)).GET().build(),
            HttpResponse.BodyHandlers.ofString(),
        )

    private fun post(server: JdxHttpServer, path: String, body: String): HttpResponse<String> =
        client.send(
            HttpRequest.newBuilder(URI(base(server) + path))
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .header("Content-Type", "application/x-ndjson")
                .build(),
            HttpResponse.BodyHandlers.ofString(),
        )

    private fun enc(text: String): String = URLEncoder.encode(text, StandardCharsets.UTF_8)

    @Test
    fun `bind and port defaults stay localhost-only`() {
        DEFAULT_HTTP_BIND shouldBe "127.0.0.1"
        DEFAULT_HTTP_PORT shouldBe 7070
    }

    @Test
    fun `exit codes map to their http statuses`() {
        statusForExit(0) shouldBe 200
        statusForExit(1) shouldBe 404
        statusForExit(2) shouldBe 300
        statusForExit(3) shouldBe 400
        statusForExit(4) shouldBe 404
        statusForExit(5) shouldBe 502
        statusForExit(6) shouldBe 500
        statusForExit(99) shouldBe 500
    }

    @Test
    fun `query strings parse total and last-wins`() {
        parseQueryString(null) shouldBe emptyMap()
        parseQueryString("") shouldBe emptyMap()
        parseQueryString("query=a&limit=5") shouldBe mapOf("query" to "a", "limit" to "5")
        parseQueryString("limit=5&limit=7") shouldBe mapOf("limit" to "7")
        parseQueryString("bare") shouldBe mapOf("bare" to "")
        parseQueryString("a+b=c%20d") shouldBe mapOf("a b" to "c d")
        parseQueryString("a=%ZZ") shouldBe null
    }

    @Test
    fun `health reports the injected edge-cache stats`() {
        // Issue #236: a real edge-cache count instead of a hard-coded 0.
        val server = JdxHttpServer(
            workspace = "fx",
            bind = "127.0.0.1",
            port = 0,
            appVersion = "test-0.0.0",
            store = fixtureStore(),
            indexStats = { EdgeCacheStats(entries = 2, bytes = 77, stale = 1) },
        )
        server.start()
        try {
            get(server, "/health").body() shouldContain "\"indexedArtifacts\":2,\"indexedBytes\":77,\"indexedStale\":1,\"indexMode\":"
        } finally {
            server.stop()
        }
    }

    @Test
    fun `mappings answers over GET without a stored workspace`() {
        // Issue #227: the mapping file is the input; no workspace or classpath is read.
        val file = kotlin.io.path.createTempFile("jdx-mappings", ".tiny")
        try {
            java.nio.file.Files.writeString(file, "tiny\t2\t0\tofficial\tnamed\nc\ta\tcom/x/Foo\n")
            val server = httpServer(workspace = "no-such-workspace")
            server.start()
            try {
                val response = get(server, "/mappings?query=Foo&mappings=${enc(file.toString())}")
                response.statusCode() shouldBe 200
                response.body() shouldContain "\"command\":\"mappings\""
                response.body() shouldContain "\"ok\":true"
                response.body() shouldContain "com.x.Foo"
                get(server, "/mappings?query=Foo").body() shouldContain "--mappings is required for mappings"
            } finally {
                server.stop()
            }
        } finally {
            java.nio.file.Files.deleteIfExists(file)
        }
    }

    @Test
    fun `since answers over GET without a stored workspace`() {
        // Issue #310: since reads the JDK's ct.sym; no workspace or classpath is read.
        val server = httpServer(workspace = "no-such-workspace")
        server.start()
        try {
            val response = get(server, "/since?query=${enc("java.lang.String#isBlank")}")
            response.statusCode() shouldBe 200
            response.body() shouldContain "\"command\":\"since\""
            response.body() shouldContain "\"ok\":true"
            response.body() shouldContain "\"since\":11"
        } finally {
            server.stop()
        }
    }

    @Test
    fun `health answers the daemon-shaped envelope`() {
        val server = httpServer()
        server.start()
        try {
            val response = get(server, "/health")
            response.statusCode() shouldBe 200
            response.body() shouldContain "\"command\":\"health\""
            response.body() shouldContain "\"ok\":true"
            response.body() shouldContain "\"rpcVersion\":$RPC_VERSION"
            response.body() shouldContain "\"workspace\":\"fx\""
            // Issue #4: bare indexedArtifacts:0 is labeled live-roots-first.
            response.body() shouldContain "\"indexedArtifacts\":0,\"indexedBytes\":0,\"indexedStale\":0"
            response.body() shouldContain "\"indexMode\":\"live-roots-first\""
            response.body() shouldNotContain "\n"
        } finally {
            server.stop()
        }
    }

    @Test
    fun `one query GET returns the same bytes as the in-process call`() {
        val server = httpServer()
        server.start()
        try {
            val query = "dev.jdx.fixtures.Generics"
            val response = get(server, "/members?query=${enc(query)}&limit=5")
            val expected = JdxService.dispatch(
                RpcRequest(RpcCommand.MEMBERS, query, mapOf("limit" to "5")),
                fixtureRoots(),
            ).toJson("members")
            response.statusCode() shouldBe 200
            response.body() shouldBe expected
        } finally {
            server.stop()
        }
    }

    @Test
    fun `a not-found query carries its 404 status with the identical envelope`() {
        val server = httpServer()
        server.start()
        try {
            val query = "dev.jdx.fixtures.NoSuchType"
            val response = get(server, "/show?query=${enc(query)}")
            val expected = JdxService.dispatch(RpcRequest(RpcCommand.SHOW, query), fixtureRoots()).toJson("show")
            response.statusCode() shouldBe 404
            response.body() shouldBe expected
            response.body() shouldContain "\"code\":1"
        } finally {
            server.stop()
        }
    }

    @Test
    fun `a batch POST answers one envelope line per request`() {
        val server = httpServer()
        server.start()
        try {
            val show = RpcRequest(RpcCommand.SHOW, "dev.jdx.fixtures.Generics")
            val members = RpcRequest(RpcCommand.MEMBERS, "dev.jdx.fixtures.Generics", mapOf("limit" to "3"))
            val response = post(server, "/batch", show.frame() + members.frame())
            val expected = listOf(
                JdxService.dispatch(show, fixtureRoots()).toJson("show"),
                JdxService.dispatch(members, fixtureRoots()).toJson("members"),
            ).joinToString("\n")
            response.statusCode() shouldBe 200
            response.body() shouldBe expected
        } finally {
            server.stop()
        }
    }

    @Test
    fun `a batch survives a malformed line and an empty body is usage`() {
        val server = httpServer()
        server.start()
        try {
            val good = RpcRequest(RpcCommand.SHOW, "dev.jdx.fixtures.Generics")
            val mixed = post(server, "/batch", "{not json\n" + good.frame())
            mixed.statusCode() shouldBe 200
            val lines = mixed.body().split('\n')
            lines.size shouldBe 2
            lines[0] shouldContain "\"command\":\"unknown\""
            lines[0] shouldContain "\"code\":6"
            lines[1] shouldBe JdxService.dispatch(good, fixtureRoots()).toJson("show")

            val empty = post(server, "/batch", "\n  \n")
            empty.statusCode() shouldBe 400
            empty.body() shouldContain "\"code\":3"
        } finally {
            server.stop()
        }
    }

    @Test
    fun `a missing workspace reads as exit 4, with a per-call override`() {
        val store = fixtureStore()
        val server = httpServer(workspace = "missing", store = store)
        server.start()
        try {
            val query = "dev.jdx.fixtures.Generics"
            val missing = get(server, "/show?query=${enc(query)}")
            missing.statusCode() shouldBe 404
            missing.body() shouldContain "\"code\":4"
            missing.body() shouldContain "no such workspace 'missing'"

            val viaParam = client.send(
                HttpRequest.newBuilder(URI("${base(server)}/show?query=${enc(query)}&workspace=fx")).GET().build(),
                HttpResponse.BodyHandlers.ofString(),
            )
            viaParam.statusCode() shouldBe 200
            viaParam.body() shouldBe JdxService.dispatch(
                RpcRequest(RpcCommand.SHOW, query),
                fixtureRoots(),
            ).toJson("show")
        } finally {
            server.stop()
        }
    }

    @Test
    fun `doctor is refused honestly and unknown paths and methods are envelopes`() {
        val server = httpServer()
        server.start()
        try {
            val doctor = get(server, "/show?query=x")
            doctor.statusCode() shouldBe 404 // sanity: the server answers (x is not a known type)

            val refused = get(server, "/doctor")
            refused.body() shouldContain "\"code\":6"
            refused.body() shouldContain "doctor"
            refused.body() shouldContain "run `jdx doctor`"
            refused.statusCode() shouldBe statusForExit(6)
            refused.statusCode() shouldBe 500

            val unknown = get(server, "/frobnicate?query=x")
            unknown.statusCode() shouldBe 404
            unknown.body() shouldContain "\"command\":\"unknown\""

            val wrongMethod = post(server, "/members?query=x", "")
            wrongMethod.statusCode() shouldBe 405

            val getBatch = get(server, "/batch")
            getBatch.statusCode() shouldBe 405
        } finally {
            server.stop()
        }
    }

    @Test
    fun `version answers the build version`() {
        val server = httpServer()
        server.start()
        try {
            val response = get(server, "/version")
            response.statusCode() shouldBe 200
            response.body() shouldContain "\"command\":\"version\""
            response.body() shouldContain "\"version\":\"test-0.0.0\""
        } finally {
            server.stop()
        }
    }

    // -- mappings on the ref endpoints (issue #278, part of #24) ----------------------------

    private fun tinyMappings(dir: Path): Path {
        val file = dir.resolve("fx.tiny")
        Files.writeString(
            file,
            "tiny\t2\t0\tintermediary\tnamed\nc\tdev/jdx/fixtures/Generics\tcom/named/Box\n" +
                "\tm\t(Ljava/lang/Object;)Ljava/lang/Object;\tidentity\twrap\n",
        )
        return file
    }

    @Test
    fun `show with mappings answers the jar's own card plus a mapping object`(@TempDir dir: Path) {
        val file = tinyMappings(dir)
        val server = httpServer()
        server.start()
        try {
            val response = get(server, "/show?query=${enc("com.named.Box")}&mappings=${enc(file.toString())}")
            response.statusCode() shouldBe 200
            val body = response.body()
            body shouldContain "\"mapping\":"
            body shouldContain "com.named.Box"
            body shouldNotContain "\n"
            val plain = JdxService.dispatch(RpcRequest(RpcCommand.SHOW, "dev.jdx.fixtures.Generics"), fixtureRoots())
                .toJson("show")
            body shouldContain plain.dropLast(1)
        } finally {
            server.stop()
        }
    }

    @Test
    fun `members with mappings keeps the other params and never forwards mappings`(@TempDir dir: Path) {
        val file = tinyMappings(dir)
        val server = httpServer()
        server.start()
        try {
            val response = get(
                server,
                "/members?query=${enc("com.named.Box")}&kind=method&limit=3&mappings=${enc(file.toString())}",
            )
            response.statusCode() shouldBe 200
            val expected = JdxService.dispatch(
                RpcRequest(RpcCommand.MEMBERS, "dev.jdx.fixtures.Generics", mapOf("kind" to "method", "limit" to "3")),
                fixtureRoots(),
            ).toJson("members")
            response.body() shouldContain expected.dropLast(1)
            response.body() shouldContain "\"mapping\":"
        } finally {
            server.stop()
        }
    }

    @Test
    fun `body with mappings translates a member ref`(@TempDir dir: Path) {
        val file = tinyMappings(dir)
        val server = httpServer()
        server.start()
        try {
            val query = "com.named.Box#wrap(java.lang.Object)"
            val response = get(server, "/body?query=${enc(query)}&mappings=${enc(file.toString())}")
            response.statusCode() shouldBe 200
            response.body() shouldContain "\"ok\":true"
            response.body() shouldContain "identity"
            response.body() shouldContain "\"mapping\":"
        } finally {
            server.stop()
        }
    }

    @Test
    fun `flow with mappings translates a method ref (issue 308)`(@TempDir dir: Path) {
        val file = tinyMappings(dir)
        val server = httpServer()
        server.start()
        try {
            val query = "com.named.Box#wrap(java.lang.Object)"
            val response = get(server, "/flow?query=${enc(query)}&mappings=${enc(file.toString())}&limit=5")
            response.statusCode() shouldBe 200
            response.body() shouldContain "\"ok\":true"
            response.body() shouldContain "\"command\":\"flow\""
            response.body() shouldContain "identity"
            response.body() shouldContain "\"mapping\":"
        } finally {
            server.stop()
        }
    }

    @Test
    fun `outline and resolve take mappings (issue 287)`(@TempDir dir: Path) {
        val file = tinyMappings(dir)
        val server = httpServer()
        server.start()
        try {
            for (command in listOf("outline", "resolve")) {
                val response = get(server, "/$command?query=${enc("com.named.Box")}&mappings=${enc(file.toString())}")
                response.statusCode() shouldBe 200
                response.body() shouldContain "\"ok\":true"
                response.body() shouldContain "\"command\":\"$command\""
                response.body() shouldContain "\"mapping\":"
                response.body() shouldContain "dev.jdx.fixtures.Generics"
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun `printNamespace prints the answer in the mapped namespace (issue 286)`(@TempDir dir: Path) {
        val file = tinyMappings(dir)
        val server = httpServer()
        server.start()
        try {
            val base = "/members?query=${enc("dev.jdx.fixtures.Generics")}&mappings=${enc(file.toString())}"
            val response = get(server, "$base&printNamespace=named")
            response.statusCode() shouldBe 200
            response.body() shouldContain "\"names\":{\"file\":\"fx.tiny\""
            response.body() shouldContain "com.named.Box#wrap(java.lang.Object)"
            get(server, "$base&printNamespace=yarn").statusCode() shouldBe 400
            get(server, "/members?query=${enc("dev.jdx.fixtures.Generics")}&printNamespace=named").statusCode() shouldBe 400
        } finally {
            server.stop()
        }
    }

    @Test
    fun `a ref the jar answers as typed is byte-identical without a mapping`(@TempDir dir: Path) {
        val file = tinyMappings(dir)
        val server = httpServer()
        server.start()
        try {
            val query = "dev.jdx.fixtures.Generics"
            val response = get(server, "/show?query=${enc(query)}&mappings=${enc(file.toString())}")
            response.statusCode() shouldBe 200
            response.body() shouldBe JdxService.dispatch(RpcRequest(RpcCommand.SHOW, query), fixtureRoots()).toJson("show")
        } finally {
            server.stop()
        }
    }

    @Test
    fun `a missing mappings file is a 400 before any query`() {
        val server = httpServer()
        server.start()
        try {
            val response = get(server, "/show?query=${enc("com.named.Box")}&mappings=${enc("/nonexistent/jdx-missing.tiny")}")
            response.statusCode() shouldBe 400
            response.body() shouldContain "\"ok\":false"
            response.body() shouldContain "\"code\":3"
        } finally {
            server.stop()
        }
    }

    @Test
    fun `batch lines with a mappings param translate like GET and fail only their own line`(@TempDir dir: Path) {
        val file = tinyMappings(dir)
        val server = httpServer()
        server.start()
        try {
            val mapped = RpcRequest(RpcCommand.SHOW, "com.named.Box", mapOf("mappings" to file.toString()))
            val plain = RpcRequest(RpcCommand.SHOW, "dev.jdx.fixtures.Generics")
            val missing = RpcRequest(RpcCommand.BODY, "com.named.Box#wrap", mapOf("mappings" to "/nonexistent/jdx-missing.tiny"))
            val response = post(server, "/batch", mapped.frame() + plain.frame() + missing.frame())
            response.statusCode() shouldBe 200
            val lines = response.body().split('\n')
            lines.size shouldBe 3
            lines[0] shouldBe get(server, "/show?query=${enc("com.named.Box")}&mappings=${enc(file.toString())}").body()
            lines[0] shouldContain "\"mapping\":"
            lines[1] shouldBe JdxService.dispatch(plain, fixtureRoots()).toJson("show")
            lines[2] shouldContain "\"ok\":false"
            lines[2] shouldContain "\"code\":3"
        } finally {
            server.stop()
        }
    }

    @Test
    fun `the ref endpoints that take mappings match the cli and mcp set`() {
        HTTP_MAPPABLE_COMMANDS.map { it.wire }.toSet() shouldBe
            setOf(
                "show", "members", "body", "usages", "callers", "calls",
                "hierarchy", "implementors", "signature", "doc", "source", "flow",
                "outline", "samples", "annotated", "resolve",
            )
    }
}

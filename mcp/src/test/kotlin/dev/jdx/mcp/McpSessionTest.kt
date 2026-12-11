package dev.jdx.mcp

import dev.jdx.core.rpc.RpcCommand
import dev.jdx.core.rpc.RpcRequest
import dev.jdx.index.cache.EdgeCacheStats
import dev.jdx.index.service.JdxService
import dev.jdx.index.service.dispatch
import dev.jdx.index.workspace.InMemoryWorkspaceStore
import dev.jdx.index.workspace.WorkspaceDefinition
import dev.jdx.testsupport.fixtures.FixtureJars
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * Tier 2: the MCP session over the real fixture jar (T-043).
 *
 * The acceptance is byte parity: every `jdx_<wire>` tool returns the same
 * bytes as the in-process service call for the hand-written equivalent
 * [RpcRequest], so MCP answers are byte-identical to CLI `--json` answers by
 * construction (the T-046 proof feeds on this, D-056 §1). Param errors read
 * as exit-3 envelopes naming the param; missing workspaces as exit 4;
 * `doctor` as an honest exit-6 refusal; every line is one line (framing
 * safety, mirroring the daemon's strict 1:1 mapping).
 */
@Tag("tier2")
class McpSessionTest {

    private val lenientJson: Json = Json { ignoreUnknownKeys = true }

    private fun fixtureStore(): InMemoryWorkspaceStore {
        val jar = FixtureJars.binaryJar().absolutePath
        return InMemoryWorkspaceStore().also {
            it.save(WorkspaceDefinition(name = "fx", jars = listOf(jar), includeJdk = false))
        }
    }

    private fun session(
        workspace: String = "fx",
        discover: Boolean = false,
        workingDir: Path = Paths.get("").toAbsolutePath(),
        cache: Path? = null,
        gradle: Path? = null,
        m2: Path? = null,
        stats: EdgeCacheStats = EdgeCacheStats(),
    ): McpSession = McpSession(
        workspace = workspace,
        appVersion = "test",
        store = fixtureStore(),
        discoverByDefault = discover,
        workingDir = workingDir,
        discoveryCache = cache,
        gradleFilesRoot = gradle,
        m2Repo = m2,
        indexStats = { stats },
    )

    private fun envelopeOf(text: String) = lenientJson.parseToJsonElement(text).jsonObject

    /** Calls one tool and asserts the parity contract: identical bytes, one line, matching command. */
    private fun checkParity(
        toolName: String,
        args: kotlinx.serialization.json.JsonObject,
        expectedRequest: RpcRequest,
        roots: JdxService.RootsSpec,
    ): McpSession.McpResult {
        val result = session().callTool(toolName, args)
        val expected = JdxService.dispatch(expectedRequest, roots).toJson(expectedRequest.command.wire)
        result.text shouldBe expected
        result.text shouldNotContain "\n"
        envelopeOf(result.text)["command"]?.jsonPrimitive?.content shouldBe expectedRequest.command.wire
        return result
    }

    private fun roots(): JdxService.RootsSpec = JdxService.RootsSpec(
        jarSpecs = listOf(FixtureJars.binaryJar().absolutePath),
        includeJdk = false,
    )

    private fun args(query: String, vararg params: Pair<String, Any?>) = buildJsonObject {
        put("query", query)
        for ((key, value) in params) {
            when (value) {
                is String -> put(key, value)
                is Int -> put(key, value)
                is Boolean -> put(key, value)
                else -> throw IllegalArgumentException("test only builds scalar args")
            }
        }
    }

    // -- parity: one request per read tool -------------------------------------------------

    @Test
    fun `show answers the class card`() {
        val query = "dev.jdx.fixtures.Generics"
        val result = checkParity("jdx_show", args(query), RpcRequest(RpcCommand.SHOW, query), roots())
        result.isError shouldBe false
    }

    @Test
    fun `members forwards kind limit and view`() {
        val query = "dev.jdx.fixtures.Generics"
        val result = checkParity(
            "jdx_members", args(query, "kind" to "method", "limit" to 5, "view" to "jvm"),
            RpcRequest(RpcCommand.MEMBERS, query, mapOf("kind" to "method", "limit" to "5", "view" to "jvm")),
            roots(),
        )
        result.isError shouldBe false
    }

    @Test
    fun `outline forwards access and sort`() {
        val query = "dev.jdx.fixtures.Generics"
        val result = checkParity(
            "jdx_outline", args(query, "access" to "public", "sort" to "name"),
            RpcRequest(RpcCommand.OUTLINE, query, mapOf("access" to "public", "sort" to "name")),
            roots(),
        )
        result.isError shouldBe false
    }

    @Test
    fun `body forwards maxLines and withSignature`() {
        val query = "dev.jdx.fixtures.Generics#identity(java.lang.Object)"
        val result = checkParity(
            "jdx_body", args(query, "maxLines" to 50, "withSignature" to true),
            RpcRequest(RpcCommand.BODY, query, mapOf("maxLines" to "50", "withSignature" to "true")),
            roots(),
        )
        result.isError shouldBe false
    }

    @Test
    fun `source forwards a lines window`() {
        val query = "dev.jdx.fixtures.Generics"
        checkParity(
            "jdx_source", args(query, "lines" to "1:10", "lineNumbers" to true),
            RpcRequest(RpcCommand.SOURCE, query, mapOf("lines" to "1:10", "lineNumbers" to "true")),
            roots(),
        )
    }

    @Test
    fun `signature forwards view and limit`() {
        val query = "dev.jdx.fixtures.Generics#identity"
        val result = checkParity(
            "jdx_signature", args(query, "view" to "jvm", "limit" to 10),
            RpcRequest(RpcCommand.SIGNATURE, query, mapOf("view" to "jvm", "limit" to "10")),
            roots(),
        )
        result.isError shouldBe false
    }

    @Test
    fun `doc forwards raw`() {
        val query = "dev.jdx.fixtures.Generics"
        checkParity(
            "jdx_doc", args(query, "raw" to true),
            RpcRequest(RpcCommand.DOC, query, mapOf("raw" to "true")),
            roots(),
        )
    }

    @Test
    fun `search forwards kind`() {
        val result = checkParity(
            "jdx_search", args("*Generic*", "kind" to "class"),
            RpcRequest(RpcCommand.SEARCH, "*Generic*", mapOf("kind" to "class")),
            roots(),
        )
        result.isError shouldBe false
    }

    @Test
    fun `resolve forwards limit`() {
        val result = checkParity(
            "jdx_resolve", args("Generics", "limit" to 10),
            RpcRequest(RpcCommand.RESOLVE, "Generics", mapOf("limit" to "10")),
            roots(),
        )
        result.isError shouldBe false
    }

    @Test
    fun `ls answers an exact package`() {
        val result = checkParity(
            "jdx_ls", args("dev.jdx.fixtures"),
            RpcRequest(RpcCommand.LS, "dev.jdx.fixtures"),
            roots(),
        )
        result.isError shouldBe false
    }

    @Test
    fun `tree forwards depth and counts`() {
        val result = checkParity(
            "jdx_tree", args("", "depth" to 3, "counts" to true),
            RpcRequest(RpcCommand.TREE, "", mapOf("depth" to "3", "counts" to "true")),
            roots(),
        )
        result.isError shouldBe false
    }

    @Test
    fun `usages forwards kind`() {
        checkParity(
            "jdx_usages", args("dev.jdx.fixtures.Generics#identity", "kind" to "call"),
            RpcRequest(RpcCommand.USAGES, "dev.jdx.fixtures.Generics#identity", mapOf("kind" to "call")),
            roots(),
        )
    }

    @Test
    fun `hierarchy forwards direct`() {
        checkParity(
            "jdx_hierarchy", args("dev.jdx.fixtures.Generics", "direct" to true),
            RpcRequest(RpcCommand.HIERARCHY, "dev.jdx.fixtures.Generics", mapOf("direct" to "true")),
            roots(),
        )
    }

    @Test
    fun `implementors dispatches downward`() {
        checkParity(
            "jdx_implementors", args("dev.jdx.fixtures.Generics"),
            RpcRequest(RpcCommand.IMPLEMENTORS, "dev.jdx.fixtures.Generics"),
            roots(),
        )
    }

    @Test
    fun `callers forwards depth`() {
        checkParity(
            "jdx_callers", args("dev.jdx.fixtures.Generics#identity", "depth" to 2),
            RpcRequest(RpcCommand.CALLERS, "dev.jdx.fixtures.Generics#identity", mapOf("depth" to "2")),
            roots(),
        )
    }

    @Test
    fun `callers forwards exact`() {
        checkParity(
            "jdx_callers", args("dev.jdx.fixtures.Generics#identity", "exact" to true),
            RpcRequest(RpcCommand.CALLERS, "dev.jdx.fixtures.Generics#identity", mapOf("exact" to "true")),
            roots(),
        )
    }

    @Test
    fun `calls forwards externalOnly`() {
        checkParity(
            "jdx_calls", args("dev.jdx.fixtures.Generics#identity", "externalOnly" to true),
            RpcRequest(RpcCommand.CALLS, "dev.jdx.fixtures.Generics#identity", mapOf("externalOnly" to "true")),
            roots(),
        )
    }

    @Test
    fun `samples forwards preferSources`() {
        checkParity(
            "jdx_samples", args("dev.jdx.fixtures.Generics#identity", "preferSources" to true),
            RpcRequest(RpcCommand.SAMPLES, "dev.jdx.fixtures.Generics#identity", mapOf("preferSources" to "true")),
            roots(),
        )
    }

    @Test
    fun `samples forwards maxLines`() {
        checkParity(
            "jdx_samples", args("dev.jdx.fixtures.Generics#identity", "maxLines" to 40),
            RpcRequest(RpcCommand.SAMPLES, "dev.jdx.fixtures.Generics#identity", mapOf("maxLines" to "40")),
            roots(),
        )
    }

    // -- transport commands ------------------------------------------------------------------

    @Test
    fun `version answers the build version`() {
        val result = session().callTool("jdx_version", buildJsonObject {})
        result.isError shouldBe false
        result.text shouldContain "\"command\":\"version\""
        result.text shouldContain "\"version\":\"test\""
    }

    @Test
    fun `health reports the edge-cache stats`() {
        // Issue #236: indexedArtifacts / indexedBytes are the opt-in edge cache's size.
        val result = session(stats = EdgeCacheStats(entries = 5, bytes = 9000, stale = 3)).callTool("jdx_health", buildJsonObject {})
        val health = envelopeOf(result.text)["result"]?.jsonObject
        (health?.get("indexedArtifacts")?.jsonPrimitive?.content) shouldBe "5"
        (health?.get("indexedBytes")?.jsonPrimitive?.content) shouldBe "9000"
        (health?.get("indexedStale")?.jsonPrimitive?.content) shouldBe "3"
        (health?.get("indexMode")?.jsonPrimitive?.content) shouldBe "live-roots-first"
    }

    @Test
    fun `mappings answers from the named file without a workspace`(@TempDir temp: Path) {
        // Issue #227: like jdx_diff, jdx_mappings reads its own input, so a missing
        // workspace is not error code 4.
        val file = temp.resolve("mappings.tiny")
        Files.writeString(file, "tiny\t2\t0\tofficial\tnamed\nc\ta\tcom/x/Foo\n")
        val result = session(workspace = "no-such-workspace").callTool(
            "jdx_mappings",
            buildJsonObject {
                put("query", "Foo")
                put("mappings", file.toString())
            },
        )
        result.isError shouldBe false
        result.text shouldBe JdxService.dispatch(
            RpcRequest(RpcCommand.MAPPINGS, "Foo", mapOf("mappings" to file.toString())),
            JdxService.RootsSpec(),
        ).toJson("mappings")
        result.text shouldContain "\"command\":\"mappings\""
        val missing = session(workspace = "no-such-workspace").callTool(
            "jdx_mappings",
            buildJsonObject { put("query", "Foo") },
        )
        missing.isError shouldBe true
        missing.text shouldContain "\"code\":3"
    }

    @Test
    fun `since answers from the JDK without a workspace`() {
        // Issue #310: jdx_since reads the server JDK's ct.sym, so a missing workspace is not code 4.
        val result = session(workspace = "no-such-workspace").callTool(
            "jdx_since",
            buildJsonObject { put("query", "java.lang.String#isBlank") },
        )
        result.isError shouldBe false
        result.text shouldBe JdxService.dispatch(
            RpcRequest(RpcCommand.SINCE, "java.lang.String#isBlank"),
            JdxService.RootsSpec(),
        ).toJson("since")
        result.text shouldContain "\"since\":11"
        val unknown = session(workspace = "no-such-workspace").callTool(
            "jdx_since",
            buildJsonObject { put("query", "java.lang.NoSuchTypeAnywhere") },
        )
        unknown.isError shouldBe true
        unknown.text shouldContain "\"code\":1"
    }

    @Test
    fun `health reports workspace and query count`() {
        val session = session()
        session.callTool("jdx_version", buildJsonObject {})
        val result = session.callTool("jdx_health", buildJsonObject {})
        result.isError shouldBe false
        val envelope = envelopeOf(result.text)
        envelope["command"]?.jsonPrimitive?.content shouldBe "health"
        val health = envelope["result"]?.jsonObject
        (health?.get("workspace")?.jsonPrimitive?.content) shouldBe "fx"
        (health?.get("appVersion")?.jsonPrimitive?.content) shouldBe "test"
        (health?.get("indexedArtifacts")?.jsonPrimitive?.content) shouldBe "0"
        (health?.get("indexedBytes")?.jsonPrimitive?.content) shouldBe "0"
        // Issue #4: bare 0 is labeled so health is not mistaken for an empty daemon.
        (health?.get("indexMode")?.jsonPrimitive?.content) shouldBe "live-roots-first"
        // Two calls so far on this session: version + this health.
        (health?.get("queryCount")?.jsonPrimitive?.content) shouldBe "2"
    }

    @Test
    fun `doctor refuses honestly`() {
        val result = session().callTool("jdx_doctor", buildJsonObject {})
        result.isError shouldBe true
        result.text shouldContain "\"code\":6"
        result.text shouldContain "run `jdx doctor`"
    }

    // -- roots and errors ----------------------------------------------------------------------

    @Test
    fun `a missing workspace fails exit 4 naming the fix`() {
        val result = session("nope").callTool("jdx_show", args("dev.jdx.fixtures.Generics"))
        result.isError shouldBe true
        result.text shouldContain "\"code\":4"
        result.text shouldContain "no such workspace 'nope'"
    }

    @Test
    fun `jars answer without a stored workspace and match dispatch`() {
        val jar = FixtureJars.binaryJar().absolutePath
        val query = "dev.jdx.fixtures.Generics"
        val result = session("nope").callTool(
            "jdx_show",
            buildJsonObject {
                put("query", query)
                put("jars", jar)
            },
        )
        val roots = JdxService.RootsSpec(jarSpecs = listOf(jar), includeJdk = true)
        val expected = JdxService.dispatch(RpcRequest(RpcCommand.SHOW, query), roots).toJson("show")
        result.text shouldBe expected
        result.isError shouldBe false
    }

    @Test
    fun `an array of jars is accepted`() {
        val jar = FixtureJars.binaryJar().absolutePath
        val result = session("nope").callTool(
            "jdx_show",
            buildJsonObject {
                put("query", "dev.jdx.fixtures.Generics")
                put("jars", buildJsonArray { add(jar) })
            },
        )
        result.isError shouldBe false
        result.text shouldContain "\"command\":\"show\""
    }

    @Test
    fun `a workspace named on the call is required even when jars are passed`() {
        val result = session().callTool(
            "jdx_show",
            buildJsonObject {
                put("query", "dev.jdx.fixtures.Generics")
                put("workspace", "nope")
                put("jars", FixtureJars.binaryJar().absolutePath)
            },
        )
        result.isError shouldBe true
        result.text shouldContain "\"code\":4"
        result.text shouldContain "no such workspace 'nope'"
        result.text shouldContain "jdx ws create"
    }

    @Test
    fun `a malformed coord is exit 3 and an uncached coord is exit 5 without fetching`() {
        val malformed = session().callTool(
            "jdx_show",
            args("dev.jdx.fixtures.Generics", "coord" to "not-a-coordinate"),
        )
        malformed.isError shouldBe true
        malformed.text shouldContain "\"code\":3"
        malformed.text shouldContain "invalid Maven coordinate"

        val missing = session().callTool(
            "jdx_show",
            args("dev.jdx.fixtures.Generics", "coord" to "nope:nope:1.0"),
        )
        missing.isError shouldBe true
        missing.text shouldContain "\"code\":5"
        missing.text shouldContain "The daemon never fetches"
        missing.text shouldNotContain "Re-run with --fetch"
    }

    @Test
    fun `discover reads the project when the server workspace is missing`(@TempDir temp: Path) {
        val root = temp.resolve("proj")
        Files.createDirectories(root.resolve("build/classes/java/main"))
        Files.writeString(root.resolve("pom.xml"), "<project></project>\n")
        val result = session(
            workspace = "nope",
            workingDir = root,
            cache = temp.resolve("auto"),
            gradle = temp.resolve("no-gradle"),
            m2 = temp.resolve("no-m2"),
        ).callTool(
            "jdx_show",
            args("java.lang.Object", "discover" to true),
        )
        result.isError shouldBe false
        result.text shouldContain "PROJECT_DISCOVERY_FALLBACK"
        result.text shouldContain "\"command\":\"show\""
    }

    @Test
    fun `the server discover flag is the call default`(@TempDir temp: Path) {
        val empty = temp.resolve("empty").also { Files.createDirectories(it) }
        val result = session(
            workspace = "nope",
            discover = true,
            workingDir = empty,
            cache = temp.resolve("auto"),
            gradle = temp.resolve("no-gradle"),
            m2 = temp.resolve("no-m2"),
        ).callTool("jdx_show", args("java.lang.Object"))
        result.isError shouldBe true
        result.text shouldContain "\"code\":4"
        result.text shouldContain "jdx ws create"
        result.text shouldContain "found no Gradle or Maven project"
    }

    @Test
    fun `a stored workspace wins over discover`(@TempDir temp: Path) {
        val root = temp.resolve("proj")
        Files.createDirectories(root.resolve("build/classes/java/main"))
        Files.writeString(root.resolve("settings.gradle"), "rootProject.name = \"demo\"\n")
        val result = session(
            workspace = "fx",
            workingDir = root,
            cache = temp.resolve("auto"),
            gradle = temp.resolve("no-gradle"),
            m2 = temp.resolve("no-m2"),
        ).callTool(
            "jdx_show",
            args("dev.jdx.fixtures.Generics", "discover" to true),
        )
        result.isError shouldBe false
        result.text shouldContain "dev.jdx.fixtures.Generics"
        result.text shouldNotContain "PROJECT_DISCOVERY_FALLBACK"
    }

    @Test
    fun `discover must be a boolean`() {
        val result = session().callTool(
            "jdx_show",
            args("dev.jdx.fixtures.Generics", "discover" to "sometimes"),
        )
        result.isError shouldBe true
        result.text shouldContain "\"code\":3"
        result.text shouldContain "--discover"
    }

    @Test
    fun `the per-call workspace override wins over the server default`() {
        val result = session("nope").callTool(
            "jdx_show",
            buildJsonObject {
                put("query", "dev.jdx.fixtures.Generics")
                put("workspace", "fx")
            },
        )
        result.isError shouldBe false
        result.text shouldContain "\"command\":\"show\""
    }

    @Test
    fun `version and health answer without roots`() {
        session("nope").callTool("jdx_version", buildJsonObject {}).isError shouldBe false
        session("nope").callTool("jdx_health", buildJsonObject {}).isError shouldBe false
    }

    @Test
    fun `unknown tools and structured args are honest errors, never throws`() {
        val unknown = session().callTool("jdx_nope", buildJsonObject {})
        unknown.isError shouldBe true
        unknown.text shouldContain "\"code\":6"

        val hostile = session().callTool(
            "jdx_members",
            buildJsonObject {
                put("query", "dev.jdx.fixtures.Generics")
                put("kind", buildJsonObject { put("nested", "object") })
            },
        )
        hostile.isError shouldBe true
        hostile.text shouldContain "\"code\":3"
        hostile.text shouldContain "--kind"
    }

    @Test
    fun `usage errors ride the envelope with isError`() {
        val result = session().callTool(
            "jdx_members",
            args("dev.jdx.fixtures.Generics", "kind" to "bogus"),
        )
        result.isError shouldBe true
        result.text shouldContain "\"code\":3"
        result.text shouldContain "--kind 'bogus'"
    }

    // -- SDK registration ------------------------------------------------------------------------

    @Test
    fun `the SDK server exposes every tool`() {
        val server = buildMcpServer(session(), "test")
        try {
            server.tools.keys shouldBe ALL_MCP_TOOLS.map { it.toolName }.toSet()
            for (defined in ALL_MCP_TOOLS) {
                val registered = server.tools.getValue(defined.toolName).tool
                registered.description shouldBe defined.description
                registered.title shouldBe defined.title
                registered.annotations shouldBe defined.toolAnnotations()
            }
        } finally {
            kotlinx.coroutines.runBlocking { server.close() }
        }
    }

    // -- mappings (issue #24) ---------------------------------------------------------------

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
    fun `show with mappings answers a named type as the jar's own card plus a mapping object`(@TempDir dir: Path) {
        val file = tinyMappings(dir)
        val result = session().callTool("jdx_show", args("com.named.Box", "mappings" to file.toString()))
        result.isError shouldBe false
        val envelope = envelopeOf(result.text)
        envelope["ok"]?.jsonPrimitive?.booleanOrNull shouldBe true
        envelope["command"]?.jsonPrimitive?.content shouldBe "show"
        envelope.containsKey("mapping") shouldBe true
        result.text shouldContain "dev.jdx.fixtures.Generics"
        result.text shouldContain "com.named.Box"
        result.text shouldNotContain "\n"
        // The answer is the jar's own: the as-mapped request's bytes, plus the mapping key.
        val plain = JdxService.dispatch(RpcRequest(RpcCommand.SHOW, "dev.jdx.fixtures.Generics"), roots())
            .toJson("show")
        result.text shouldContain plain.dropLast(1)
    }

    @Test
    fun `members with mappings keeps the wire params`(@TempDir dir: Path) {
        val file = tinyMappings(dir)
        val result = session().callTool(
            "jdx_members",
            args("com.named.Box", "kind" to "method", "view" to "jvm", "mappings" to file.toString()),
        )
        result.isError shouldBe false
        val expected = JdxService.dispatch(
            RpcRequest(RpcCommand.MEMBERS, "dev.jdx.fixtures.Generics", mapOf("kind" to "method", "view" to "jvm")),
            roots(),
        ).toJson("members")
        result.text shouldContain expected.dropLast(1)
        envelopeOf(result.text).containsKey("mapping") shouldBe true
    }

    @Test
    fun `member tools with mappings translate a member ref`(@TempDir dir: Path) {
        val file = tinyMappings(dir)
        // Generics#identity has no call sites in the fixture jar, so usages and callers answer
        // exit 1 under either name (the as-typed failure stands); their translation is covered by
        // the CLI suite over the same MappedQuery. body and flow (issue #308) answer through the mapping.
        for (tool in listOf("jdx_usages", "jdx_callers")) {
            val result = session().callTool(tool, args("com.named.Box#wrap", "mappings" to file.toString()))
            result.isError shouldBe true
            envelopeOf(result.text)["error"]?.jsonObject?.get("code")?.jsonPrimitive?.content shouldBe "1"
        }
        for (tool in listOf("jdx_body", "jdx_flow")) {
            val query = if (tool == "jdx_body" || tool == "jdx_flow") "com.named.Box#wrap(java.lang.Object)" else "com.named.Box#wrap"
            val result = session().callTool(tool, args(query, "mappings" to file.toString()))
            (tool + " " + result.text) shouldContain "\"ok\":true"
            result.isError shouldBe false
            val mapping = envelopeOf(result.text)["mapping"]?.jsonObject
            (mapping != null) shouldBe true
            mapping.toString() shouldContain "identity"
        }
    }

    @Test
    fun `a ref the jar answers as typed carries no mapping`(@TempDir dir: Path) {
        val file = tinyMappings(dir)
        val query = "dev.jdx.fixtures.Generics"
        val result = checkParity(
            "jdx_show", args(query, "mappings" to file.toString()), RpcRequest(RpcCommand.SHOW, query), roots(),
        )
        envelopeOf(result.text).containsKey("mapping") shouldBe false
    }

    @Test
    fun `a missing mappings file fails before any query`() {
        val result = session().callTool(
            "jdx_show", args("com.named.Box", "mappings" to "/nonexistent/jdx-missing.tiny"),
        )
        result.isError shouldBe true
        envelopeOf(result.text)["ok"]?.jsonPrimitive?.booleanOrNull shouldBe false
    }

    @Test
    fun `printNamespace prints the answer in the mapped namespace (issue 286)`(@TempDir dir: Path) {
        val file = tinyMappings(dir)
        val ok = session().callTool(
            "jdx_members",
            args("dev.jdx.fixtures.Generics", "mappings" to file.toString(), "printNamespace" to "named"),
        )
        ok.isError shouldBe false
        ok.text shouldContain "com.named.Box#wrap(java.lang.Object)"
        envelopeOf(ok.text).containsKey("names") shouldBe true
        val alone = session().callTool("jdx_members", args("dev.jdx.fixtures.Generics", "printNamespace" to "named"))
        alone.isError shouldBe true
        envelopeOf(alone.text)["error"]?.jsonObject?.get("code")?.jsonPrimitive?.content shouldBe "3"
    }

    @Test
    fun `tools without mappings ignore the argument`() {
        val query = "Generics"
        checkParity(
            "jdx_search", args(query, "mappings" to "/nonexistent/jdx-missing.tiny"),
            RpcRequest(RpcCommand.SEARCH, query), roots(),
        ).isError shouldBe false
    }

    @Test
    fun `outline, samples, annotated and resolve take mappings (issue 287)`(@TempDir dir: Path) {
        val file = tinyMappings(dir)
        for (tool in listOf("jdx_outline", "jdx_resolve", "jdx_annotated", "jdx_samples")) {
            val query = if (tool == "jdx_samples") "com.named.Box#wrap(java.lang.Object)" else "com.named.Box"
            val result = session().callTool(tool, args(query, "mappings" to file.toString()))
            val envelope = envelopeOf(result.text)
            if (tool == "jdx_outline" || tool == "jdx_resolve") {
                (tool + " " + result.text) shouldContain "\"ok\":true"
                envelope.containsKey("mapping") shouldBe true
            } else {
                // Generics is no annotation and identity has no call sites in the fixture jar:
                // the translated target resolves with an empty answer, kept under the mapping (#294).
                (tool + " " + result.text) shouldContain "dev.jdx.fixtures.Generics"
            }
        }
    }
}

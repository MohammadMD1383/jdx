package dev.jdx.index.service

import dev.jdx.core.model.WarningCode
import dev.jdx.core.render.TokenBudget
import dev.jdx.core.render.WarningLines
import dev.jdx.core.rpc.RpcCommand
import dev.jdx.core.rpc.RpcRequest
import dev.jdx.index.artifact.ArtifactTestJars
import dev.jdx.index.maven.MavenResolver
import dev.jdx.index.service.JdxService.BodyOptions
import dev.jdx.index.service.JdxService.CallOptions
import dev.jdx.index.service.JdxService.DocOptions
import dev.jdx.index.service.JdxService.HierarchyOptions
import dev.jdx.index.service.JdxService.LiteralOptions
import dev.jdx.index.service.JdxService.MemberFilters
import dev.jdx.index.service.JdxService.MemberView
import dev.jdx.index.service.JdxService.RootsSpec
import dev.jdx.index.service.JdxService.SampleOptions
import dev.jdx.index.service.JdxService.SearchKindFilter
import dev.jdx.index.service.JdxService.SearchOptions
import dev.jdx.index.service.JdxService.ServiceOptions
import dev.jdx.index.service.JdxService.ServiceOutcome
import dev.jdx.index.service.JdxService.SignatureOptions
import dev.jdx.index.service.JdxService.SourceOptions
import dev.jdx.index.service.JdxService.UsageOptions
import dev.jdx.index.workspace.InMemoryWorkspaceStore
import dev.jdx.index.workspace.WorkspaceDefinition
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.property.Arb
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.map
import io.kotest.property.arbitrary.of
import io.kotest.property.arbitrary.pair
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/**
 * Tier 2: the daemon's query dispatch (T-082) over real artifacts — the fixture
 * corpus jar plus crafted case jars whose every edge is placed by hand.
 *
 * The acceptance is byte parity: every [RpcCommand] dispatched through
 * [JdxService.dispatch] returns the same bytes as the in-process service call
 * with the equivalent options, so warm daemon answers are byte-identical to
 * cold one-shot ones (D-056 §1). Param errors read as exit-3 envelopes naming
 * the param. The generating family is the hostile-params property: dispatch is
 * total, so hostile input reads as an exit-coded envelope on one line, never a
 * throw.
 */
@Tag("tier2")
class RpcDispatchTest {

    private val tempDir: java.nio.file.Path = Files.createTempDirectory("rpc-dispatch-test")

    private fun fixtureRoots(): RootsSpec = RootsSpec(
        jarSpecs = listOf(
            ArtifactTestJars.binaryJar().absolutePath,
            buildCallsCaseJar(tempDir).toString(),
            buildUsagesCaseJar(tempDir).toString(),
            buildHierarchyCaseJar(tempDir).toString(),
            buildSamplesCaseJar(tempDir).toString(),
        ),
        includeJdk = false,
    )

    private fun viaWire(request: RpcRequest, roots: RootsSpec = fixtureRoots()): String =
        JdxService.dispatch(request, roots).toJson(request.command.wire)

    private fun req(command: RpcCommand, query: String = "", vararg params: Pair<String, String>): RpcRequest =
        RpcRequest(command, query, params.toMap())

    // -- parity: one representative request per read command --------------------------

    @Test
    fun `show dispatches to the class card`() {
        val query = "dev.jdx.fixtures.Generics"
        viaWire(req(RpcCommand.SHOW, query)) shouldBe JdxService.show(query, fixtureRoots()).toJson("show")
    }

    @Test
    fun `members dispatches with filters`() {
        val query = "dev.jdx.fixtures.Generics"
        val request = req(
            RpcCommand.MEMBERS, query,
            "kind" to "method", "limit" to "5", "view" to "jvm",
        )
        val direct = JdxService.members(
            query, fixtureRoots(),
            MemberFilters(kind = JdxService.KindFilter.METHOD, view = MemberView.JVM),
            declaredOnly = false, includeSynthetic = false, maxMembers = 5,
        )
        viaWire(request) shouldBe direct.toJson("members")
        direct.exitCode shouldBe 0
    }

    @Test
    fun `outline dispatches declared-only`() {
        val query = "dev.jdx.fixtures.Generics"
        val request = req(RpcCommand.OUTLINE, query, "access" to "public", "sort" to "name")
        val direct = JdxService.outline(
            query, fixtureRoots(),
            MemberFilters(
                access = setOf(dev.jdx.core.model.Visibility.PUBLIC),
                sort = dev.jdx.core.render.MemberSort.NAME,
            ),
            includeSynthetic = false, maxMembers = 50,
        )
        viaWire(request) shouldBe direct.toJson("outline")
        direct.exitCode shouldBe 0
    }

    @Test
    fun `body dispatches with presentation options`() {
        val query = "dev.jdx.fixtures.Generics#identity(java.lang.Object)"
        val request = req(RpcCommand.BODY, query, "maxLines" to "50", "withSignature" to "true")
        val direct = JdxService.body(
            query, fixtureRoots(), BodyOptions(maxLines = 50, withSignature = true),
        )
        viaWire(request) shouldBe direct.toJson("body")
        direct.exitCode shouldBe 0
    }

    @Test
    fun `source dispatches with a lines window`() {
        val query = "dev.jdx.fixtures.Generics"
        val request = req(RpcCommand.SOURCE, query, "lines" to "1:10", "lineNumbers" to "true")
        val direct = JdxService.source(
            query, fixtureRoots(), SourceOptions(lines = 1 to 10, lineNumbers = true),
        )
        viaWire(request) shouldBe direct.toJson("source")
    }

    @Test
    fun `signature dispatches with view`() {
        val query = "dev.jdx.fixtures.Generics#identity"
        val request = req(RpcCommand.SIGNATURE, query, "view" to "jvm", "limit" to "10")
        val direct = JdxService.signature(
            query, fixtureRoots(), SignatureOptions(maxSignatures = 10, view = MemberView.JVM),
        )
        viaWire(request) shouldBe direct.toJson("signature")
        direct.exitCode shouldBe 0
    }

    @Test
    fun `doc dispatches with raw`() {
        val query = "dev.jdx.fixtures.Generics"
        val request = req(RpcCommand.DOC, query, "raw" to "true")
        val direct = JdxService.doc(query, fixtureRoots(), DocOptions(raw = true))
        viaWire(request) shouldBe direct.toJson("doc")
    }

    @Test
    fun `search dispatches with kind`() {
        val request = req(RpcCommand.SEARCH, "*Generic*", "kind" to "class")
        val direct = JdxService.search("*Generic*", fixtureRoots(), SearchOptions(kind = SearchKindFilter.CLASS))
        viaWire(request) shouldBe direct.toJson("search")
        direct.exitCode shouldBe 0
    }

    @Test
    fun `resolve dispatches with limit`() {
        val request = req(RpcCommand.RESOLVE, "Generics", "limit" to "10")
        val direct = JdxService.resolve("Generics", fixtureRoots(), 10)
        viaWire(request) shouldBe direct.toJson("resolve")
        direct.exitCode shouldBe 0
    }

    @Test
    fun `ls dispatches an exact package`() {
        val request = req(RpcCommand.LS, "dev.jdx.fixtures")
        val direct = JdxService.ls("dev.jdx.fixtures", fixtureRoots(), 50)
        viaWire(request) shouldBe direct.toJson("ls")
        direct.exitCode shouldBe 0
    }

    @Test
    fun `tree dispatches with depth and counts`() {
        val request = req(RpcCommand.TREE, "", "depth" to "3", "counts" to "true")
        val direct = JdxService.tree(null, fixtureRoots(), depth = 3, withCounts = true, limit = 50)
        viaWire(request) shouldBe direct.toJson("tree")
        direct.exitCode shouldBe 0
    }

    @Test
    fun `usages dispatches with kind`() {
        val request = req(RpcCommand.USAGES, "u.Lib#greet", "kind" to "call")
        val direct = JdxService.usages("u.Lib#greet", fixtureRoots(), UsageOptions(kind = JdxService.UsageKindFilter.CALL))
        viaWire(request) shouldBe direct.toJson("usages")
        direct.exitCode shouldBe 0
    }

    @Test
    fun `usages dispatches where predicates for annotation kind`() {
        val request = req(
            RpcCommand.USAGES,
            "u.Mark",
            "kind" to "annotation",
            "where" to "level=1",
        )
        val direct = JdxService.usages(
            "u.Mark",
            fixtureRoots(),
            UsageOptions(
                kind = JdxService.UsageKindFilter.ANNOTATION,
                where = listOf(dev.jdx.core.model.AnnotationWhere("level", "1")),
            ),
        )
        viaWire(request) shouldBe direct.toJson("usages")
        direct.exitCode shouldBe 0
        direct.renderText(false) shouldContain "u.Factory"
        direct.renderText(false) shouldContain "@u.Mark(level=1)"
        direct.renderText(false) shouldNotContain "u.Other#work()"
    }

    @Test
    fun `annotated dispatches with where predicates`() {
        val request = req(
            RpcCommand.ANNOTATED,
            "u.Mark",
            "where" to "level=1",
        )
        val direct = JdxService.annotated(
            "u.Mark",
            fixtureRoots(),
            JdxService.AnnotatedOptions(
                where = listOf(dev.jdx.core.model.AnnotationWhere("level", "1")),
            ),
        )
        viaWire(request) shouldBe direct.toJson("annotated")
        direct.exitCode shouldBe 0
        direct.renderText(false) shouldContain "@u.Mark(level=1)"
    }

    @Test
    fun `hierarchy dispatches both directions`() {
        val request = req(RpcCommand.HIERARCHY, "h.Middle", "direct" to "true")
        val direct = JdxService.hierarchy(
            "h.Middle", fixtureRoots(),
            HierarchyOptions(up = true, down = true, directOnly = true, depth = Int.MAX_VALUE, limit = 50),
        )
        viaWire(request) shouldBe direct.toJson("hierarchy")
        direct.exitCode shouldBe 0
    }

    @Test
    fun `implementors dispatches downward only`() {
        val request = req(RpcCommand.IMPLEMENTORS, "h.Iface")
        val direct = JdxService.hierarchy(
            "h.Iface", fixtureRoots(),
            HierarchyOptions(up = false, down = true, depth = Int.MAX_VALUE, limit = 50),
        )
        viaWire(request) shouldBe direct.toJson("implementors")
        direct.exitCode shouldBe 0
    }

    @Test
    fun `callers dispatches with depth`() {
        val query = "c.Lib#greet(java.lang.String)"
        val request = req(RpcCommand.CALLERS, query, "depth" to "2")
        val direct = JdxService.callers(query, fixtureRoots(), CallOptions(depth = 2))
        viaWire(request) shouldBe direct.toJson("callers")
        direct.exitCode shouldBe 0
    }

    @Test
    fun `callers dispatches with exact`() {
        val query = "c.Lib#greet(java.lang.String)"
        val request = req(RpcCommand.CALLERS, query, "exact" to "true")
        val direct = JdxService.callers(query, fixtureRoots(), CallOptions(exact = true))
        viaWire(request) shouldBe direct.toJson("callers")
        direct.exitCode shouldBe 0
    }

    @Test
    fun `calls dispatches with external-only`() {
        val query = "c.App#run()"
        val request = req(RpcCommand.CALLS, query, "externalOnly" to "true")
        val direct = JdxService.calls(query, fixtureRoots(), CallOptions(externalOnly = true))
        viaWire(request) shouldBe direct.toJson("calls")
    }

    @Test
    fun `samples dispatches with prefer-sources`() {
        val query = "s.Lib#greet"
        val request = req(RpcCommand.SAMPLES, query, "preferSources" to "true")
        val direct = JdxService.samples(query, fixtureRoots(), SampleOptions(preferSources = true))
        viaWire(request) shouldBe direct.toJson("samples")
        direct.exitCode shouldBe 0
    }

    @Test
    fun `samples dispatches with maxLines`() {
        val query = "s.Lib#greet"
        val request = req(RpcCommand.SAMPLES, query, "maxLines" to "2")
        val direct = JdxService.samples(query, fixtureRoots(), SampleOptions(maxLines = 2))
        viaWire(request) shouldBe direct.toJson("samples")
        direct.exitCode shouldBe 0
        viaWire(req(RpcCommand.SAMPLES, query, "maxLines" to "-1")) shouldContain "--max-lines must be >= 0"
    }

    @Test
    fun `literals dispatches with ignore-case and limit`() {
        val query = "dev.jdx"
        val request = req(
            RpcCommand.LITERALS, query,
            "ignoreCase" to "true", "limit" to "5",
        )
        val direct = JdxService.literals(
            query, fixtureRoots(),
            LiteralOptions(ignoreCase = true, limit = 5),
        )
        viaWire(request) shouldBe direct.toJson("literals")
        viaWire(req(RpcCommand.LITERALS, "", "limit" to "5")) shouldContain "non-empty text pattern"
        viaWire(req(RpcCommand.LITERALS, query, "limit" to "-1")) shouldContain "--limit must be >= 0"
    }

    @Test
    fun `services dispatches with empty query and limit`() {
        val request = req(RpcCommand.SERVICES, "", "limit" to "5")
        val direct = JdxService.services(null, fixtureRoots(), ServiceOptions(limit = 5))
        viaWire(request) shouldBe direct.toJson("services")
        viaWire(req(RpcCommand.SERVICES, "x", "limit" to "-1")) shouldContain "--limit must be >= 0"
        viaWire(req(RpcCommand.SERVICES, "", "regex" to "true")) shouldContain "--regex needs a non-empty pattern"
    }

    @Test
    fun `modules dispatches usage errors and empty query`() {
        viaWire(req(RpcCommand.MODULES, "x", "limit" to "-1")) shouldContain "--limit must be >= 0"
        viaWire(req(RpcCommand.MODULES, "", "regex" to "true")) shouldContain "--regex needs a non-empty pattern"
        // Fixture jars ship no module-info; an empty query is a valid miss (exit 1).
        viaWire(req(RpcCommand.MODULES, "", "limit" to "5")) shouldContain "\"code\":1"
        viaWire(req(RpcCommand.MANIFEST, "x", "limit" to "-1")) shouldContain "--limit must be >= 0"
        viaWire(req(RpcCommand.MANIFEST, "", "regex" to "true")) shouldContain "--regex needs a non-empty pattern"
        // Fixture jars typically lack JarEntry sections; entries=true still dispatches cleanly.
        viaWire(req(RpcCommand.MANIFEST, "", "entries" to "true", "limit" to "5")) shouldContain "\"code\":1"
        viaWire(req(RpcCommand.RESOURCES, "x", "limit" to "-1")) shouldContain "--limit must be >= 0"
        viaWire(req(RpcCommand.RESOURCES, "", "cat" to "true")) shouldContain "--cat needs a non-empty pattern"
        viaWire(req(RpcCommand.RESOURCES, "x", "check" to "true", "cat" to "true")) shouldContain
            "--check and --cat cannot be combined"
        viaWire(req(RpcCommand.RESOURCES, "x", "cat" to "true", "maxLines" to "-1")) shouldContain
            "--max-lines must be >= 0"
    }

    // -- param errors: exit 3 naming the param -----------------------------------------

    @Test
    fun `unknown enum values are usage errors`() {
        viaWire(req(RpcCommand.MEMBERS, "dev.jdx.fixtures.Generics", "kind" to "bogus")) shouldContain "\"code\":3"
        viaWire(req(RpcCommand.MEMBERS, "dev.jdx.fixtures.Generics", "kind" to "bogus")) shouldContain "--kind 'bogus'"
        viaWire(req(RpcCommand.MEMBERS, "dev.jdx.fixtures.Generics", "access" to "bogus")) shouldContain "--access 'bogus'"
        viaWire(req(RpcCommand.MEMBERS, "dev.jdx.fixtures.Generics", "sort" to "bogus")) shouldContain "--sort 'bogus'"
        viaWire(req(RpcCommand.MEMBERS, "dev.jdx.fixtures.Generics", "view" to "bogus")) shouldContain "--view 'bogus'"
        viaWire(req(RpcCommand.SEARCH, "x", "kind" to "bogus")) shouldContain "--kind 'bogus'"
        viaWire(req(RpcCommand.USAGES, "u.Lib", "kind" to "bogus")) shouldContain "--kind 'bogus'"
        viaWire(req(RpcCommand.BODY, "dev.jdx.fixtures.Generics#identity", "engine" to "bogus")) shouldContain "--engine bogus"
        viaWire(req(RpcCommand.BODY, "dev.jdx.fixtures.Generics#identity", "kotlinMode" to "bogus")) shouldContain
            "--kotlin-mode 'bogus'"
    }

    @Test
    fun `unparseable integers are usage errors`() {
        val line = viaWire(req(RpcCommand.MEMBERS, "dev.jdx.fixtures.Generics", "limit" to "many"))
        line shouldContain "\"code\":3"
        line shouldContain "--limit"
        viaWire(req(RpcCommand.TREE, "", "depth" to "deep")) shouldContain "--depth"
    }

    @Test
    fun `mutually exclusive flags are usage errors`() {
        viaWire(
            req(RpcCommand.MEMBERS, "dev.jdx.fixtures.Generics", "static" to "true", "instance" to "true"),
        ) shouldContain "--static and --instance are mutually exclusive"
        viaWire(
            req(RpcCommand.DOC, "dev.jdx.fixtures.Generics", "inherited" to "true", "no-inherited" to "true"),
        ) shouldContain "--inherited and --no-inherited are mutually exclusive"
    }

    @Test
    fun `bad grep and lines windows are usage errors`() {
        viaWire(req(RpcCommand.MEMBERS, "dev.jdx.fixtures.Generics", "grep" to "([")) shouldContain "--grep"
        viaWire(req(RpcCommand.SOURCE, "dev.jdx.fixtures.Generics", "lines" to "5:2")) shouldContain "--lines"
        viaWire(req(RpcCommand.SOURCE, "dev.jdx.fixtures.Generics", "lines" to "abc")) shouldContain "--lines"
    }

    @Test
    fun `service-level validation still applies through dispatch`() {
        // Negative limits bypass no parsing rule: the service owns the range check (exit 3).
        viaWire(req(RpcCommand.MEMBERS, "dev.jdx.fixtures.Generics", "limit" to "-1")) shouldContain "\"code\":3"
        viaWire(req(RpcCommand.CALLERS, "c.Lib#greet", "depth" to "0")) shouldContain "\"code\":3"
    }

    @Test
    fun `transport-level commands refuse through dispatch`() {
        for (command in listOf(RpcCommand.VERSION, RpcCommand.DOCTOR, RpcCommand.HEALTH)) {
            val line = viaWire(req(command))
            line shouldContain "\"code\":3"
            line shouldContain "daemon transport"
        }
    }

    // -- warm text (T-086): server-rendered "text" field -----------------------------

    private fun warmJson(request: RpcRequest, roots: RootsSpec = fixtureRoots()): String =
        JdxService.dispatchJson(request, roots)

    @Test
    fun `dispatchJson without warmText is byte-identical to toJson`() {
        val requests = listOf(
            req(RpcCommand.SHOW, "dev.jdx.fixtures.Generics"),
            req(RpcCommand.MEMBERS, "dev.jdx.fixtures.Generics", "kind" to "method", "limit" to "5"),
            req(RpcCommand.BODY, "dev.jdx.fixtures.Generics#identity(java.lang.Object)"),
            req(RpcCommand.SHOW, "no.such.Type"),
        )
        for (request in requests) {
            warmJson(request) shouldBe JdxService.dispatch(request, fixtureRoots()).toJson(request.command.wire)
        }
    }

    @Test
    fun `dispatchJson with warmText carries the plain answer without warning lines`() {
        val query = "dev.jdx.fixtures.Generics"
        val request = req(RpcCommand.SHOW, query, "warmText" to "true")
        val outcome = JdxService.dispatch(req(RpcCommand.SHOW, query), fixtureRoots())
        val line = warmJson(request)
        // Issue #86: warm `"text"` matches cold stdout (warnings peeled).
        val answer = WarningLines.answerOnly(outcome.renderText(false))
        line shouldContain "\"text\":" + quoteForTest(answer)
        line shouldContain "\"command\":\"show\""
        // The JSON result stays intact beside the text — full warnings still
        // live in the envelope array.
        line shouldContain "\"ok\":true"
        line shouldContain "\"warnings\":"
    }

    @Test
    fun `dispatchJson warmBrief and warmMaxLines shape only the text`() {
        val query = "dev.jdx.fixtures.Generics"
        val full = JdxService.members(query, fixtureRoots())
        val brief = req(RpcCommand.MEMBERS, query, "warmText" to "true", "warmBrief" to "true")
        val briefAnswer = WarningLines.answerOnly(full.renderBriefText(false))
        warmJson(brief) shouldContain "\"text\":" + quoteForTest(briefAnswer)
        val capped = req(RpcCommand.MEMBERS, query, "warmText" to "true", "warmMaxLines" to "2")
        val cappedText = TokenBudget.capLines(WarningLines.answerOnly(full.renderText(false)), 2)
        warmJson(capped) shouldContain "\"text\":" + quoteForTest(cappedText)
        // The JSON half is untouched by presentation params.
        warmJson(capped) shouldContain "\"ok\":true"
        // Hostile presentation params degrade to the plain answer, never a throw.
        val plainAnswer = WarningLines.answerOnly(full.renderText(false))
        val hostile = req(RpcCommand.MEMBERS, query, "warmText" to "true", "warmMaxLines" to "many")
        warmJson(hostile) shouldContain "\"text\":" + quoteForTest(plainAnswer)
        val negative = req(RpcCommand.MEMBERS, query, "warmText" to "true", "warmMaxLines" to "-1")
        warmJson(negative) shouldContain "\"text\":" + quoteForTest(plainAnswer)
    }

    @Test
    fun `dispatchJson warmText on a failure carries the error text`() {
        val request = req(RpcCommand.SHOW, "no.such.Type", "warmText" to "true")
        val outcome = JdxService.dispatch(req(RpcCommand.SHOW, "no.such.Type"), fixtureRoots())
        (outcome is ServiceOutcome.Failure) shouldBe true
        val line = warmJson(request)
        line shouldContain "\"ok\":false"
        line shouldContain "\"text\":" + quoteForTest(WarningLines.answerOnly(outcome.renderText(false)))
    }

    private fun quoteForTest(text: String): String = buildString {
        append('"')
        for (char in text) {
            when (char) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (char < ' ') append("\\u%04x".format(char.code)) else append(char)
            }
        }
        append('"')
    }

    // -- roots --------------------------------------------------------------------------

    @Test
    fun `daemonRoots resolves a stored workspace`() {
        val store = InMemoryWorkspaceStore()
        val jar = ArtifactTestJars.binaryJar().absolutePath
        store.save(WorkspaceDefinition(name = "fx", jars = listOf(jar), includeJdk = false))
        when (val resolved = JdxService.daemonRoots("fx", "dev.jdx.fixtures.Generics", store)) {
            is DaemonRoots.Ready -> {
                resolved.roots.jarSpecs shouldBe listOf(jar)
                resolved.roots.includeJdk shouldBe false
            }
            is DaemonRoots.Failed -> throw AssertionError("expected Ready, got $resolved")
        }
    }

    @Test
    fun `daemonRoots on a missing workspace fails exit 4`() {
        val outcome = JdxService.daemonRoots("nope", "q", InMemoryWorkspaceStore())
        (outcome is DaemonRoots.Failed) shouldBe true
        val line = (outcome as DaemonRoots.Failed).outcome.toJson("show")
        line shouldContain "\"code\":4"
        line shouldContain "no such workspace 'nope'"
    }

    @Test
    fun `daemonRoots on an unresolvable stored coordinate fails exit 5`() {
        val store = InMemoryWorkspaceStore()
        store.save(WorkspaceDefinition(name = "fx", jars = emptyList(), coords = listOf("nope:nope:1.0")))
        val outcome = JdxService.daemonRoots("fx", "q", store)
        (outcome is DaemonRoots.Failed) shouldBe true
        val failed = outcome as DaemonRoots.Failed
        val text = failed.outcome.renderText(false)
        val json = failed.outcome.toJson("show")
        // Issue #18: warm exit 5 must name the daemon-never-fetches cause and the
        // cold --fetch priming fix — not the cold "Re-run with --fetch" hint.
        text shouldBe
            "artifact read error: Maven coordinate 'nope:nope:1.0' is not in the local " +
            "caches. The daemon never fetches; run once cold with --fetch to populate " +
            "~/.gradle/caches or ~/.m2, or use explicit --jars"
        json shouldContain "\"code\":5"
        json shouldContain "The daemon never fetches"
        json shouldContain "run once cold with --fetch"
        json shouldNotContain "Re-run with --fetch"
    }

    @Test
    fun `daemonCoordReadError keeps non-fetch failures verbatim`() {
        val failed = MavenResolver.ResolveAllOutcome.Failed(
            message = "cannot resolve Maven coordinate 'x:y:1': boom",
            fetchHint = false,
            coordinateText = "x:y:1",
        )
        daemonCoordReadError(failed) shouldBe
            "artifact read error: cannot resolve Maven coordinate 'x:y:1': boom"
    }

    @Test
    fun `daemonCoordReadError names cold priming when fetch was the only missing piece`() {
        val failed = MavenResolver.ResolveAllOutcome.Failed(
            message = "Maven coordinate 'a:b:1' is not in the local caches (…). Re-run with --fetch …",
            fetchHint = true,
            coordinateText = "a:b:1",
        )
        val line = daemonCoordReadError(failed)
        line shouldContain "The daemon never fetches"
        line shouldContain "a:b:1"
        line shouldContain "run once cold with --fetch"
        line shouldNotContain "Re-run with --fetch"
    }

    // -- explicit roots (issue #20): MCP jars / coord / discover, daemon stays fetch-free ----

    @Test
    fun `empty explicit roots match the workspace-only resolution`() {
        val store = InMemoryWorkspaceStore()
        val jar = ArtifactTestJars.binaryJar().absolutePath
        store.save(WorkspaceDefinition(name = "fx", jars = listOf(jar), includeJdk = false))
        val plain = JdxService.daemonRoots("fx", "q", store)
        val overlaid = JdxService.daemonRoots("fx", "q", store, explicit = ExplicitRoots())
        overlaid shouldBe plain
        val missing = JdxService.daemonRoots("nope", "q", store)
        val missingOverlaid = JdxService.daemonRoots("nope", "q", store, explicit = ExplicitRoots())
        (missing as DaemonRoots.Failed).outcome.toJson("show") shouldBe
            (missingOverlaid as DaemonRoots.Failed).outcome.toJson("show")
    }

    @Test
    fun `explicit jars merge in front of a stored workspace and do not fetch`() {
        val store = InMemoryWorkspaceStore()
        store.save(WorkspaceDefinition(name = "fx", jars = listOf("ws.jar"), includeJdk = false))
        when (
            val resolved = JdxService.daemonRoots(
                "fx",
                "q",
                store,
                explicit = ExplicitRoots(jars = listOf(" extra.jar ", "", "other.jar")),
            )
        ) {
            is DaemonRoots.Ready -> {
                resolved.roots.jarSpecs shouldBe listOf("extra.jar", "other.jar", "ws.jar")
                resolved.roots.includeJdk shouldBe false
                resolved.roots.allowFetch shouldBe false
            }
            is DaemonRoots.Failed -> throw AssertionError("expected Ready, got $resolved")
        }
    }

    @Test
    fun `explicit jars answer when the workspace is missing and the call did not name one`() {
        val store = InMemoryWorkspaceStore()
        when (
            val resolved = JdxService.daemonRoots(
                "default",
                "q",
                store,
                explicit = ExplicitRoots(jars = listOf("only.jar"), allowMissingWorkspace = true),
            )
        ) {
            is DaemonRoots.Ready -> {
                resolved.roots.jarSpecs shouldBe listOf("only.jar")
                resolved.roots.includeJdk shouldBe true
                resolved.roots.allowFetch shouldBe false
            }
            is DaemonRoots.Failed -> throw AssertionError("expected Ready, got $resolved")
        }
    }

    @Test
    fun `a missing workspace without explicit roots stays exit 4`() {
        val outcome = JdxService.daemonRoots(
            "nope",
            "q",
            InMemoryWorkspaceStore(),
            explicit = ExplicitRoots(allowMissingWorkspace = true),
        )
        (outcome is DaemonRoots.Failed) shouldBe true
        val line = (outcome as DaemonRoots.Failed).outcome.toJson("show")
        line shouldContain "\"code\":4"
        line shouldContain "no such workspace 'nope'"
        line shouldContain "jdx ws create"
    }

    @Test
    fun `an illegal workspace name is exit 4 even with jars`() {
        val outcome = JdxService.daemonRoots(
            "bad name",
            "q",
            InMemoryWorkspaceStore(),
            explicit = ExplicitRoots(
                jars = listOf("a.jar"),
                discover = true,
                allowMissingWorkspace = true,
            ),
        )
        val line = (outcome as DaemonRoots.Failed).outcome.toJson("show")
        line shouldContain "\"code\":4"
        line shouldContain "invalid workspace name"
    }

    @Test
    fun `a malformed explicit coordinate is exit 3 before any workspace lookup`() {
        val store = InMemoryWorkspaceStore()
        store.save(WorkspaceDefinition(name = "fx", jars = listOf("ws.jar")))
        val outcome = JdxService.daemonRoots(
            "fx",
            "q",
            store,
            explicit = ExplicitRoots(coords = listOf("not-a-coordinate")),
        )
        val line = (outcome as DaemonRoots.Failed).outcome.toJson("show")
        line shouldContain "\"code\":3"
        line shouldContain "invalid Maven coordinate"
    }

    @Test
    fun `an uncached explicit coordinate is exit 5 and never fetches`() {
        val store = InMemoryWorkspaceStore()
        store.save(WorkspaceDefinition(name = "fx", jars = listOf("ws.jar"), includeJdk = false))
        val outcome = JdxService.daemonRoots(
            "fx",
            "q",
            store,
            explicit = ExplicitRoots(coords = listOf("nope:nope:1.0")),
        )
        val failed = outcome as DaemonRoots.Failed
        failed.outcome.renderText(false) shouldContain "The daemon never fetches"
        failed.outcome.renderText(false) shouldContain "nope:nope:1.0"
        failed.outcome.toJson("show") shouldContain "\"code\":5"
        failed.outcome.toJson("show") shouldNotContain "Re-run with --fetch"
    }

    @Test
    fun `discovery fills a missing workspace from the working directory`(@TempDir temp: Path) {
        val root = temp.resolve("proj")
        Files.createDirectories(root.resolve("build/classes/java/main"))
        Files.writeString(root.resolve("pom.xml"), "<project></project>\n")
        val nested = root.resolve("nested").also { Files.createDirectories(it) }
        when (
            val resolved = JdxService.daemonRoots(
                "default",
                "q",
                InMemoryWorkspaceStore(),
                explicit = ExplicitRoots(
                    discover = true,
                    allowMissingWorkspace = true,
                    workingDir = nested,
                    cacheBase = temp.resolve("auto"),
                    gradleFilesRoot = temp.resolve("no-gradle"),
                    m2Repo = temp.resolve("no-m2"),
                ),
            )
        ) {
            is DaemonRoots.Ready -> {
                resolved.roots.jarSpecs shouldBe listOf(root.resolve("build/classes/java/main").toString())
                resolved.roots.includeJdk shouldBe true
                resolved.roots.allowFetch shouldBe false
                resolved.roots.extraWarnings.map { it.code } shouldBe listOf(WarningCode.PROJECT_DISCOVERY_FALLBACK)
            }
            is DaemonRoots.Failed -> throw AssertionError("expected Ready, got $resolved")
        }
    }

    @Test
    fun `discovery that finds no project stays exit 4 and names jdx ws`(@TempDir temp: Path) {
        val empty = temp.resolve("empty").also { Files.createDirectories(it) }
        val outcome = JdxService.daemonRoots(
            "default",
            "q",
            InMemoryWorkspaceStore(),
            explicit = ExplicitRoots(
                discover = true,
                allowMissingWorkspace = true,
                workingDir = empty,
                cacheBase = temp.resolve("auto"),
                gradleFilesRoot = temp.resolve("no-gradle"),
                m2Repo = temp.resolve("no-m2"),
            ),
        )
        val line = (outcome as DaemonRoots.Failed).outcome.toJson("show")
        line shouldContain "\"code\":4"
        line shouldContain "no such workspace 'default'"
        line shouldContain "jdx ws create"
        line shouldContain "found no Gradle or Maven project"
    }

    @Test
    fun `a stored workspace wins over discovery`(@TempDir temp: Path) {
        val root = temp.resolve("proj")
        Files.createDirectories(root.resolve("build/classes/java/main"))
        Files.writeString(root.resolve("settings.gradle"), "rootProject.name = \"demo\"\n")
        val store = InMemoryWorkspaceStore()
        store.save(WorkspaceDefinition(name = "fx", jars = listOf("ws.jar"), includeJdk = false))
        when (
            val resolved = JdxService.daemonRoots(
                "fx",
                "q",
                store,
                explicit = ExplicitRoots(
                    discover = true,
                    allowMissingWorkspace = true,
                    workingDir = root,
                    cacheBase = temp.resolve("auto"),
                    gradleFilesRoot = temp.resolve("no-gradle"),
                    m2Repo = temp.resolve("no-m2"),
                ),
            )
        ) {
            is DaemonRoots.Ready -> {
                resolved.roots.jarSpecs shouldBe listOf("ws.jar")
                resolved.roots.includeJdk shouldBe false
                resolved.roots.extraWarnings shouldBe emptyList()
            }
            is DaemonRoots.Failed -> throw AssertionError("expected Ready, got $resolved")
        }
    }

    @Test
    fun `diff ignores explicit roots and a missing workspace`() {
        when (
            val resolved = JdxService.daemonRoots(
                "no-such-workspace",
                "a.jar",
                InMemoryWorkspaceStore(),
                RpcCommand.DIFF,
                ExplicitRoots(jars = listOf("extra.jar"), coords = listOf("nope:nope:1.0"), discover = true),
            )
        ) {
            is DaemonRoots.Ready -> resolved.roots shouldBe RootsSpec()
            is DaemonRoots.Failed -> throw AssertionError("expected Ready, got $resolved")
        }
    }

    // -- generating family -----------------------------------------------------------------

    private val hostileChars: List<Char> = listOf(
        '"', '\\', '/', '\n', '\r', '\t', '\b', '\u000C', '\u0000', '\u0001', '\u001F',
        ' ', 'a', 'Z', '0', '9', '{', '}', '[', ']', ':', ',', '-', 'e', '.', '#', '(', ')',
    )

    private fun arbHostileString(range: IntRange): Arb<String> =
        Arb.list(Arb.of(hostileChars), range).map { chars -> chars.joinToString("") }

    private fun arbParams(): Arb<Map<String, String>> =
        Arb.list(Arb.pair(arbHostileString(0..8), arbHostileString(0..8)), 0..6).map { it.toMap() }

    @Test
    fun `hostile queries and params never throw, always one exit-coded line`(): Unit = runBlocking {
        // Empty roots fail fast (exit 3/4/5) before any jar is opened, so 200 hostile
        // dispatches per command stay milliseconds: this pins totality, not behaviour.
        val noRoots = RootsSpec(jarSpecs = emptyList(), includeJdk = false)
        // `diff` is excluded because that premise is false for it: it names its
        // own two artifacts, so it resolves (and can succeed on) whatever the
        // query says, and a hostile string that happened to be a real directory
        // would read a real classpath. Its totality is pinned in
        // `DiffServicePropertyTest`, anchored under a directory that cannot exist.
        val transportCommands = listOf(RpcCommand.VERSION, RpcCommand.DOCTOR, RpcCommand.HEALTH, RpcCommand.DIFF)
        val commands = RpcCommand.entries.filterNot { it in transportCommands }
        checkAll(50, Arb.bind(Arb.of(commands), arbHostileString(0..24), arbParams()) { command, query, params ->
            RpcRequest(command, query, params)
        }) { request ->
            val outcome = JdxService.dispatch(request, noRoots)
            // `since` reads the JDK's ct.sym, never the roots (issue #310), so a hostile ref
            // is a real lookup: exit 1 (not found) or 3 (malformed), and 0 if it names a JDK type.
            val allowed = if (request.command == RpcCommand.SINCE) setOf(0, 1, 3, 5) else (3..5).toSet()
            (outcome.exitCode in allowed) shouldBe true
            val line = outcome.toJson(request.command.wire)
            line shouldNotContain "\n"
            line shouldNotContain "\r"
            line shouldContain "\"command\":\"${request.command.wire}\""
            // The warm-text serialisation is total too: one line, same command echo.
            val warm = JdxService.dispatchJson(request, noRoots)
            warm shouldNotContain "\n"
            warm shouldNotContain "\r"
            warm shouldContain "\"command\":\"${request.command.wire}\""
        }
    }

    @Test
    fun `dispatch is deterministic over hostile input`(): Unit = runBlocking {
        val roots = fixtureRoots()
        checkAll(20, Arb.bind(Arb.of(RpcCommand.entries), arbHostileString(0..24), arbParams()) { command, query, params ->
            RpcRequest(command, query, params)
        }) { request ->
            // HEALTH/VERSION/DOCTOR refuse deterministically too (exit 3, same bytes).
            val first: ServiceOutcome = JdxService.dispatch(request, roots)
            val second: ServiceOutcome = JdxService.dispatch(request, roots)
            first.toJson(request.command.wire) shouldBe second.toJson(request.command.wire)
        }
    }

    @Test
    fun `explicit roots are total for hostile jar text`(): Unit = runBlocking {
        val store = InMemoryWorkspaceStore()
        checkAll(80, arbHostileString(0..24), arbHostileString(0..32), Arb.boolean()) { workspace, jar, allow ->
            val outcome = JdxService.daemonRoots(
                workspace,
                "q",
                store,
                explicit = ExplicitRoots(
                    jars = listOf(jar),
                    allowMissingWorkspace = allow,
                    discover = false,
                ),
            )
            when (outcome) {
                is DaemonRoots.Ready -> outcome.roots.allowFetch shouldBe false
                is DaemonRoots.Failed -> {
                    val line = outcome.outcome.toJson("show")
                    line shouldNotContain "\n"
                    line shouldContain "\"jdx\":1"
                }
            }
        }
    }
}

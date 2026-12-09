package dev.jdx.index.service

import dev.jdx.core.rpc.RpcCommand
import dev.jdx.core.rpc.RpcRequest
import dev.jdx.index.service.JdxService.RootsSpec
import dev.jdx.index.since.JdkSince
import dev.jdx.index.workspace.InMemoryWorkspaceStore
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test

/** `since` on the wire (issue #310): the dispatch is the CLI's `jdx since`, byte for byte. */
class SinceDispatchTest {

    private val noRoots = RootsSpec(jarSpecs = emptyList(), includeJdk = false)

    private fun dispatch(query: String, params: Map<String, String> = emptyMap()): JdxService.ServiceOutcome =
        JdxService.dispatch(RpcRequest(RpcCommand.SINCE, query, params), noRoots)

    @Test
    fun `a found member answers the same text and envelope as the CLI`() {
        val outcome = dispatch("java.lang.String#isBlank")
        outcome.shouldBeInstanceOf<JdxService.ServiceOutcome.Since>()
        outcome.exitCode shouldBe 0
        val cli = JdkSince().query("java.lang.String#isBlank")
        outcome.renderText() shouldBe cli.renderText()
        outcome.toJson("since") shouldBe cli.toJson()
        outcome.renderText() shouldContain "since 11"
        outcome.toJson("since") shouldContain "\"command\":\"since\""
    }

    @Test
    fun `inherited and overload answers match the CLI too`() {
        for (ref in listOf("java.util.ArrayList#hashCode", "java.util.List#of", "java.lang.Record")) {
            val cli = JdkSince().query(ref)
            val wire = dispatch(ref)
            wire.exitCode shouldBe cli.exitCode
            wire.toJson("since") shouldBe cli.toJson()
            wire.renderText() shouldBe cli.renderText()
        }
    }

    @Test
    fun `failures keep the CLI exit codes and envelopes`() {
        val missing = dispatch("java.lang.NoSuchTypeAnywhere")
        missing.exitCode shouldBe 1
        missing.toJson("since") shouldBe JdkSince().query("java.lang.NoSuchTypeAnywhere").toJson()
        dispatch("String").exitCode shouldBe 3
        dispatch("java.lang.String#").exitCode shouldBe 3
    }

    @Test
    fun `wire params are ignored, roots are never read`() {
        val plain = dispatch("java.lang.String#strip").toJson("since")
        dispatch("java.lang.String#strip", mapOf("limit" to "1", "x" to "y")).toJson("since") shouldBe plain
        JdxService.dispatch(RpcRequest(RpcCommand.SINCE, "java.lang.String#strip"), RootsSpec())
            .toJson("since") shouldBe plain
    }

    @Test
    fun `since needs no workspace or classpath`() {
        ROOTLESS_COMMANDS.contains(RpcCommand.SINCE) shouldBe true
        val roots = JdxService.daemonRoots("no-such-workspace", "java.lang.String", InMemoryWorkspaceStore(), RpcCommand.SINCE)
        roots.shouldBeInstanceOf<DaemonRoots.Ready>()
        roots.roots shouldBe RootsSpec()
    }
}

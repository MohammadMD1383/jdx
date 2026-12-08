package dev.jdx.index.service

import dev.jdx.core.render.ErrorResult
import dev.jdx.core.rpc.RpcCommand
import dev.jdx.core.rpc.RpcRequest
import dev.jdx.index.flow.FlowFixtures
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import io.kotest.matchers.types.shouldBeInstanceOf
import java.nio.file.Path
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** Service-level coverage for `jdx flow` (issue #288, slice of #28). */
@Tag("tier2")
class FlowServiceTest {

    private fun roots(dir: Path): JdxService.RootsSpec =
        JdxService.RootsSpec(jarSpecs = listOf(FlowFixtures.compile(dir, "-g").toString()), includeJdk = false)

    private fun report(outcome: JdxService.ServiceOutcome) =
        outcome.shouldBeInstanceOf<JdxService.ServiceOutcome.Flow>().report

    @Test
    fun `the flow wire command answers like the service`(@TempDir dir: Path) {
        // issue #291: daemon, HTTP, batch and MCP all reach flow through dispatch
        val roots = roots(dir)
        val direct = JdxService.flow("fl.Flows#parse(int)", roots, JdxService.FlowOptions(limit = 1))
        val wire = JdxService.dispatch(RpcRequest(RpcCommand.FLOW, "fl.Flows#parse(int)", mapOf("limit" to "1")), roots)
        wire.toJson("flow") shouldBe direct.toJson("flow")
        wire.renderText(false) shouldBe direct.renderText(false)
        JdxService.dispatch(RpcRequest(RpcCommand.FLOW, "fl.Flows#parse(int)"), roots).toJson("flow") shouldBe
            JdxService.flow("fl.Flows#parse(int)", roots).toJson("flow")
        JdxService.dispatch(RpcRequest(RpcCommand.FLOW, "fl.Flows#parse(int)", mapOf("limit" to "-1")), roots)
            .toJson("flow") shouldContain "--limit must be >= 0"
        JdxService.dispatch(RpcRequest(RpcCommand.FLOW, "fl.Flows#overloaded"), roots).exitCode shouldBe 2
    }

    @Test
    fun `text and json carry the same exits`(@TempDir dir: Path) {
        val outcome = JdxService.flow("fl.Flows#parse(int)", roots(dir))
        outcome.exitCode shouldBe 0
        val report = report(outcome)
        report.query shouldBe "fl.Flows#parse(int)"
        report.declaringType shouldBe "fl.Flows"
        val text = outcome.renderText()
        text shouldStartWith "flow of fl.Flows#parse(int)\n"
        text shouldContain "  return  call java.lang.Integer#parseInt(java.lang.String)  Flows.java:${FlowFixtures.lineOf("L-try")}"
        text shouldContain "  throw  java.lang.IllegalStateException  new java.lang.IllegalStateException  " +
            "Flows.java:${FlowFixtures.lineOf("L-wrap")}"
        text shouldContain "  catch  java.lang.NumberFormatException  lines ${FlowFixtures.lineOf("L-try")} -> Flows.java:"
        text shouldContain "source: classes (bytecode)"
        text shouldContain "next: jdx body 'fl.Flows#parse(int)'"
        val json = outcome.toJson("flow")
        json shouldContain "\"command\":\"flow\""
        json shouldContain "{\"kind\":\"throw\",\"type\":\"java.lang.IllegalStateException\",\"values\":[{\"kind\":\"new\"," +
            "\"detail\":\"java.lang.IllegalStateException\",\"type\":\"java.lang.IllegalStateException\"}]"
        json shouldContain "\"handlers\":[{\"type\":\"java.lang.NumberFormatException\""
        json shouldContain "\"file\":\"Flows.java\""
    }

    @Test
    fun `a bare name resolves when it names one method`(@TempDir dir: Path) {
        report(JdxService.flow("fl.Flows#pick", roots(dir))).query shouldBe "fl.Flows#pick(java.lang.String, int)"
    }

    @Test
    fun `overloads are ambiguous with every candidate`(@TempDir dir: Path) {
        val failure = JdxService.flow("fl.Flows#overloaded", roots(dir))
            .shouldBeInstanceOf<JdxService.ServiceOutcome.Failure>()
        failure.exitCode shouldBe 2
        failure.error.shouldBeInstanceOf<ErrorResult.Ambiguous>().candidates shouldContainExactly listOf(
            "fl.Flows#overloaded(int)",
            "fl.Flows#overloaded(java.lang.String)",
        )
        report(JdxService.flow("fl.Flows#overloaded(String)", roots(dir))).exits.single().values.single().text() shouldBe
            "param a"
    }

    @Test
    fun `constructor by init ref`(@TempDir dir: Path) {
        val report = report(JdxService.flow("fl.Flows#<init>(java.lang.String)", roots(dir)))
        report.hasCode shouldBe true
        report.exits shouldHaveSize 0
        report.renderText() shouldContain "no throw sites and no value returns"
    }

    @Test
    fun `limit truncates whole exit rows`(@TempDir dir: Path) {
        val report = report(JdxService.flow("fl.Flows#pick", roots(dir), JdxService.FlowOptions(limit = 2)))
        report.exits shouldHaveSize 2
        report.truncation!!.total shouldBe 7
        report.renderText() shouldContain "2 of 7 exits shown (--limit 7 to see more)"
    }

    @Test
    fun `usage, not-found and workspace errors`(@TempDir dir: Path) {
        val roots = roots(dir)
        JdxService.flow("fl.Flows", roots).exitCode shouldBe 3
        JdxService.flow("fl.Flows#total", roots).also {
            it.exitCode shouldBe 3
            it.renderText() shouldContain "flow takes a method"
        }
        JdxService.flow("fl.Flows#<clinit>", roots).exitCode shouldBe 3
        JdxService.flow("fl.Flows#nope()", roots).exitCode shouldBe 1
        JdxService.flow("fl.Nope#run()", roots).exitCode shouldBe 1
        JdxService.flow("fl.Flows#pick", roots, JdxService.FlowOptions(limit = -1)).exitCode shouldBe 3
        JdxService.flow("fl.Flows#pick(", roots).exitCode shouldBe 3
        JdxService.flow("fl.Flows#pick", JdxService.RootsSpec(jarSpecs = emptyList(), includeJdk = false)).exitCode shouldBe 4
    }
}

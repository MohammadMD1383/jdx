package dev.jdx.core.render

import dev.jdx.core.model.Origin
import dev.jdx.core.model.Provenance
import dev.jdx.core.model.Warning
import dev.jdx.core.model.WarningCode
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test

/** `jdx flow` result model (issue #288): text layout and the complete JSON envelope. */
class FlowReportTest {

    private val provenance = listOf(Provenance(artifact = "app.jar", origin = Origin.BYTECODE))

    private fun report(
        exits: List<FlowExit> = emptyList(),
        handlers: List<FlowHandler> = emptyList(),
        hasCode: Boolean = true,
        throws: List<String> = emptyList(),
        file: String? = "P.java",
        limit: Int = DEFAULT_FLOW_LIMIT,
        warnings: List<Warning> = emptyList(),
    ) = buildFlowReport(
        query = "p.P#m(int)",
        declaringType = "p.P",
        file = file,
        hasCode = hasCode,
        declaredThrows = throws,
        exits = exits,
        handlers = handlers,
        provenance = provenance,
        warnings = warnings,
        limit = limit,
    )

    private val throwRow = FlowExit("throw", listOf(FlowValue("new", "java.lang.X", "java.lang.X")), "java.lang.X", 3)
    private val returnRow = FlowExit("return", listOf(FlowValue("null"), FlowValue("param", "a", "int")), "int", 5)

    @Test
    fun `full text layout`() {
        report(
            exits = listOf(throwRow, returnRow),
            handlers = listOf(FlowHandler("java.io.IOException", 2, 4, 6), FlowHandler("any", 7, 7, 8)),
            throws = listOf("java.io.IOException", "java.lang.Y"),
        ).renderText() shouldBe """
            flow of p.P#m(int)
            declared throws: java.io.IOException, java.lang.Y
              throw  java.lang.X  new java.lang.X  P.java:3
              return  null | param a  P.java:5
              catch  java.io.IOException  lines 2-4 -> P.java:6
              catch  any  lines 7 -> P.java:8
            source: app.jar (bytecode)
            next: jdx body 'p.P#m(int)'
        """.trimIndent()
    }

    @Test
    fun `no debug info, unknown throw type, no body, empty method`() {
        val bare = FlowExit("throw", listOf(FlowValue("null")), null, null)
        report(exits = listOf(bare), handlers = listOf(FlowHandler("any")), file = null).renderText().lines() shouldBe listOf(
            "flow of p.P#m(int)",
            "  throw  ?  null",
            "  catch  any",
            "source: app.jar (bytecode)",
            "next: jdx body 'p.P#m(int)'",
        )
        report(exits = listOf(FlowExit("return", listOf(FlowValue("this")), "p.P", 9)), file = null)
            .renderText() shouldContain "  return  this  line 9"
        report(hasCode = false).renderText() shouldContain "  no bytecode body (abstract or native method)"
        report().renderText() shouldContain "  no throw sites and no value returns"
        report(hasCode = false).renderText() shouldNotContain "no throw sites"
    }

    @Test
    fun `limit truncates exits but keeps handlers`() {
        val text = report(exits = listOf(throwRow, returnRow), handlers = listOf(FlowHandler("any", 1, 2, 3)), limit = 1)
            .renderText()
        text shouldContain "1 of 2 exits shown (--limit 2 to see more)"
        text shouldNotContain "return  null"
        text shouldContain "catch  any"
        text shouldNotContain "no throw sites"
        report(exits = listOf(throwRow), limit = 1).truncation shouldBe null
    }

    @Test
    fun `warnings render as lines and json carries them`() {
        val warning = Warning(WarningCode.CORRUPT_CLASS, "flow analysis failed", "p.P")
        val r = report(exits = listOf(throwRow), warnings = listOf(warning))
        r.renderText() shouldContain "warning CORRUPT_CLASS: flow analysis failed"
        r.toJson("flow") shouldContain "CORRUPT_CLASS"
    }

    @Test
    fun `json envelope carries every text fact`() {
        val json = report(
            exits = listOf(throwRow, returnRow, FlowExit("throw", listOf(FlowValue("null")), null, null)),
            handlers = listOf(FlowHandler("java.io.IOException", 2, 4, 6), FlowHandler("any")),
            throws = listOf("java.io.IOException"),
        ).toJson("flow")
        json shouldContain "\"command\":\"flow\""
        json shouldContain "\"result\":{\"query\":\"p.P#m(int)\",\"declaring\":\"p.P\",\"file\":\"P.java\",\"hasCode\":true," +
            "\"throws\":[\"java.io.IOException\"],\"exits\":[" +
            "{\"kind\":\"throw\",\"type\":\"java.lang.X\",\"values\":[{\"kind\":\"new\",\"detail\":\"java.lang.X\"," +
            "\"type\":\"java.lang.X\"}],\"line\":3}," +
            "{\"kind\":\"return\",\"type\":\"int\",\"values\":[{\"kind\":\"null\"},{\"kind\":\"param\",\"detail\":\"a\"," +
            "\"type\":\"int\"}],\"line\":5}," +
            "{\"kind\":\"throw\",\"values\":[{\"kind\":\"null\"}]}]," +
            "\"handlers\":[{\"type\":\"java.io.IOException\",\"startLine\":2,\"endLine\":4,\"handlerLine\":6},{\"type\":\"any\"}]}"
        report(file = null, hasCode = false).toJson("flow") shouldContain "\"declaring\":\"p.P\",\"hasCode\":false"
    }

    @Test
    fun `value text and json`() {
        FlowValue("null").text() shouldBe "null"
        FlowValue("call", "a.B#c()", "int").text() shouldBe "call a.B#c()"
        FlowValue("const", "\"x\"", "java.lang.String").toJson() shouldBe
            "{\"kind\":\"const\",\"detail\":\"\\\"x\\\"\",\"type\":\"java.lang.String\"}"
    }
}

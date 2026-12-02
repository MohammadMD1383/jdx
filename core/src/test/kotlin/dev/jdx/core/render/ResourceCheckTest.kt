package dev.jdx.core.render

import dev.jdx.core.model.Provenance
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test

/** Tier-1 coverage for the `resources --check` report model (issue #179): text, JSON, totals, truncation. */
class ResourceCheckTest {

    private val clean = CheckedMetadata("fabric.mod.json", "a.jar", "fabric.mod.json", emptyList())
    private val broken = CheckedMetadata(
        path = "examplemod.mixins.json",
        artifact = "b.jar",
        kind = "mixin config",
        findings = listOf(
            MetadataFinding("error", "mixin class x.Foo (in 'mixins') is not on the classpath"),
            MetadataFinding("warning", "refmap \"r.json\" is not in this jar"),
        ),
    )

    @Test
    fun `report counts errors and warnings across all files and groups by artifact`() {
        val report = buildResourceCheckReport("", listOf(clean, broken))
        report.totalFiles shouldBe 2
        report.totalErrors shouldBe 1
        report.totalWarnings shouldBe 1
        val text = report.renderText()
        text shouldContain "checked 2 metadata files: 1 error, 1 warning"
        text shouldContain "a.jar\n  fabric.mod.json (fabric.mod.json): ok"
        text shouldContain "b.jar\n  examplemod.mixins.json (mixin config): 1 error, 1 warning"
        text shouldContain "    error: mixin class x.Foo (in 'mixins') is not on the classpath"
        text shouldContain "Nothing is downloaded"
    }

    @Test
    fun `a single clean file reads singular and ok`() {
        val text = buildResourceCheckReport("fabric", listOf(clean)).renderText()
        text shouldContain "checked 1 metadata file: 0 errors, 0 warnings"
        text shouldNotContain "error:"
    }

    @Test
    fun `limit truncates the shown files but not the totals`() {
        val report = buildResourceCheckReport("", listOf(clean, broken), limit = 1)
        report.files.size shouldBe 1
        report.totalErrors shouldBe 1
        report.truncation?.hint shouldBe "--limit 2"
        report.renderText() shouldContain "1 of 2 files shown (--limit 2 to see more)"
    }

    @Test
    fun `json carries every finding with its severity (D-007)`() {
        val json = buildResourceCheckReport(
            "mixins",
            listOf(broken),
            provenance = listOf(Provenance(artifact = "b.jar", origin = dev.jdx.core.model.Origin.BYTECODE, file = broken.path)),
        ).toJson("resources")
        json shouldContain "\"ok\":true"
        json shouldContain "\"checked\":1"
        json shouldContain "\"errors\":1"
        json shouldContain "\"warnings\":1"
        json shouldContain "\"kind\":\"mixin config\""
        json shouldContain "\"severity\":\"error\""
        json shouldContain "refmap \\\"r.json\\\" is not in this jar"
        CheckedMetadata("p", "a", "k", emptyList()).toJson() shouldContain "\"ok\":true"
        broken.toJson() shouldContain "\"ok\":false"
    }

    @Test
    fun `color output keeps the same words`() {
        buildResourceCheckReport("", listOf(broken)).renderText(color = true) shouldContain "examplemod.mixins.json"
    }
}

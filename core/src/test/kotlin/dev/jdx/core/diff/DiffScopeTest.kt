package dev.jdx.core.diff

import dev.jdx.core.render.buildDiffReport
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.property.Arb
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.list
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test

/**
 * `jdx diff --package` / `--exclude-package` and same-name side labels (issue #338).
 * The scope narrows the comparison itself — counts and gate — and the report says
 * how many findings it left out.
 */
class DiffScopeTest {

    private fun finding(type: String, rule: CompatRule = CompatRule.TYPE_REMOVED) =
        DiffFinding(rule, type, type)

    private val api = finding("net.fabricmc.fabric.api.item.v1.FabricItem")
    private val mixin = finding("net.fabricmc.fabric.mixin.item.ItemMixin")
    private val impl = finding("net.fabricmc.fabric.impl.item.ItemImpl\$Inner")
    private val rootPackage = finding("Main")

    private fun diff(vararg findings: DiffFinding) = ApiDiff("a.jar", "b.jar", 10, 10, findings.toList())

    @Test
    fun `the default scope keeps every finding`() {
        listOf(api, mixin, impl, rootPackage).all(DiffScope.ALL::includes) shouldBe true
    }

    @Test
    fun `a plain package covers itself and its subpackages but not a sibling prefix`() {
        val scope = DiffScope(packages = listOf("net.fabricmc.fabric.api"))
        scope.includes(api) shouldBe true
        scope.includes(mixin) shouldBe false
        DiffScope(packages = listOf("net.fabricmc.fabric.ap")).includes(api) shouldBe false
    }

    @Test
    fun `glob excludes cover the matched package and everything below it`() {
        val scope = DiffScope(excludePackages = listOf("*.mixin", "*.impl.*"))
        scope.includes(api) shouldBe true
        scope.includes(mixin) shouldBe false
        scope.includes(impl) shouldBe false
        scope.includes(rootPackage) shouldBe true
    }

    @Test
    fun `exclude wins over include`() {
        val scope = DiffScope(packages = listOf("net.fabricmc"), excludePackages = listOf("net.fabricmc.fabric.mixin"))
        scope.includes(api) shouldBe true
        scope.includes(mixin) shouldBe false
    }

    @Test
    fun `scope narrows counts and gate and the report names what it left out`() {
        val report = buildDiffReport(
            diff(api, mixin, impl),
            failOn = FailOn.BREAKING,
            scope = DiffScope(packages = listOf("net.fabricmc.fabric.api")),
        )
        report.counts.breaking shouldBe 1
        report.outOfScope shouldBe 2
        report.findings shouldBe listOf(api)
        val text = report.renderText()
        text shouldContain "2 findings outside --package net.fabricmc.fabric.api"
        report.toJson("diff") shouldContain
            "\"scope\":{\"packages\":[\"net.fabricmc.fabric.api\"],\"excludePackages\":[],\"usedBy\":[],\"outOfScope\":2}"
    }

    @Test
    fun `excluding every finding leaves an identical comparison that still says what it hid`() {
        val report = buildDiffReport(
            diff(mixin),
            failOn = FailOn.BREAKING,
            scope = DiffScope(excludePackages = listOf("*.mixin")),
        )
        report.identical shouldBe true
        report.gate.tripped shouldBe false
        report.renderText() shouldContain "1 findings outside --exclude-package *.mixin"
    }

    @Test
    fun `an unscoped report prints no scope line and no scope json`() {
        val report = buildDiffReport(diff(api, mixin))
        report.renderText() shouldNotContain "outside"
        report.toJson("diff") shouldNotContain "\"scope\""
    }

    @Test
    fun `scope partitions the findings - kept plus left out is the whole`() = runBlocking<Unit> {
        val pool = listOf(api, mixin, impl, rootPackage, finding("a.b.C"), finding("a.bc.D"))
        val patterns = listOf("a", "a.b", "*.mixin", "net.*", "*.impl.*", "net.fabricmc.fabric.api", "zzz")
        val patternLists = Arb.list(Arb.element(patterns), 0..2)
        checkAll(200, Arb.list(Arb.element(pool), 0..8), patternLists, patternLists) { findings, include, exclude ->
            val scope = DiffScope(include, exclude)
            val report = buildDiffReport(diff(*findings.toTypedArray()), maxFindings = 100, scope = scope)
            report.counts.total + report.outOfScope shouldBe findings.size
            report.findings.all(scope::includes) shouldBe true
            // Narrowing further never grows the in-scope set (metamorphic).
            val narrower = DiffScope(include, exclude + "net.fabricmc.fabric.api")
            buildDiffReport(diff(*findings.toTypedArray()), maxFindings = 100, scope = narrower)
                .counts.total shouldBe report.findings.count(narrower::includes)
        }
    }

    // -- side labels --------------------------------------------------------------

    @Test
    fun `different file names stay bare`() {
        distinctSideLabels(listOf("libs", "gson-2.11.jar"), listOf("libs", "gson-2.14.jar")) shouldBe
            ("gson-2.11.jar" to "gson-2.14.jar")
    }

    @Test
    fun `same file name grows by the shortest distinguishing parent`() {
        distinctSideLabels(
            listOf("home", "u", ".gradle", "fabric-loom", "26.3", "minecraft-common.jar"),
            listOf("home", "u", ".gradle", "fabric-loom", "26.4", "minecraft-common.jar"),
        ) shouldBe ("26.3/minecraft-common.jar" to "26.4/minecraft-common.jar")
    }

    @Test
    fun `a self diff keeps the bare name on both sides`() {
        val path = listOf("libs", "a.jar")
        distinctSideLabels(path, path) shouldBe ("a.jar" to "a.jar")
    }

    @Test
    fun `labels of different paths always differ and are suffixes of their paths`() = runBlocking<Unit> {
        val segment = Arb.element("a", "b", "x.jar")
        checkAll(300, Arb.list(segment, 1..5), Arb.list(segment, 1..5)) { old, new ->
            val (oldLabel, newLabel) = distinctSideLabels(old, new)
            if (old != new) (oldLabel != newLabel) shouldBe true
            old.joinToString("/").endsWith(oldLabel) shouldBe true
            new.joinToString("/").endsWith(newLabel) shouldBe true
        }
    }
}

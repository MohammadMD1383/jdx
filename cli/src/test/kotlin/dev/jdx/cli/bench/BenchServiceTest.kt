package dev.jdx.cli.bench

import com.github.ajalt.clikt.core.parse
import dev.jdx.cli.commands.BenchCommand
import dev.jdx.index.service.JdxService
import dev.jdx.index.workspace.InMemoryWorkspaceStore
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

/**
 * Tier 2: the real `jdx bench` workload over the fixture jar (T-050).
 * Assertions are structural (rows present, timings non-negative, JSON
 * parses) — never on timing values, so machine variance cannot turn these
 * red. Timing budgets are advisory by design (see [BenchRunner]).
 */
@Tag("tier2")
class BenchServiceTest {

    private class TestExit(val code: Int) : RuntimeException()

    private fun fixtureJar(): File {
        val dir = System.getProperty("jdx.fixturesDir")?.let { File(it) }
            ?: fail("jdx.fixturesDir not set (root build wires it; see build.gradle.kts (#82))")
        return dir.listFiles { file ->
            file.isFile && file.name.startsWith("testfixtures-") && !file.name.endsWith("-sources.jar")
        }?.singleOrNull() ?: fail("expected exactly one binary fixture jar in $dir")
    }

    private data class Run(val lines: List<String>, val exit: Int)

    private fun run(args: List<String>): Run {
        val printed = mutableListOf<String>()
        val exit = try {
            BenchCommand(
                terminate = { throw TestExit(it) },
                store = InMemoryWorkspaceStore(),
                getenv = { null },
                discover = { _, _, _, _ -> null },
                minecraftProbe = { null },
                printer = printed::add,
            ).parse(args)
            0
        } catch (e: TestExit) {
            e.code
        }
        return Run(printed, exit)
    }

    @Test
    fun `the runner measures every case over the fixture jar`() {
        val jar = fixtureJar().absolutePath
        val roots = JdxService.RootsSpec(jarSpecs = listOf(jar), includeJdk = false)

        val report = BenchRunner.run("fixture", listOf(jar), roots, JdxService, iterations = 1)

        report.classCount shouldBe BenchRunner.listClassNames(listOf(jar)).size
        (report.classCount > 0) shouldBe true
        report.rows.map { it.name } shouldBe BenchRunner.CASES.map { it.name }
        for (row in report.rows) {
            (row.medianMs >= 0) shouldBe true
            row.withinTarget shouldBe (row.medianMs <= row.targetMs)
        }
    }

    @Test
    fun `bench over the fixture jar exits 0 with the timing table`() {
        val run = run(listOf("--jars", fixtureJar().absolutePath, "--no-jdk", "--iterations", "1"))

        run.exit shouldBe 0
        run.lines.size shouldBe 1
        run.lines.single() shouldContain "jdx bench testfixtures-"
        run.lines.single() shouldContain "within target"
        for (case in BenchRunner.CASES) {
            run.lines.single() shouldContain case.name
        }
    }

    @Test
    fun `bench json over the fixture jar parses with every row`() {
        val run = run(listOf("--jars", fixtureJar().absolutePath, "--no-jdk", "--iterations", "1", "--json"))

        run.exit shouldBe 0
        val parsed = Json.parseToJsonElement(run.lines.single()).jsonObject
        parsed["command"]?.jsonPrimitive?.content shouldBe "bench"
        val rows = parsed["result"]?.jsonObject?.get("rows")?.jsonArray ?: error("bench json has no result.rows")
        rows.size shouldBe BenchRunner.CASES.size
        rows.map { it.jsonObject["name"]?.jsonPrimitive?.content } shouldBe BenchRunner.CASES.map { it.name }
        run.lines.single() shouldNotContain "note"
    }

    @Test
    fun `include-usages times usages cold and through a warm edge cache`() {
        val jar = fixtureJar().absolutePath
        val roots = JdxService.RootsSpec(jarSpecs = listOf(jar), includeJdk = false)

        val report = BenchRunner.run(
            "fixture",
            listOf(jar),
            roots,
            JdxService,
            iterations = 1,
            includeUsages = true,
        )

        report.rows.map { it.name } shouldBe BenchRunner.CASES.map { it.name } + "usages-cold" + "usages"
        val cold = report.rows[report.rows.size - 2]
        cold.targetMs shouldBe BenchRunner.USAGES_COLD_TARGET_MS
        cold.note shouldBe BenchRunner.USAGES_COLD_NOTE
        val usages = report.rows.last()
        usages.targetMs shouldBe BenchRunner.USAGES_TARGET_MS
        usages.note shouldBe BenchRunner.USAGES_WARM_NOTE
        usages.withinTarget shouldBe (usages.medianMs <= usages.targetMs)
        report.rows.dropLast(2).all { it.note == null } shouldBe true

        val run = run(
            listOf("--jars", jar, "--no-jdk", "--iterations", "1", "--include-usages"),
        )

        run.exit shouldBe 0
        val text = run.lines.single()
        text shouldContain "usages"
        text shouldContain "usages-cold"
        text shouldContain "note: ${BenchRunner.USAGES_COLD_NOTE}"
        text shouldContain "note: ${BenchRunner.USAGES_WARM_NOTE}"
        text shouldContain "within target"
    }

    @Test
    fun `include-usages json keeps the note and exits 0`() {
        val run = run(
            listOf(
                "--jars",
                fixtureJar().absolutePath,
                "--no-jdk",
                "--iterations",
                "1",
                "--include-usages",
                "--json",
            ),
        )

        run.exit shouldBe 0
        val parsed = Json.parseToJsonElement(run.lines.single()).jsonObject
        parsed["ok"]?.jsonPrimitive?.content shouldBe "true"
        val rows = parsed["result"]?.jsonObject?.get("rows")?.jsonArray ?: error("bench json has no result.rows")
        rows.map { it.jsonObject["name"]?.jsonPrimitive?.content } shouldBe
            BenchRunner.cases(includeUsages = true).map { it.name }
        val usages = rows.last().jsonObject
        usages["note"]?.jsonPrimitive?.content shouldBe BenchRunner.USAGES_WARM_NOTE
        rows[rows.size - 2].jsonObject["note"]?.jsonPrimitive?.content shouldBe BenchRunner.USAGES_COLD_NOTE
        rows.dropLast(2).forEach { row ->
            row.jsonObject.containsKey("note") shouldBe false
        }
    }

    @Test
    fun `the warm usages path writes edge files and the cold path writes none`(@TempDir tmp: Path) {
        val jar = fixtureJar().absolutePath
        val roots = JdxService.RootsSpec(jarSpecs = listOf(jar), includeJdk = false)
        val ref = BenchRunner.sampleRefs(BenchRunner.listClassNames(listOf(jar))).first()
        val coldDir = tmp.resolve("cold")
        val warmDir = tmp.resolve("warm")

        val cold = JdxService.withEdgeCacheDir(coldDir) {
            JdxService.withoutEdgeCache { JdxService.usages(ref, roots) }
        }
        val first = JdxService.withEdgeCacheDir(warmDir) { JdxService.usages(ref, roots) }
        val warm = JdxService.withEdgeCacheDir(warmDir) { JdxService.usages(ref, roots) }

        Files.list(coldDir).use { it.count() } shouldBe 0L
        Files.list(warmDir).use { files -> files.anyMatch { it.fileName.toString().endsWith(".edges") } } shouldBe true
        warm shouldBe first
        warm shouldBe cold
    }
}

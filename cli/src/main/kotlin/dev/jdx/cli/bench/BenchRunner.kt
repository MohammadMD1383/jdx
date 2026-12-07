package dev.jdx.cli.bench

import dev.jdx.index.artifact.ArtifactLoader
import dev.jdx.index.asm.AsmClassReader
import dev.jdx.index.service.JdxService
import java.nio.file.Path

/**
 * The `jdx bench` workload (T-050, PROPOSAL.md §15).
 *
 * A fixed set of cases in deterministic order over resolved roots, sampling
 * the first/middle/last sorted class names from the jars at runtime — no
 * hard-coded symbols, since the default target (`minecraft-client.jar`) is
 * obfuscated. Each case runs [iterations] times and reports the median.
 *
 * §15 targets are advisory: rows print `ok`/`OVER` but the report never
 * fails — machine variance gates nothing (the `verifyTier1Budget`
 * precedent). The usages rows stay out of [CASES] so the default table is
 * byte-stable; `--include-usages` appends two (issue #234, slice of #5):
 * `usages-cold` times the live scan against [USAGES_COLD_TARGET_MS], and
 * `usages` times the same query through a fresh, once-primed edge cache
 * (the `JDX_INDEX_CACHE` path) against the §15 [USAGES_TARGET_MS].
 *
 * Timings are inherently non-deterministic (the disciplined exception to
 * AGENTS.md, like `doctor` sizes); case order, labels and targets are
 * byte-stable. Pure timing math ([median]) and name mapping ([binaryName])
 * are total and unit-tested; jar IO throws [dev.jdx.index.artifact.ArtifactReadException],
 * which the command maps to exit 5.
 */
public object BenchRunner {

    /** One benchmarked operation and its §15 target in milliseconds. */
    public data class Case(val name: String, val targetMs: Long)

    /**
     * The fixed workload, in presentation order. `usages` is not here: the
     * default table stays byte-identical until an indexed path exists.
     */
    public val CASES: List<Case> = listOf(
        Case("load", 8000),
        Case("show", 250),
        Case("members", 250),
        Case("search", 250),
        Case("hierarchy", 250),
    )

    /** §15 `usages` over 20k classes: the warm edge-cache row's budget. */
    public const val USAGES_TARGET_MS: Long = 150

    /**
     * Budget for the cold live scan (every class read and run through the
     * extractor). Sized for ~20k classes on a shared CI runner, not a laptop.
     */
    public const val USAGES_COLD_TARGET_MS: Long = 3000

    /** Note on the `usages-cold` row. */
    public const val USAGES_COLD_NOTE: String = "usages-cold: live scan, no edge cache"

    /** Note on the warm `usages` row. */
    public const val USAGES_WARM_NOTE: String = "usages: warm edge cache (JDX_INDEX_CACHE path, primed once)"

    /** The cold live-scan row, appended by [cases] only when the caller opts in. */
    public val USAGES_COLD_CASE: Case = Case("usages-cold", USAGES_COLD_TARGET_MS)

    /** The warm edge-cache row, appended by [cases] only when the caller opts in. */
    public val USAGES_CASE: Case = Case("usages", USAGES_TARGET_MS)

    /**
     * [CASES], plus [USAGES_COLD_CASE] and [USAGES_CASE] when [includeUsages]
     * is set. Default is the five-row workload, so a bench with the flag off
     * cannot grow a row.
     */
    public fun cases(includeUsages: Boolean): List<Case> =
        if (includeUsages) CASES + USAGES_COLD_CASE + USAGES_CASE else CASES

    /**
     * One timed case: the median over the iterations and whether it met its
     * target. [note] is set only on the opt-in usages rows; null keeps the
     * default row byte-identical in text and JSON.
     */
    public data class Row(
        val name: String,
        val targetMs: Long,
        val medianMs: Long,
        val withinTarget: Boolean,
        val note: String? = null,
    )

    /** The full report: what was measured and how many classes it covered. */
    public data class Report(
        val label: String,
        val classCount: Int,
        val iterations: Int,
        val rows: List<Row>,
    )

    /** Median of [samples] (lower middle for even counts); empty reads as 0. Never throws. */
    public fun median(samples: List<Long>): Long {
        if (samples.isEmpty()) return 0
        val sorted = samples.sorted()
        return sorted[(sorted.size - 1) / 2]
    }

    /**
     * Maps a normalised `com/foo/Bar$Baz.class` entry path to its binary name,
     * or `null` for entries that name no servable type (`package-info`).
     * `module-info` never reaches here (already excluded by the artifact).
     */
    public fun binaryName(entryPath: String): String? {
        if (!entryPath.endsWith(".class")) return null
        val dotted = entryPath.dropLast(".class".length).replace('/', '.')
        if (dotted == "package-info" || dotted.endsWith(".package-info")) return null
        return dotted
    }

    /**
     * Lists every servable binary name across [jarSpecs] (`--jars` values:
     * plain paths or globs, expanded by the same rule the queries read),
     * sorted. Opens each artifact read-only and closes it; throws on an
     * unreadable artifact.
     */
    public fun listClassNames(jarSpecs: List<String>): List<String> {
        val names = ArrayList<String>()
        for (jar in expandSpecs(jarSpecs)) {
            ArtifactLoader.open(jar).use { root ->
                for (entry in root.classEntryPaths()) {
                    binaryName(entry)?.let(names::add)
                }
            }
        }
        return names.sorted()
    }

    /**
     * Expands `--jars` specs to plain artifact paths (deduplicated, sorted)
     * by the same rule the queries read ([JdxService.expandJarSpec]).
     * Throws on an unreadable spec.
     */
    public fun expandSpecs(jarSpecs: List<String>): List<Path> =
        jarSpecs.flatMap { JdxService.expandJarSpec(it) }.distinct().sorted()

    /** Deterministic workload samples: first, middle and last of the sorted names. */
    public fun sampleRefs(sortedNames: List<String>): List<String> {
        if (sortedNames.isEmpty()) return emptyList()
        return listOf(
            sortedNames.first(),
            sortedNames[sortedNames.size / 2],
            sortedNames.last(),
        ).distinct()
    }

    /** Times [block] once in milliseconds with [clock] (nanoseconds). */
    public fun timeOnce(clock: () -> Long, block: () -> Any?): Long {
        val start = clock()
        block()
        return (clock() - start) / 1_000_000
    }

    /**
     * Runs one case [iterations] times and folds the timings into a [Row].
     * [note] is carried through unchanged — it never affects the median.
     */
    public fun runCase(
        name: String,
        targetMs: Long,
        iterations: Int,
        note: String? = null,
        block: () -> Any?,
    ): Row {
        val timings = ArrayList<Long>(iterations)
        repeat(iterations) {
            timings.add(timeOnce(System::nanoTime, block))
        }
        val medianMs = median(timings)
        return Row(name, targetMs, medianMs, medianMs <= targetMs, note)
    }

    /**
     * Runs the full workload: `load` re-opens the [jarSpecs] artifacts and
     * ASM-reads every class (the "first index" proxy); the query cases run
     * through [service] over [roots]. [includeUsages] appends `usages-cold`
     * (the live scan, [JdxService.usages]) and `usages` (the same query through
     * a throwaway edge cache under a temp dir, primed by one untimed call, then
     * deleted). Returns the report; throws on unreadable
     * artifacts. A slow row is `OVER`; this function does not fail the run.
     */
    public fun run(
        label: String,
        jarSpecs: List<String>,
        roots: JdxService.RootsSpec,
        service: JdxService = JdxService,
        iterations: Int = 3,
        includeUsages: Boolean = false,
    ): Report {
        val jarPaths = expandSpecs(jarSpecs)
        val names = listClassNames(jarSpecs)
        require(names.isNotEmpty()) { "no classes to benchmark in $label" }
        val refs = sampleRefs(names)
        val showRef = refs[0]
        val selected = cases(includeUsages)
        val rows = ArrayList<Row>(selected.size)
        for (case in selected) {
            val row = when (case.name) {
                "load" -> runCase(case.name, case.targetMs, iterations) {
                    for (jar in jarPaths) {
                        ArtifactLoader.open(jar).use { root ->
                            for (entry in root.classEntryPaths()) {
                                root.openClass(entry).use { stream ->
                                    AsmClassReader.read(stream, entry)
                                }
                            }
                        }
                    }
                }
                "show" -> runCase(case.name, case.targetMs, iterations) {
                    service.show(showRef, roots)
                }
                "members" -> runCase(case.name, case.targetMs, iterations) {
                    service.members(showRef, roots)
                }
                "search" -> runCase(case.name, case.targetMs, iterations) {
                    service.search("*a*", roots, JdxService.SearchOptions(limit = 50))
                }
                "hierarchy" -> runCase(case.name, case.targetMs, iterations) {
                    service.hierarchy(showRef, roots)
                }
                "usages-cold" -> runCase(case.name, case.targetMs, iterations, note = USAGES_COLD_NOTE) {
                    // Live-roots scan (D-043); with JDX_INDEX_CACHE unset nothing is cached.
                    service.withoutEdgeCache { service.usages(showRef, roots) }
                }
                "usages" -> withTempEdgeCache(service) {
                    service.usages(showRef, roots) // prime: writes the edge files, untimed
                    runCase(case.name, case.targetMs, iterations, note = USAGES_WARM_NOTE) {
                        service.usages(showRef, roots)
                    }
                }
                else -> runCase(case.name, case.targetMs, iterations) { }
            }
            rows.add(row)
        }
        return Report(label, names.size, iterations, rows)
    }

    /** Runs [block] with [service] reading through a fresh temp edge cache, deleted afterwards. */
    private fun <T> withTempEdgeCache(service: JdxService, block: () -> T): T {
        val dir = java.nio.file.Files.createTempDirectory("jdx-bench-edges")
        try {
            return service.withEdgeCacheDir(dir, block)
        } finally {
            runCatching { dir.toFile().deleteRecursively() }
        }
    }
}

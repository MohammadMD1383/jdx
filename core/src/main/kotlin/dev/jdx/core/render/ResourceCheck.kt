package dev.jdx.core.render

import dev.jdx.core.model.Provenance
import dev.jdx.core.model.Warning

/** One finding on a metadata file: `error` for what a loader rejects, `warning` for what is only suspicious. */
public data class MetadataFinding(
    public val severity: String,
    public val message: String,
) {
    /** The structural row: every text fact appears here (D-007). */
    public fun toJson(): String = buildString {
        append("{\"severity\":").append(JsonEscape.quote(severity))
        append(",\"message\":").append(JsonEscape.quote(message))
        append("}")
    }
}

/** One checked metadata file: where it lives, what kind it is, and what was found. */
public data class CheckedMetadata(
    public val path: String,
    public val artifact: String,
    public val kind: String,
    public val findings: List<MetadataFinding>,
) {
    public val errors: Int get() = findings.count { it.severity == "error" }
    public val warnings: Int get() = findings.count { it.severity == "warning" }

    public fun toJson(): String = buildString {
        append("{\"path\":").append(JsonEscape.quote(path))
        append(",\"artifact\":").append(JsonEscape.quote(artifact))
        append(",\"kind\":").append(JsonEscape.quote(kind))
        append(",\"ok\":").append(errors == 0 && warnings == 0)
        append(",\"findings\":[").append(findings.joinToString(",") { it.toJson() }).append("]")
        append("}")
    }
}

/**
 * The answer to `jdx resources --check` (issue #179): well-known metadata
 * files (`fabric.mod.json`, `quilt.mod.json`, `mods.toml`,
 * `neoforge.mods.toml`, mixin configs) checked in place. Findings are
 * information, not failure: [renderText] and [toJson] describe them and the
 * command still exits 0. [files] is the shown slice; the totals cover every
 * checked file.
 */
public data class ResourceCheckReport(
    public val query: String,
    public val files: List<CheckedMetadata>,
    public val totalFiles: Int,
    public val totalErrors: Int,
    public val totalWarnings: Int,
    public val truncation: Truncation?,
    public val warnings: List<Warning>,
    public val provenance: List<Provenance>,
) {
    /** Text layout: a summary line, then each file under its artifact with indented findings. */
    public fun renderText(color: Boolean = false): String {
        val noun = if (totalFiles == 1) "file" else "files"
        val lines = mutableListOf(
            "checked $totalFiles metadata $noun: " +
                "${plural(totalErrors, "error")}, ${plural(totalWarnings, "warning")}",
        )
        var currentArtifact: String? = null
        for (file in files) {
            if (file.artifact != currentArtifact) {
                currentArtifact = file.artifact
                lines.add(file.artifact)
            }
            val status = if (file.findings.isEmpty()) "ok" else {
                listOf(file.errors to "error", file.warnings to "warning")
                    .filter { it.first > 0 }
                    .joinToString(", ") { plural(it.first, it.second) }
            }
            lines.add("  ${file.path} (${file.kind}): $status")
            for (finding in file.findings) lines.add("    ${finding.severity}: ${finding.message}")
        }
        truncation?.let {
            lines.add("${it.shown} of ${it.total} files shown (${it.hint} to see more)")
        }
        for (warning in warnings) lines.add("warning ${warning.code}: ${warning.message}")
        lines.add("note: --check reads metadata in place; use --cat to print a file raw. Nothing is downloaded.")
        val plain = lines.joinToString("\n")
        return if (color) Ansi.colorizeListing(plain) else plain
    }

    /** Full JSON envelope; every text fact appears here (D-007). */
    public fun toJson(command: String): String {
        val resultJson = buildString {
            append("{\"pattern\":").append(JsonEscape.quote(query))
            append(",\"checked\":").append(totalFiles)
            append(",\"errors\":").append(totalErrors)
            append(",\"warnings\":").append(totalWarnings)
            append(",\"files\":[").append(files.joinToString(",") { it.toJson() }).append("]")
            append("}")
        }
        return envelopeJson(
            ok = true,
            command = command,
            query = query,
            resultJson = resultJson,
            truncation = truncation,
            warnings = warnings,
            provenance = provenance,
        )
    }

    private fun plural(n: Int, word: String): String = "$n $word" + if (n == 1) "" else "s"
}

/**
 * Builds the report from already-sorted [files] (artifact, path; D-007):
 * totals count every file, and only the first [limit] are kept for display.
 */
public fun buildResourceCheckReport(
    query: String,
    files: List<CheckedMetadata>,
    limit: Int = DEFAULT_RESOURCES_LIMIT,
    warnings: List<Warning> = emptyList(),
    provenance: List<Provenance> = emptyList(),
): ResourceCheckReport {
    val (kept, truncation) = truncateEntities(files, limit) { "--limit $it" }
    return ResourceCheckReport(
        query = query,
        files = kept,
        totalFiles = files.size,
        totalErrors = files.sumOf { it.errors },
        totalWarnings = files.sumOf { it.warnings },
        truncation = truncation,
        warnings = warnings,
        provenance = provenance,
    )
}

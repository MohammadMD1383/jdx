package dev.jdx.core.render

import dev.jdx.core.model.Origin
import dev.jdx.core.model.Provenance
import dev.jdx.core.model.Reconstruction

/**
 * The `source:` line for `body`/`source` answers (T-022/T-023/T-026): which
 * artifact the lines were sliced from, through which origin, and where.
 *
 * Decompiled origins are always labelled as reconstructions (CONTRIBUTING.md:
 * never present a reconstruction as ground truth): the binary jar alone must
 * never read as a sources answer. The wording matches the README contract
 * (`decompiled by vineflower from … ⚠ reconstructed`).
 */
public fun renderSourceLine(
    provenance: Provenance?,
    file: String,
    startLine: Int,
    endLine: Int,
): String {
    val artifact = provenance?.artifact ?: "?"
    val range = "$file:$startLine-$endLine"
    val releasePart = if (provenance?.release == null) "" else " (release ${provenance.release})"
    return when (provenance?.origin) {
        Origin.DECOMPILED_VINEFLOWER -> {
            val language = when (provenance.reconstruction) {
                null -> ""
                Reconstruction.KOTLIN, Reconstruction.KOTLIN_BRACE_MATCHED -> " as Kotlin"
                Reconstruction.JAVA -> " as Java"
            }
            val matched = if (provenance.reconstruction == Reconstruction.KOTLIN_BRACE_MATCHED) ", brace-matched" else ""
            "source: decompiled by vineflower$language from $artifact · $range$releasePart  ⚠ reconstructed$matched"
        }
        Origin.DECOMPILED_JAVAP ->
            "source: disassembled by javap from $artifact · $range$releasePart  ⚠ reconstructed"
        Origin.LEXER ->
            "source: lexer scan of $artifact · $range$releasePart  ⚠ " +
                if (file.endsWith(".scala")) "lexer output, not parsed source" else "brace-matched, not PSI"
        else -> "source: $artifact · $range$releasePart"
    }
}

package dev.jdx.cli.commands

import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.CoreCliktCommand
import com.github.ajalt.clikt.parameters.arguments.argument
import com.github.ajalt.clikt.parameters.options.default
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.options.required
import com.github.ajalt.clikt.parameters.types.int
import dev.jdx.cli.effectiveJson
import dev.jdx.core.mappings.DEFAULT_MAPPINGS_LIMIT
import dev.jdx.core.render.WarningLines
import dev.jdx.index.mappings.MappingService
import java.nio.file.Path
import kotlin.system.exitProcess

/**
 * `jdx mappings <name> --mappings FILE` (issue #230, part 1 of #227). A thin
 * adapter (D-004): [MappingService] reads the Tiny v1 / Tiny v2 / ProGuard / SRG / TSRG
 * file and looks the name up; this class parses flags, prints, and exits.
 * In-process only: no classpath, no daemon, no network. The same lookup is the
 * `mappings` wire command and the `jdx_mappings` MCP tool (issue #227).
 */
class MappingsCommand(
    private val terminate: (Int) -> Nothing = ::exitProcess,
) : CoreCliktCommand(name = "mappings") {
    override fun help(context: Context): String =
        "Look a class, Class#member or bare name up in a Tiny v1, Tiny v2, " +
            "ProGuard, SRG, TSRG v1 or TSRG v2 mapping file and print its name in every namespace " +
            "(for example official, intermediary and named). The name is " +
            "matched in any namespace; --from limits matching to one, --to " +
            "prints only one. Reads the file only: no classpath, no network. " +
            "Exits 1 when nothing matches, 5 when the file cannot be read."

    private val name by argument(
        help = "A class (net.minecraft.class_1297, a/b/C, Outer\$Inner), " +
            "'Class#member' (every overload), or a bare simple class or member name.",
    )

    private val mappings by option(
        "--mappings",
        help = "The mapping file: Tiny v1, Tiny v2, ProGuard, SRG or TSRG (detected from the first line).",
    ).required()

    private val from by option(
        "--from",
        help = "Match the name only in this namespace (default: every namespace).",
    )

    private val to by option(
        "--to",
        help = "Print only this namespace (default: every namespace, headed by the last one; original for ProGuard).",
    )

    private val limit by option(
        "--limit",
        help = "Maximum matches shown (default $DEFAULT_MAPPINGS_LIMIT); the rest become a truncation footer.",
    ).int().default(DEFAULT_MAPPINGS_LIMIT)

    private val json by option(
        "--json",
        help = "Emit machine-readable JSON instead of human-readable text (same information, D-007).",
    ).flag()

    override fun run() {
        val outcome = MappingService.lookup(name, Path.of(mappings), from, to, limit)
        if (effectiveJson(json)) {
            println(outcome.toJson("mappings"))
        } else {
            val parted = WarningLines.partition(outcome.renderText())
            println(parted.answer)
            WarningLines.write(WarningLines.cap(parted.warningLines), System.err)
        }
        if (outcome.exitCode != 0) terminate(outcome.exitCode)
    }
}

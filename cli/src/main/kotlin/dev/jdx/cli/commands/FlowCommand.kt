package dev.jdx.cli.commands

import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.CoreCliktCommand
import com.github.ajalt.clikt.parameters.arguments.argument
import com.github.ajalt.clikt.parameters.options.default
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.multiple
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.types.int
import dev.jdx.cli.effectiveJson
import dev.jdx.cli.effectiveWorkspace
import dev.jdx.core.render.DEFAULT_FLOW_LIMIT
import dev.jdx.core.render.ErrorResult
import dev.jdx.index.service.JdxService
import dev.jdx.index.workspace.FileWorkspaceStore
import dev.jdx.index.workspace.WorkspaceStore
import kotlin.system.exitProcess

/** Query behind `flow`, injectable so command tests run without IO (issue #288). */
internal typealias FlowQuery = (String, JdxService.RootsSpec, JdxService.FlowOptions) -> JdxService.ServiceOutcome

internal fun defaultFlowQuery(
    ref: String,
    roots: JdxService.RootsSpec,
    options: JdxService.FlowOptions,
): JdxService.ServiceOutcome = JdxService.flow(ref, roots, options)

/**
 * `jdx flow <method>` (issue #288, slice of #28): dataflow-lite for one method,
 * read from bytecode. A thin adapter (D-004) over [JdxService.flow]. In-process
 * only for now: no daemon forwarding, MCP tool or `--mappings` yet.
 */
class FlowCommand(
    private val query: FlowQuery = ::defaultFlowQuery,
    private val terminate: (Int) -> Nothing = ::exitProcess,
    private val store: WorkspaceStore = FileWorkspaceStore.system(),
    private val getenv: (String) -> String? = { name -> System.getenv(name) },
    private val discover: ProjectDiscoveryFn? = null,
) : CoreCliktCommand(name = "flow") {
    override fun help(context: Context): String =
        "Dataflow-lite for one method, from bytecode: declared throws, every throw site with " +
            "the type that reaches it, every value return with what can reach it (null, const, " +
            "new, param, field, call, caught, ...) and the try/catch regions, each with file:line. " +
            "One method, no inter-procedural reasoning. Takes a method reference " +
            "(e.g. 'com.example.Parser#parse(java.lang.String)'). Exits 1 when the method is " +
            "unknown, 2 when the name matches several overloads, 3 on a type, field or invalid " +
            "reference, 4 when the workspace cannot be resolved."

    private val ref by argument(help = "Method reference (full or short form; add (params) to pick an overload).")

    private val limit by option(
        "--limit",
        help = "Maximum exit rows shown (default $DEFAULT_FLOW_LIMIT); the rest become a truncation footer.",
    ).int().default(DEFAULT_FLOW_LIMIT)

    private val jars by option(
        "--jars",
        help = "Binary roots: jar files, class directories or globs (repeatable). " +
            "Merge in front of the selected workspace's roots.",
    ).multiple()

    private val workspace by option(
        "-w",
        "--workspace",
        help = "Use a named workspace (see jdx ws). Explicit --jars merge in front of it.",
    )

    private val noJdk by option(
        "--no-jdk",
        help = "Do not include the running JDK's stdlib (included by default).",
    ).flag()

    private val release by releaseOption()

    private val coord by option(
        "--coord",
        help = "Maven coordinate root group:artifact:version (repeatable). Resolved from " +
            "~/.gradle/caches and ~/.m2 first; with --fetch, downloaded from Maven repositories " +
            "into <cache-dir>/m2 with checksum verification. Merges in front of the workspace.",
    ).multiple()

    private val repo by option(
        "--repo",
        help = "Maven repository base URL for --coord fetches (repeatable). Tried in flag order " +
            "before Maven Central, which stays last as the fallback. Must be an http(s) URL.",
    ).multiple()

    private val fetch by option(
        "--fetch",
        help = "Allow downloading --coord artifacts from Maven repositories (Central by default, " +
            "--repo to add mirrors). Without it, coordinates resolve from the local caches only.",
    ).flag()

    private val json by option(
        "--json",
        help = "Emit machine-readable JSON instead of human-readable text (same information, D-007).",
    ).flag()

    private val noColor by option(
        "--no-color",
        help = "Disable ANSI colors even on a TTY (piped output is always plain).",
    ).flag()

    // No daemon path yet: the flag is accepted so agents can pass it uniformly.
    @Suppress("unused")
    private val noDaemon by option(
        "--no-daemon",
        help = "Accepted for symmetry with the other query commands; flow always runs " +
            "in-process for now (no daemon forwarding yet).",
    ).flag()

    override fun run() {
        val json = effectiveJson(json)
        if (limit < 0) {
            val failure = JdxService.ServiceOutcome.Failure(
                ErrorResult.generic(ref, exitCode = 3, message = "usage error: --limit must be >= 0, got $limit"),
            )
            ReadCommandSupport.finish(failure, "flow", json, noColor, terminate)
            return
        }
        when (val resolved = ReadCommandSupport.resolveRoots(
            jars,
            noJdk,
            effectiveWorkspace(workspace),
            store,
            getenv,
            discover = discover ?: ReadCommandSupport::discoverProject,
            coords = coord,
            allowFetch = fetch,
            repos = repo,
            release = release,
        )) {
            is ReadCommandSupport.RootsOrFailure.Ready -> {
                val outcome = query(ref, resolved.roots, JdxService.FlowOptions(limit = limit))
                ReadCommandSupport.finish(outcome, "flow", json, noColor, terminate)
            }
            is ReadCommandSupport.RootsOrFailure.Failed ->
                ReadCommandSupport.finish(resolved.outcome, "flow", json, noColor, terminate)
        }
    }
}

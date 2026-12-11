package dev.jdx.cli.commands

import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.CoreCliktCommand
import com.github.ajalt.clikt.parameters.arguments.argument
import com.github.ajalt.clikt.parameters.options.default
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.multiple
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.types.choice
import com.github.ajalt.clikt.parameters.types.int
import dev.jdx.cli.DaemonClient
import dev.jdx.cli.DaemonRoundTrip
import dev.jdx.cli.WarmRoots
import dev.jdx.cli.defaultRoundTrip
import dev.jdx.cli.effectiveJson
import dev.jdx.cli.effectiveNoDaemon
import dev.jdx.cli.effectiveWorkspace
import dev.jdx.core.model.AnnotationWhere
import dev.jdx.core.model.parseAnnotationWhere
import dev.jdx.core.render.ErrorResult
import dev.jdx.index.service.JdxService
import dev.jdx.index.workspace.FileWorkspaceStore
import dev.jdx.index.workspace.WorkspaceStore
import dev.jdx.server.DaemonPaths
import java.nio.file.Path
import kotlin.system.exitProcess

/**
 * `jdx usages <symbol>`. A thin adapter (D-004): parses the §7.3 flags, asks
 * [JdxService] for the referencing methods, renders them, and maps the
 * outcome to an exit code (D-015).
 *
 * Find Usages across the workspace's bytecode roots plus project source dirs
 * (T-030/T-031): one row per referencing method (bytecode) or mentioning line
 * (source dirs, ref kind), grouped by artifact. Type refs match every edge to the
 * type; member refs match by name (overload-blind) unless the ref carries a
 * parameter list. Exits 1 when the symbol is unknown or has no usages.
 */
class UsagesCommand(
    private val query: UsagesQuery = ::defaultUsagesQuery,
    private val terminate: (Int) -> Nothing = ::exitProcess,
    private val store: WorkspaceStore = FileWorkspaceStore.system(),
    private val getenv: (String) -> String? = { name -> System.getenv(name) },
    private val discover: ProjectDiscoveryFn? = null,
    private val daemonRuntimeDir: Path? = DaemonPaths.systemSocketDir(),
    private val daemonRoundTrip: DaemonRoundTrip = defaultRoundTrip,
) : CoreCliktCommand(name = "usages") {
    override fun help(context: Context): String =
        "Find usages of a type or member across the workspace's bytecode roots plus " +
            "project source dirs: one row per referencing method (bytecode) or mentioning " +
            "line (source dirs, ref kind). " +
            "--kind narrows to call|read|write|ref|new|throw|annotation (default: all); " +
            "new shows constructor <init> call sites, throw shows methods declaring " +
            "the type in throws (declaration-level; add --sites for traced athrow sites), " +
            "annotation shows annotated classes and members; " +
            "--where key=value (repeatable, requires --kind annotation) filters by " +
            "annotation element values (issue #26 — e.g. --where forRemoval=true); " +
            "annotation-use spelling 'Type(k=v)' (omit leading @ on the CLI) is " +
            "accepted with --kind annotation and peels into the type + where clauses; " +
            "source-dir hits are textual mentions classified best-effort as " +
            "call|read|write|new|ref, so --kind keeps the source rows of that kind " +
            "(throw|annotation show bytecode-backed rows alone; issue #182). " +
            "impl|override land with hierarchy (jdx hierarchy, jdx implementors). " +
            "--in/--exclude filter by artifact label (jar file, JDK module or source-dir name). " +
            "--src adds a source dir root (repeatable; stored via jdx ws create --src). " +
            "Exits 1 when the symbol is unknown or unused, 2 on an ambiguous short name."

    private val ref by argument(
        help = "Type or member reference to find usages of (full or short form). " +
            "With --kind annotation, also accepts annotation-use spelling " +
            "'Type(k=v)' (omit leading @ on the CLI; issue #26).",
    )

    private val kind by option(
        "--kind",
        help = "Edge kind: call, read, write, ref, new, throw, annotation or all (default all). " +
            "throw = throws declarations (athrow sites with --sites). " +
            "impl|override land with hierarchy (jdx hierarchy, jdx implementors).",
    ).choice(
        "all", "call", "read", "write", "ref",
        "impl", "override", "new", "throw", "annotation",
        ignoreCase = true,
    ).default("all")

    private val sites by option(
        "--sites",
        help = "With --kind throw: list athrow sites instead of throws declarations (issue #313). " +
            "Each row is one throw whose producer the flow analyzer traced to the type " +
            "(new, caught, param, checkcast; a call result by its declared return type, marked so). " +
            "Unknown producers are not attributed (see jdx flow). Opt-in: it analyzes every " +
            "method holding an athrow, so narrow with --in/--exclude on big roots.",
    ).flag()

    private val where by option(
        "--where",
        help = "Annotation value predicate key=value (repeatable; requires --kind annotation). " +
            "Every clause must match (AND). String values may omit the surrounding quotes " +
            "(--where since=99 matches since=\"99\"). Dotted keys walk nested annotations " +
            "(--where nested.k=1); {…} arrays match order-insensitively. Enum constants match " +
            "by simple name or Type.CONSTANT (--where priority=HIGHEST). Equivalent inline " +
            "form: jdx usages 'Type(k=v)' --kind annotation.",
    ).multiple()

    private val inArtifact by option(
        "--in",
        help = "Only artifacts whose label matches this glob (jar file name, JDK module or source-dir name).",
    )

    private val exclude by option(
        "--exclude",
        help = "Skip artifacts whose label matches this glob.",
    )

    private val limit by option(
        "--limit",
        help = "Maximum usages shown (default 50); the rest become a truncation footer.",
    ).int().default(50)

    private val context by option(
        "--context",
        help = "Source lines around each call site (0 = location only; N slices paired " +
            "sources / --src files around the LineNumberTable line, capped at 15).",
    ).int().default(0)

    private val jars by option(
        "--jars",
        help = "Binary roots: jar files, class directories or globs (repeatable). " +
            "Merge in front of the selected workspace's roots.",
    ).multiple()

    private val srcs by option(
        "--src",
        help = "Source-dir roots: directories of .java/.kt files scanned textually for " +
            "whole-word mentions (ref kind, from <relpath>:<line>). Merge in front of " +
            "the selected workspace's stored srcs.",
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
        help = "Maven repository base URL for --coord fetches (repeatable, e.g. " +
            "--repo https://repo.example.com/maven2). Tried in flag order before Maven Central, " +
            "which stays last as the fallback. Must be an http(s) URL.",
    ).multiple()

    private val fetch by option(
        "--fetch",
        help = "Allow downloading --coord artifacts (and their -sources.jar) from Maven " +
            "repositories (Central by default, --repo to add mirrors). Without it, coordinates " +
            "resolve from the local caches only.",
    ).flag()

    private val json by option(
        "--json",
        help = "Emit machine-readable JSON instead of human-readable text (same information, D-007).",
    ).flag()

    private val noColor by option(
        "--no-color",
        help = "Disable ANSI colors even on a TTY (piped output is always plain).",
    ).flag()

    private val mappings by option(
        "--mappings",
        help = "Mapping file (Tiny, ProGuard, SRG/TSRG). When the ref is unknown or unused as " +
            "typed, its other-namespace names (class and member) from the file are tried in " +
            "file order; the answer is the jar's own, headed by a 'mapped:' line naming the " +
            "file. A running daemon applies it server-side.",
    )

    private val printNamespace by option(
        "--print-namespace",
        help = "With --mappings: print the answer's names in this namespace of the mapping file " +
            "(e.g. named), headed by a 'names:' line. Qualified names, Owner#member refs and " +
            "digit-bearing names (class_1297, method_5773) are rewritten; the default stays the " +
            "jar's own names.",
    )

    private val noDaemon by option(
        "--no-daemon",
        help = "Force in-process execution: do not forward this query to the background " +
            "daemon even when its socket answers (PROPOSAL.md §14.1).",
    ).flag()

    override fun run() {
        val json = effectiveJson(json)
        if (limit < 0) {
            val failure = JdxService.ServiceOutcome.Failure(
                ErrorResult.generic(ref, exitCode = 3, message = "usage error: --limit must be >= 0, got $limit"),
            )
            ReadCommandSupport.finish(failure, "usages", json, noColor, terminate)
            return
        }
        val whereClauses = mutableListOf<AnnotationWhere>()
        for (raw in where) {
            val parsed = parseAnnotationWhere(raw)
            if (parsed.isFailure) {
                val failure = JdxService.ServiceOutcome.Failure(
                    ErrorResult.generic(
                        ref,
                        exitCode = 3,
                        message = parsed.exceptionOrNull()!!.message!!,
                    ),
                )
                ReadCommandSupport.finish(failure, "usages", json, noColor, terminate)
                return
            }
            whereClauses.add(parsed.getOrThrow())
        }
        if (DaemonClient.serveWarmIfReady(
                request = DaemonClient.usagesRequest(
                    ref = ref,
                    kind = kind,
                    inArtifact = inArtifact,
                    exclude = exclude,
                    limit = limit,
                    context = context,
                    where = where,
                    sites = sites,
                ),
                flagWorkspace = effectiveWorkspace(workspace),
                roots = WarmRoots(
                    jars = jars,
                    coords = coord,
                    repos = repo,
                    fetch = fetch,
                    srcs = srcs,
                    noJdk = noJdk,
                    release = release,
                ),
                noDaemon = effectiveNoDaemon(noDaemon),
                mappings = mappings,
                printNamespace = printNamespace,
                json = json,
                terminate = terminate,
                store = store,
                getenv = getenv,
                runtimeDir = daemonRuntimeDir,
                roundTrip = daemonRoundTrip,
                color = ReadCommandSupport.useColor(noColor),
            )
        ) return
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
            srcs = srcs,
            release = release,
        )) {
            is ReadCommandSupport.RootsOrFailure.Ready -> {
                val options = JdxService.UsageOptions(
                    kind = usageKindOf(kind.lowercase()),
                    inArtifact = inArtifact,
                    exclude = exclude,
                    limit = limit,
                    contextLines = context,
                    where = whereClauses,
                    sites = sites,
                )
                val outcome = ReadCommandSupport.mapped(ref, mappings, printNamespace) { r -> query(r, resolved.roots, options) }
                ReadCommandSupport.finish(outcome, "usages", json, noColor, terminate)
            }
            is ReadCommandSupport.RootsOrFailure.Failed ->
                ReadCommandSupport.finish(resolved.outcome, "usages", json, noColor, terminate)
        }
    }
}

/** Maps `--kind` to the service filter; Clikt's `choice()` guarantees the input range. */
internal fun usageKindOf(kind: String): JdxService.UsageKindFilter = when (kind) {
    "call" -> JdxService.UsageKindFilter.CALL
    "read" -> JdxService.UsageKindFilter.READ
    "write" -> JdxService.UsageKindFilter.WRITE
    "ref" -> JdxService.UsageKindFilter.REF
    "impl" -> JdxService.UsageKindFilter.IMPL
    "override" -> JdxService.UsageKindFilter.OVERRIDE
    "new" -> JdxService.UsageKindFilter.NEW
    "throw" -> JdxService.UsageKindFilter.THROW
    "annotation" -> JdxService.UsageKindFilter.ANNOTATION
    else -> JdxService.UsageKindFilter.ALL
}

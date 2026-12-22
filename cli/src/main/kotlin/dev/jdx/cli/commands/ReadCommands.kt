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
import dev.jdx.core.render.ErrorResult
import dev.jdx.index.service.JdxService
import dev.jdx.index.workspace.FileWorkspaceStore
import dev.jdx.index.workspace.WorkspaceStore
import dev.jdx.server.DaemonPaths
import java.nio.file.Path
import kotlin.system.exitProcess

/**
 * `jdx members <type>`. A thin adapter (D-004): parses the §7.1 flags, asks [JdxService]
 * for the member listing, renders it, and maps the outcome to an exit code (D-015).
 *
 * `--inherited` is the default: members from superclasses and interfaces are included,
 * grouped by declaring type, with `java.lang.Object` members collapsed to one summary
 * line. `--declared` shows only the type's own members (the `outline` command is that
 * mode under a shorter name).
 */
class MembersCommand(
    private val query: MemberQuery = ::defaultMemberQuery,
    private val terminate: (Int) -> Nothing = ::exitProcess,
    private val store: WorkspaceStore = FileWorkspaceStore.system(),
    private val getenv: (String) -> String? = { name -> System.getenv(name) },
    private val discover: ProjectDiscoveryFn? = null,
    private val daemonRuntimeDir: Path? = DaemonPaths.systemSocketDir(),
    private val daemonRoundTrip: DaemonRoundTrip = defaultRoundTrip,
) : CoreCliktCommand(name = "members") {
    override fun help(context: Context): String =
        "List the members of a type — the '.' completion equivalent. Inherited members " +
            "are included by default (--inherited), grouped by declaring type; pass " +
            "--declared for only the type's own members. java.lang.Object members collapse " +
            "to one line unless --from java.lang.Object expands them. " +
            "Exits 1 when the type is unknown, 2 when a short name is ambiguous."

    private val ref by argument(help = "Type reference to list members of.")

    private val declared by option(
        "--declared",
        help = "Only members declared on this exact type (overrides the --inherited default).",
    ).flag()

    private val inherited by option(
        "--inherited",
        help = "Include inherited members (the default; accepted for explicitness).",
    ).flag()

    private val kind by option(
        "--kind",
        help = "Member kind to list: method, field, ctor, property or all.",
    ).choice("all", "method", "field", "ctor", "property", ignoreCase = true).default("all")

    private val access by option(
        "--access",
        help = "Visibility to list: public, protected, package, private or all " +
            "(default: public + protected).",
    ).choice("public", "protected", "package", "private", "all", ignoreCase = true)

    private val staticOnly by option(
        "--static",
        help = "Only static members (mutually exclusive with --instance).",
    ).flag()

    private val instanceOnly by option(
        "--instance",
        help = "Only instance members (mutually exclusive with --static).",
    ).flag()

    private val from by option(
        "--from",
        help = "Only members inherited from a specific supertype (e.g. --from java.lang.Object).",
    )

    private val grep by option(
        "--grep",
        help = "Only members whose name matches this regex.",
    )

    private val includeSynthetic by option(
        "--include-synthetic",
        help = "Include bridge/synthetic members, hidden by default.",
    ).flag()

    private val limit by option(
        "--limit",
        help = "Maximum member rows shown (default 50); the rest become a truncation footer.",
    ).int().default(50)

    private val since by option(
        "--since",
        help = "Append the JDK release that introduced each member ('[since 11]', " +
            "'[since 9 (deprecated in 17)]'), read from the running JDK's ct.sym like `jdx since`. " +
            "Rows that are not JDK APIs are unchanged.",
    ).flag()

    private val withDoc by option(
        "--with-doc",
        help = "Include the first javadoc sentence per member.",
    ).flag()

    private val brief by option(
        "--brief",
        help = "Minimal text output: bare member rows with no group headers and no " +
            "provenance block (warnings and footers stay). Mutually exclusive with " +
            "--with-doc. Text only; --json is unaffected.",
    ).flag()

    private val maxLines by option(
        "--max-lines",
        help = "Maximum text lines shown; the rest become a continuation footer. " +
            "Text only; --json is unaffected.",
    ).int()

    private val sort by option(
        "--sort",
        help = "Row order: kind (the default, kind-then-name in linearisation order); " +
            "name (flat name-first across kinds and groups); " +
            "declaring (alphabetical by declaring type).",
    ).choice("kind", "name", "declaring", ignoreCase = true).default("kind")

    private val view by option(
        "--view",
        help = "Declaration projection: kotlin (the default, true Kotlin declarations " +
            "from @Metadata; Scala and Groovy classes print their own view) or jvm (the raw JVM projection: JVM names, hidden " +
            "Continuation params, getters/setters, mangled internal names).",
    ).choice("kotlin", "jvm", ignoreCase = true).default("kotlin")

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
        help = "Mapping file (Tiny, ProGuard, SRG/TSRG). When the type is unknown as typed, " +
            "its other-namespace names from the file are tried in file order; the answer is " +
            "the jar's own, headed by a 'mapped:' line naming the file.",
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
        val usageError = ReadCommandSupport.validateMemberFlags(
            static = staticOnly,
            instance = instanceOnly,
            grep = grep,
            withDoc = withDoc,
            sort = sort.lowercase(),
            brief = brief,
            maxLines = maxLines,
        )
        if (usageError != null) {
            val failure = JdxService.ServiceOutcome.Failure(
                ErrorResult.generic(ref, exitCode = 3, message = usageError),
            )
            ReadCommandSupport.finish(failure, "members", json, noColor, terminate)
            return
        }
        if (DaemonClient.serveWarmIfReady(
                request = DaemonClient.membersRequest(
                    ref = ref,
                    kind = kind,
                    access = access,
                    staticOnly = staticOnly,
                    instanceOnly = instanceOnly,
                    from = from,
                    grep = grep,
                    includeSynthetic = includeSynthetic,
                    limit = limit,
                    withDoc = withDoc,
                    sort = sort,
                    view = view,
                    since = since,
                    declared = declared,
                ),
                flagWorkspace = effectiveWorkspace(workspace),
                roots = WarmRoots(jars = jars, coords = coord, repos = repo, fetch = fetch, noJdk = noJdk, release = release),
                noDaemon = effectiveNoDaemon(noDaemon),
                mappings = mappings,
                printNamespace = printNamespace,
                json = json,
                terminate = terminate,
                store = store,
                getenv = getenv,
                runtimeDir = daemonRuntimeDir,
                roundTrip = daemonRoundTrip,
                brief = brief,
                warmMaxLines = maxLines,
                color = ReadCommandSupport.useColor(noColor),
            )
        ) return
        val filters = JdxService.MemberFilters(
            kind = ReadCommandSupport.kindOf(kind.lowercase()),
            access = ReadCommandSupport.accessOf(access?.lowercase()),
            staticOnly = when {
                staticOnly -> true
                instanceOnly -> false
                else -> null
            },
            fromRef = from,
            grep = grep?.let { Regex(it) },
            sort = ReadCommandSupport.sortOf(sort),
            withDoc = withDoc,
            view = ReadCommandSupport.viewOf(view),
            since = since,
        )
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
                val run = { r: String -> query(r, resolved.roots, filters, declared, includeSynthetic, limit) }
                val outcome = ReadCommandSupport.mapped(ref, mappings, printNamespace, run)
                ReadCommandSupport.finish(outcome, "members", json, noColor, terminate, maxLines, brief)
            }
            is ReadCommandSupport.RootsOrFailure.Failed ->
                ReadCommandSupport.finish(resolved.outcome, "members", json, noColor, terminate)
        }
    }
}

/**
 * `jdx outline <type>`. The *File Structure* popup: one dense line per member declared
 * on the type itself — `members --declared` under a shorter name, with the same filters.
 */
class OutlineCommand(
    private val query: MemberQuery = ::defaultMemberQuery,
    private val terminate: (Int) -> Nothing = ::exitProcess,
    private val store: WorkspaceStore = FileWorkspaceStore.system(),
    private val getenv: (String) -> String? = { name -> System.getenv(name) },
    private val discover: ProjectDiscoveryFn? = null,
    private val daemonRuntimeDir: Path? = DaemonPaths.systemSocketDir(),
    private val daemonRoundTrip: DaemonRoundTrip = defaultRoundTrip,
) : CoreCliktCommand(name = "outline") {
    override fun help(context: Context): String =
        "Outline a type: one dense line per member declared on it (never inherited " +
            "members). Same filters as members --declared. " +
            "Exits 1 when the type is unknown, 2 when a short name is ambiguous."

    private val ref by argument(help = "Type reference to outline.")

    private val kind by option(
        "--kind",
        help = "Member kind to list: method, field, ctor, property or all.",
    ).choice("all", "method", "field", "ctor", "property", ignoreCase = true).default("all")

    private val access by option(
        "--access",
        help = "Visibility to list: public, protected, package, private or all " +
            "(default: public + protected).",
    ).choice("public", "protected", "package", "private", "all", ignoreCase = true)

    private val staticOnly by option(
        "--static",
        help = "Only static members (mutually exclusive with --instance).",
    ).flag()

    private val instanceOnly by option(
        "--instance",
        help = "Only instance members (mutually exclusive with --static).",
    ).flag()

    private val from by option(
        "--from",
        help = "Only members inherited from a specific supertype (rarely useful with outline).",
    )

    private val grep by option(
        "--grep",
        help = "Only members whose name matches this regex.",
    )

    private val includeSynthetic by option(
        "--include-synthetic",
        help = "Include bridge/synthetic members, hidden by default.",
    ).flag()

    private val limit by option(
        "--limit",
        help = "Maximum member rows shown (default 50); the rest become a truncation footer.",
    ).int().default(50)

    private val since by option(
        "--since",
        help = "Append the JDK release that introduced each member ('[since 11]', " +
            "'[since 9 (deprecated in 17)]'), read from the running JDK's ct.sym like `jdx since`. " +
            "Rows that are not JDK APIs are unchanged.",
    ).flag()

    private val withDoc by option(
        "--with-doc",
        help = "Include the first javadoc sentence per member.",
    ).flag()

    private val brief by option(
        "--brief",
        help = "Minimal text output: bare member rows with no group headers and no " +
            "provenance block (warnings and footers stay). Mutually exclusive with " +
            "--with-doc. Text only; --json is unaffected.",
    ).flag()

    private val maxLines by option(
        "--max-lines",
        help = "Maximum text lines shown; the rest become a continuation footer. " +
            "Text only; --json is unaffected.",
    ).int()

    private val sort by option(
        "--sort",
        help = "Row order: kind (the default, kind-then-name in linearisation order); " +
            "name (flat name-first across kinds and groups); " +
            "declaring (alphabetical by declaring type).",
    ).choice("kind", "name", "declaring", ignoreCase = true).default("kind")

    private val view by option(
        "--view",
        help = "Declaration projection: kotlin (the default, true Kotlin declarations " +
            "from @Metadata; Scala and Groovy classes print their own view) or jvm (the raw JVM projection: JVM names, hidden " +
            "Continuation params, getters/setters, mangled internal names).",
    ).choice("kotlin", "jvm", ignoreCase = true).default("kotlin")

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
        help = "Mapping file (Tiny, ProGuard, SRG/TSRG). When the type is unknown as typed, its " +
            "other-namespace names (class and member) from the file are tried in file order; the " +
            "answer is the jar's own, headed by a 'mapped:' line naming the file. A running " +
            "daemon applies it server-side.",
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
        val usageError = ReadCommandSupport.validateMemberFlags(
            static = staticOnly,
            instance = instanceOnly,
            grep = grep,
            withDoc = withDoc,
            sort = sort.lowercase(),
            brief = brief,
            maxLines = maxLines,
        )
        if (usageError != null) {
            val failure = JdxService.ServiceOutcome.Failure(
                ErrorResult.generic(ref, exitCode = 3, message = usageError),
            )
            ReadCommandSupport.finish(failure, "outline", json, noColor, terminate)
            return
        }
        if (DaemonClient.serveWarmIfReady(
                request = DaemonClient.outlineRequest(
                    ref = ref,
                    kind = kind,
                    access = access,
                    staticOnly = staticOnly,
                    instanceOnly = instanceOnly,
                    from = from,
                    grep = grep,
                    includeSynthetic = includeSynthetic,
                    limit = limit,
                    withDoc = withDoc,
                    sort = sort,
                    view = view,
                    since = since,
                ),
                flagWorkspace = effectiveWorkspace(workspace),
                roots = WarmRoots(jars = jars, coords = coord, repos = repo, fetch = fetch, noJdk = noJdk, release = release),
                noDaemon = effectiveNoDaemon(noDaemon),
                mappings = mappings,
                printNamespace = printNamespace,
                json = json,
                terminate = terminate,
                store = store,
                getenv = getenv,
                runtimeDir = daemonRuntimeDir,
                roundTrip = daemonRoundTrip,
                brief = brief,
                warmMaxLines = maxLines,
                color = ReadCommandSupport.useColor(noColor),
            )
        ) return
        val filters = JdxService.MemberFilters(
            kind = ReadCommandSupport.kindOf(kind.lowercase()),
            access = ReadCommandSupport.accessOf(access?.lowercase()),
            staticOnly = when {
                staticOnly -> true
                instanceOnly -> false
                else -> null
            },
            fromRef = from,
            grep = grep?.let { Regex(it) },
            sort = ReadCommandSupport.sortOf(sort),
            withDoc = withDoc,
            view = ReadCommandSupport.viewOf(view),
            since = since,
        )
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
                val outcome = ReadCommandSupport.mapped(ref, mappings, printNamespace) { r ->
                    query(r, resolved.roots, filters, true, includeSynthetic, limit)
                }
                ReadCommandSupport.finish(outcome, "outline", json, noColor, terminate, maxLines, brief)
            }
            is ReadCommandSupport.RootsOrFailure.Failed ->
                ReadCommandSupport.finish(resolved.outcome, "outline", json, noColor, terminate)
        }
    }
}

package dev.jdx.index.service

import dev.jdx.core.diff.ApiSurface
import dev.jdx.core.diff.DiffScope
import dev.jdx.core.diff.FailOn
import dev.jdx.core.diff.SeverityFilter
import dev.jdx.core.mappings.DEFAULT_MAPPINGS_LIMIT
import dev.jdx.core.model.AnnotationWhere
import dev.jdx.core.model.Visibility
import dev.jdx.core.model.parseAnnotationWhere
import dev.jdx.core.render.DEFAULT_BODY_MAX_LINES
import dev.jdx.core.render.DEFAULT_CALLS_DEPTH
import dev.jdx.core.render.DEFAULT_CALLS_LIMIT
import dev.jdx.core.render.DEFAULT_DIFF_LIMIT
import dev.jdx.core.render.DEFAULT_DOC_MAX_LINES
import dev.jdx.core.render.DEFAULT_FLOW_LIMIT
import dev.jdx.core.render.DEFAULT_HIERARCHY_LIMIT
import dev.jdx.core.render.DEFAULT_MEMBER_LIMIT
import dev.jdx.core.render.DEFAULT_LITERALS_LIMIT
import dev.jdx.core.render.DEFAULT_SAMPLES_LIMIT
import dev.jdx.core.render.DEFAULT_MANIFEST_LIMIT
import dev.jdx.core.render.DEFAULT_MODULES_LIMIT
import dev.jdx.core.render.DEFAULT_RESOURCE_MAX_LINES
import dev.jdx.core.render.DEFAULT_RESOURCES_LIMIT
import dev.jdx.core.render.DEFAULT_SERVICES_LIMIT
import dev.jdx.core.render.MAX_SAMPLE_SNIPPET_LINES
import dev.jdx.core.render.DEFAULT_SEARCH_LIMIT
import dev.jdx.core.render.DEFAULT_SIGNATURE_LIMIT
import dev.jdx.core.render.DEFAULT_SOURCE_MAX_LINES
import dev.jdx.core.render.DEFAULT_TREE_DEPTH
import dev.jdx.core.render.DEFAULT_USAGES_LIMIT
import dev.jdx.core.render.ErrorResult
import dev.jdx.core.render.JsonEscape
import dev.jdx.core.render.MemberSort
import dev.jdx.core.render.TokenBudget
import dev.jdx.core.render.WarningLines
import dev.jdx.core.rpc.RpcCommand
import dev.jdx.core.rpc.RpcRequest
import dev.jdx.decompile.DecompilerId
import dev.jdx.index.mappings.MappingService
import dev.jdx.index.since.JarSince
import dev.jdx.index.since.JdkSince
import dev.jdx.sources.KotlinMode
import dev.jdx.index.cache.CacheService
import dev.jdx.index.maven.MavenCoords
import dev.jdx.index.maven.MavenResolver
import dev.jdx.index.service.JdxService.AnnotatedOptions
import dev.jdx.index.service.JdxService.ArtifactSpec
import dev.jdx.index.service.JdxService.BodyOptions
import dev.jdx.index.service.JdxService.CallOptions
import dev.jdx.index.service.JdxService.DiffOptions
import dev.jdx.index.service.JdxService.FlowOptions
import dev.jdx.index.service.JdxService.DocOptions
import dev.jdx.index.service.JdxService.HierarchyOptions
import dev.jdx.index.service.JdxService.KindFilter
import dev.jdx.index.service.JdxService.LiteralOptions
import dev.jdx.index.service.JdxService.ManifestOptions
import dev.jdx.index.service.JdxService.MemberFilters
import dev.jdx.index.service.JdxService.MemberView
import dev.jdx.index.service.JdxService.ModuleOptions
import dev.jdx.index.service.JdxService.ResourceOptions
import dev.jdx.index.service.JdxService.ServiceOptions
import dev.jdx.index.service.JdxService.RootsSpec
import dev.jdx.index.service.JdxService.SampleOptions
import dev.jdx.index.service.JdxService.SearchKindFilter
import dev.jdx.index.service.JdxService.SearchOptions
import dev.jdx.index.service.JdxService.ServiceOutcome
import dev.jdx.index.service.JdxService.SignatureOptions
import dev.jdx.index.service.JdxService.SourceOptions
import dev.jdx.index.service.JdxService.UsageKindFilter
import dev.jdx.index.service.JdxService.UsageOptions
import dev.jdx.index.workspace.FileWorkspaceStore
import dev.jdx.index.workspace.ProjectDiscovery
import dev.jdx.index.workspace.WorkspaceResolver
import dev.jdx.index.workspace.WorkspaceStore
import java.nio.file.Path
import java.nio.file.Paths

/**
 * The daemon's query dispatch (T-082): one [RpcRequest] in, one [ServiceOutcome] out.
 *
 * This is the same call the one-shot CLI makes — `JdxService.members(ref, roots, ...)` and
 * friends — so a warm answer is byte-identical to the cold one by construction
 * (`ServiceOutcome.toJson(command)` on both sides; the T-046 parity proof stays
 * structural, D-056 §1). The daemon transport (`:server`) owns framing and the
 * `health`/`version` internals; every read query lands here.
 *
 * **Param contract** (v1): param names are the CLI long-flag names without the dashes,
 * values are the flag values as text (`"true"`, `"50"` — the T-040 spelling, so the
 * T-042 CLI client forwards flags verbatim). Absent means the CLI default. Unknown
 * enum values and unparseable integers are exit-3 usage errors naming the param —
 * never a guess, never a throw ([dispatch] is total: safe to call on hostile input
 * from any thread — parsing holds no shared state).
 *
 * Per command (defaults are the CLI's):
 * - `show`: no params.
 * - `members`: `kind` (all|method|field|ctor|property), `access`
 *   (all|public|protected|package|private), `static`/`instance` (mutually exclusive),
 *   `from`, `grep`, `includeSynthetic`, `limit`, `withDoc`, `sort`
 *   (kind|name|declaring), `view` (kotlin|jvm), `declared`, `since` (JDK release per row, issue #27).
 * - `outline`: the `members` params minus `declared` (always declared-only).
 * - `body`: `context`, `lineNumbers`, `maxLines`, `withSignature`, `withDoc`,
 *   `engine` (vineflower|javap).
 * - `source`: `lines` (`A:B`), `around`, `context`, `lineNumbers`, `maxLines`,
 *   `engine` (vineflower|javap).
 * - `signature`: `includeSynthetic`, `limit`, `view` (kotlin|jvm).
 * - `doc`: `inherited`/`no-inherited` (mutually exclusive; default inherits),
 *   `raw`, `maxLines`.
 * - `search`: `kind` (all|type|class|interface|enum|record|annotation|object|
 *   companion|method|field|package|module), `regex`, `fuzzy`, `in`, `package`, `limit`.
 * - `resolve`: `limit`.
 * - `ls`: `limit` (empty query lists every package).
 * - `tree`: `depth`, `counts`, `limit` (empty query covers every artifact).
 * - `usages`: `kind` (all|call|read|write|ref|new|throw|annotation;
 *   throw reads `throws` declarations, not `ATHROW` sites),
 *   `in`, `exclude`, `limit`, `context`, `where` (comma-separated
 *   `key=value` predicates; requires `--kind annotation`, issue #26).
 * - `annotated`: always annotation kind (issue #26 dedicated command);
 *   query may be a type, annotation-use spelling, or recipe alias
 *   (`deprecated`/`forRemoval`/`test`/`bean`/…); `where`, `in`, `exclude`,
 *   `limit`, `context`.
 * - `hierarchy`: `up`, `down`, `direct`, `depth`, `in`, `exclude`, `limit`.
 * - `implementors`: `direct`, `depth`, `in`, `exclude`, `limit`.
 * - `callers`: `depth`, `in`, `exclude`, `limit`, `exact`.
 * - `calls`: `depth`, `in`, `exclude`, `externalOnly`, `limit`.
 * - `flow`: `limit` (exit rows, issue #291).
 * - `since`: reads this process's JDK `ct.sym`, never `roots` (issue #310); with `history`
 *   (one or more jar paths or directories, oldest first, separated by the platform path
 *   separator) it compares those versions of a library instead (issue #27).
 * - `samples`: `limit`, `in`, `exclude`, `preferSources`, `maxLines`.
 * - `literals`: `regex`, `ignoreCase`, `in`, `exclude`, `limit` (issue #86).
 * - `services`: optional query (empty = every registration), `regex`,
 *   `ignoreCase`, `in`, `exclude`, `limit` (issue #25).
 * - `modules`: optional query (empty = every module-info), `regex`,
 *   `ignoreCase`, `in`, `exclude`, `limit` (issue #25 module-info slice).
 * - `manifest`: optional query (empty = every attribute in section), `entries`,
 *   `regex`, `ignoreCase`, `in`, `exclude`, `limit` (issue #25; `entries=true`
 *   selects per-entry JarEntry attributes).
 * - `resources`: optional query (empty = every non-class path), `regex`,
 *   `ignoreCase`, `in`, `exclude`, `limit` (issue #25 resource-listing slice).
 * - `diff`: the query is the *old* artifact and the required `new` param the new
 *   one (a diff has two subjects; the wire has one `query` field, T-040), plus
 *   `fetch`, `repo` (comma-separated `--repo` mirrors), `visibility`
 *   (public|all), `includeSynthetic`, `severity` (all|suspicious|breaking),
 *   `failOn` (none|breaking|any), `limit`, and comma-separated `package` /
 *   `excludePackage` scope patterns and `usedBy` consumer specs (issue #338). `diff` ignores the classpath
 *   `roots` it is handed — it names its own two artifacts.
 *
 * `version`/`doctor`/`health` are transport-level (T-041): they never reach this
 * function through the daemon, and calling it directly answers exit 3 saying so.
 *
 * Warm text (T-086): when the request carries `warmText=true`, [dispatchJson]
 * answers the usual envelope plus a `"text"` field holding the plain
 * (`color=false`) rendering — `renderBriefText` when `warmBrief=true`, capped
 * via `TokenBudget.capLines` when `warmMaxLines` carries a valid `>= 0` int.
 * Requests without `warmText` are byte-identical to [ServiceOutcome.toJson],
 * so T-046 parity is untouched. The daemon has no TTY, so the wire is always
 * plain (no ANSI); the CLI adapter re-colorizes locally on a TTY (issue #17).
 * Piped warm stays byte-identical to piped cold.
 */
/**
 * Wire commands that read no classpath (`diff`, `mappings`, `since`): the daemon, HTTP, MCP
 * and `jdx batch` hand them empty roots, so they answer with no stored workspace.
 */
public val ROOTLESS_COMMANDS: Set<RpcCommand> = setOf(RpcCommand.DIFF, RpcCommand.MAPPINGS, RpcCommand.SINCE)

/** One [JdkSince] per process so its ct.sym index is read once, not per request (issue #310). */
private val sharedJdkSince: JdkSince by lazy { JdkSince() }

public fun JdxService.dispatch(request: RpcRequest, roots: RootsSpec): ServiceOutcome {
    val scope = ParamScope(request.query, request.command.wire, request.params)
    return when (request.command) {
        RpcCommand.SHOW -> show(scope.query, roots)
        RpcCommand.MEMBERS -> members(
            scope.query, roots,
            scope.memberFilters() ?: return scope.failure(),
            declaredOnly = scope.bool("declared"),
            includeSynthetic = scope.bool("includeSynthetic"),
            maxMembers = scope.int("limit", DEFAULT_MEMBER_LIMIT) ?: return scope.failure(),
        )
        RpcCommand.OUTLINE -> outline(
            scope.query, roots,
            scope.memberFilters() ?: return scope.failure(),
            includeSynthetic = scope.bool("includeSynthetic"),
            maxMembers = scope.int("limit", DEFAULT_MEMBER_LIMIT) ?: return scope.failure(),
        )
        RpcCommand.BODY -> body(
            scope.query, roots,
            BodyOptions(
                contextLines = scope.int("context", 0) ?: return scope.failure(),
                lineNumbers = scope.bool("lineNumbers"),
                maxLines = scope.int("maxLines", DEFAULT_BODY_MAX_LINES) ?: return scope.failure(),
                withSignature = scope.bool("withSignature"),
                withDoc = scope.bool("withDoc"),
                engine = if (scope.has("engine")) scope.engineOrNull() ?: return scope.failure() else null,
                kotlinMode = scope.kotlinMode() ?: return scope.failure(),
            ),
        )
        RpcCommand.SOURCE -> source(
            scope.query, roots,
            SourceOptions(
                lines = if (scope.has("lines")) scope.linesWindowOrNull() ?: return scope.failure() else null,
                aroundRef = scope.params["around"],
                contextLines = scope.int("context", 0) ?: return scope.failure(),
                lineNumbers = scope.bool("lineNumbers"),
                maxLines = scope.int("maxLines", DEFAULT_SOURCE_MAX_LINES) ?: return scope.failure(),
                engine = if (scope.has("engine")) scope.engineOrNull() ?: return scope.failure() else null,
            ),
        )
        RpcCommand.SIGNATURE -> signature(
            scope.query, roots,
            SignatureOptions(
                includeSynthetic = scope.bool("includeSynthetic"),
                maxSignatures = scope.int("limit", DEFAULT_SIGNATURE_LIMIT) ?: return scope.failure(),
                view = scope.view() ?: return scope.failure(),
            ),
        )
        RpcCommand.DOC -> doc(
            scope.query, roots,
            DocOptions(
                inherit = scope.inherit() ?: return scope.failure(),
                raw = scope.bool("raw"),
                maxLines = scope.int("maxLines", DEFAULT_DOC_MAX_LINES) ?: return scope.failure(),
            ),
        )
        RpcCommand.SEARCH -> search(
            scope.query, roots,
            SearchOptions(
                kind = scope.searchKind() ?: return scope.failure(),
                regex = scope.bool("regex"),
                fuzzy = scope.bool("fuzzy"),
                inArtifact = scope.params["in"],
                inPackage = scope.params["package"],
                limit = scope.int("limit", DEFAULT_SEARCH_LIMIT) ?: return scope.failure(),
            ),
        )
        RpcCommand.RESOLVE -> resolve(
            scope.query, roots,
            limit = scope.int("limit", DEFAULT_SEARCH_LIMIT) ?: return scope.failure(),
        )
        RpcCommand.LS -> ls(
            scope.query.ifEmpty { null }, roots,
            limit = scope.int("limit", DEFAULT_SEARCH_LIMIT) ?: return scope.failure(),
        )
        RpcCommand.TREE -> tree(
            scope.query.ifEmpty { null }, roots,
            depth = scope.int("depth", DEFAULT_TREE_DEPTH) ?: return scope.failure(),
            withCounts = scope.bool("counts"),
            limit = scope.int("limit", DEFAULT_SEARCH_LIMIT) ?: return scope.failure(),
        )
        RpcCommand.USAGES -> usages(
            scope.query, roots,
            UsageOptions(
                kind = scope.usagesKind() ?: return scope.failure(),
                inArtifact = scope.params["in"],
                exclude = scope.params["exclude"],
                limit = scope.int("limit", DEFAULT_USAGES_LIMIT) ?: return scope.failure(),
                contextLines = scope.int("context", 0) ?: return scope.failure(),
                where = scope.annotationWhere() ?: return scope.failure(),
                sites = scope.bool("sites"),
            ),
        )
        RpcCommand.ANNOTATED -> annotated(
            scope.query, roots,
            AnnotatedOptions(
                inArtifact = scope.params["in"],
                exclude = scope.params["exclude"],
                limit = scope.int("limit", DEFAULT_USAGES_LIMIT) ?: return scope.failure(),
                contextLines = scope.int("context", 0) ?: return scope.failure(),
                where = scope.annotationWhere() ?: return scope.failure(),
            ),
        )
        RpcCommand.HIERARCHY -> hierarchy(
            scope.query, roots,
            HierarchyOptions(
                up = scope.bool("up") || !scope.bool("down"),
                down = scope.bool("down") || !scope.bool("up"),
                directOnly = scope.bool("direct"),
                depth = scope.int("depth", Int.MAX_VALUE) ?: return scope.failure(),
                inArtifact = scope.params["in"],
                exclude = scope.params["exclude"],
                limit = scope.int("limit", DEFAULT_HIERARCHY_LIMIT) ?: return scope.failure(),
            ),
        )
        RpcCommand.IMPLEMENTORS -> hierarchy(
            scope.query, roots,
            HierarchyOptions(
                up = false,
                down = true,
                directOnly = scope.bool("direct"),
                depth = scope.int("depth", Int.MAX_VALUE) ?: return scope.failure(),
                inArtifact = scope.params["in"],
                exclude = scope.params["exclude"],
                limit = scope.int("limit", DEFAULT_HIERARCHY_LIMIT) ?: return scope.failure(),
            ),
        )
        RpcCommand.CALLERS -> callers(
            scope.query, roots,
            CallOptions(
                depth = scope.int("depth", DEFAULT_CALLS_DEPTH) ?: return scope.failure(),
                inArtifact = scope.params["in"],
                exclude = scope.params["exclude"],
                limit = scope.int("limit", DEFAULT_CALLS_LIMIT) ?: return scope.failure(),
                exact = scope.bool("exact"),
            ),
        )
        RpcCommand.CALLS -> calls(
            scope.query, roots,
            CallOptions(
                depth = scope.int("depth", DEFAULT_CALLS_DEPTH) ?: return scope.failure(),
                inArtifact = scope.params["in"],
                exclude = scope.params["exclude"],
                limit = scope.int("limit", DEFAULT_CALLS_LIMIT) ?: return scope.failure(),
                externalOnly = scope.bool("externalOnly"),
            ),
        )
        RpcCommand.FLOW -> flow(
            scope.query, roots,
            FlowOptions(limit = scope.int("limit", DEFAULT_FLOW_LIMIT) ?: return scope.failure()),
        )
        RpcCommand.SAMPLES -> samples(
            scope.query, roots,
            SampleOptions(
                limit = scope.int("limit", DEFAULT_SAMPLES_LIMIT) ?: return scope.failure(),
                inArtifact = scope.params["in"],
                exclude = scope.params["exclude"],
                preferSources = scope.bool("preferSources"),
                maxLines = scope.int("maxLines", MAX_SAMPLE_SNIPPET_LINES) ?: return scope.failure(),
            ),
        )
        RpcCommand.LITERALS -> literals(
            scope.query, roots,
            LiteralOptions(
                regex = scope.bool("regex"),
                ignoreCase = scope.bool("ignoreCase"),
                inArtifact = scope.params["in"],
                exclude = scope.params["exclude"],
                limit = scope.int("limit", DEFAULT_LITERALS_LIMIT) ?: return scope.failure(),
            ),
        )
        RpcCommand.SERVICES -> services(
            scope.query.ifEmpty { null }, roots,
            ServiceOptions(
                regex = scope.bool("regex"),
                ignoreCase = scope.bool("ignoreCase"),
                inArtifact = scope.params["in"],
                exclude = scope.params["exclude"],
                limit = scope.int("limit", DEFAULT_SERVICES_LIMIT) ?: return scope.failure(),
            ),
        )
        RpcCommand.MODULES -> modules(
            scope.query.ifEmpty { null }, roots,
            ModuleOptions(
                regex = scope.bool("regex"),
                ignoreCase = scope.bool("ignoreCase"),
                inArtifact = scope.params["in"],
                exclude = scope.params["exclude"],
                limit = scope.int("limit", DEFAULT_MODULES_LIMIT) ?: return scope.failure(),
            ),
        )
        RpcCommand.MANIFEST -> manifest(
            scope.query.ifEmpty { null }, roots,
            ManifestOptions(
                regex = scope.bool("regex"),
                ignoreCase = scope.bool("ignoreCase"),
                inArtifact = scope.params["in"],
                exclude = scope.params["exclude"],
                limit = scope.int("limit", DEFAULT_MANIFEST_LIMIT) ?: return scope.failure(),
                entries = scope.bool("entries"),
            ),
        )
        RpcCommand.RESOURCES -> resources(
            scope.query.ifEmpty { null }, roots,
            ResourceOptions(
                regex = scope.bool("regex"),
                ignoreCase = scope.bool("ignoreCase"),
                inArtifact = scope.params["in"],
                exclude = scope.params["exclude"],
                limit = scope.int("limit", DEFAULT_RESOURCES_LIMIT) ?: return scope.failure(),
                cat = scope.bool("cat"),
                maxLines = scope.int("maxLines", DEFAULT_RESOURCE_MAX_LINES) ?: return scope.failure(),
                check = scope.bool("check"),
            ),
        )
        RpcCommand.DIFF -> diff(
            old = ArtifactSpec(
                spec = scope.query,
                allowFetch = scope.bool("fetch"),
                repos = scope.repos(),
            ),
            new = ArtifactSpec(
                spec = scope.requiredParam("new") ?: return scope.failure(),
                allowFetch = scope.bool("fetch"),
                repos = scope.repos(),
            ),
            options = DiffOptions(
                visibility = scope.diffVisibility() ?: return scope.failure(),
                includeSynthetic = scope.bool("includeSynthetic"),
                severityFilter = scope.severityFilter() ?: return scope.failure(),
                failOn = scope.failOn() ?: return scope.failure(),
                maxFindings = scope.int("limit", DEFAULT_DIFF_LIMIT) ?: return scope.failure(),
                scope = DiffScope(
                    packages = scope.csv("package"),
                    excludePackages = scope.csv("excludePackage"),
                ),
                usedBy = scope.csv("usedBy"),
            ),
            // `roots` is intentionally not passed on: a diff names its own two
            // artifacts and reads nothing else, so a classpath (and the JDK in
            // it) could only add the same noise to both sides of the report.
        )
        // Reads the named mapping file only; `roots` is not used (see daemonRoots).
        RpcCommand.MAPPINGS -> when (
            val outcome = MappingService.lookup(
                query = scope.query,
                mappingFile = scope.mappingFile() ?: return scope.failure(),
                from = scope.params["from"]?.trim()?.ifEmpty { null },
                to = scope.params["to"]?.trim()?.ifEmpty { null },
                limit = scope.int("limit", DEFAULT_MAPPINGS_LIMIT) ?: return scope.failure(),
            )
        ) {
            is MappingService.Outcome.Found -> ServiceOutcome.Mappings(outcome.listing)
            is MappingService.Outcome.Failure -> ServiceOutcome.Failure(outcome.error)
        }
        // Reads this process's JDK ct.sym only; `roots` is not used (see daemonRoots, issue #310).
        RpcCommand.SINCE -> {
            // `history` (issue #27): the library's jars oldest first, path-separator separated.
            val history = scope.params["history"]?.split(java.io.File.pathSeparatorChar)?.map { it.trim() }?.filter { it.isNotEmpty() }
            if (history.isNullOrEmpty()) {
                when (val outcome = sharedJdkSince.query(scope.query)) {
                    is JdkSince.Outcome.Found -> ServiceOutcome.Since(outcome)
                    is JdkSince.Outcome.Failure -> ServiceOutcome.Failure(outcome.error)
                }
            } else {
                val versions = JarSince.versionsOf(history.map { java.nio.file.Path.of(it) })
                when (val outcome = JarSince(versions).query(scope.query)) {
                    is JarSince.Outcome.Found -> ServiceOutcome.LibrarySince(outcome)
                    is JarSince.Outcome.Failure -> ServiceOutcome.Failure(outcome.error)
                }
            }
        }
        RpcCommand.VERSION, RpcCommand.DOCTOR, RpcCommand.HEALTH ->
            ServiceOutcome.Failure(
                ErrorResult.generic(
                    scope.query, exitCode = 3,
                    message = "usage error: '${request.command.wire}' is answered by the daemon transport, not the query dispatch",
                ),
            )
    }
}

/**
 * The daemon's serialised answer (T-086): [dispatch] plus the envelope bytes.
 *
 * Without `warmText=true` this is exactly `outcome.toJson(wire)`; with it, a
 * `"text"` field is injected before `"warnings"` (last occurrence, so a result
 * payload that happens to contain the marker cannot misplace it). Never throws:
 * an uninjectable envelope (no `warnings` marker) returns unmodified rather
 * than failing the query.
 */
public fun JdxService.dispatchJson(request: RpcRequest, roots: RootsSpec): String {
    val outcome = dispatch(request, roots)
    return outcome.toJsonWithWarmText(request.command.wire, request.params)
}

/**
 * Serialises [this] outcome, injecting the plain-text rendering as `"text"`
 * when [params] carries `warmText=true`. Presentation-only params (`warmBrief`,
 * `warmMaxLines`) affect the text alone; `--json` bytes without `warmText`
 * are byte-identical to [ServiceOutcome.toJson].
 *
 * The injected `"text"` is the answer body only: `warning …` lines are peeled
 * before any `warmMaxLines` cap (issue #86), matching cold stdout. Full
 * warnings stay in the envelope `warnings` array for the client to print on
 * stderr.
 */
public fun JdxService.ServiceOutcome.toJsonWithWarmText(command: String, params: Map<String, String>): String {
    val json = this.toJson(command)
    if (!params["warmText"].equals("true", ignoreCase = true)) return json
    val base = if (params["warmBrief"].equals("true", ignoreCase = true)) {
        this.renderBriefText(false)
    } else {
        this.renderText(false)
    }
    // Peel warnings before the line budget (issue #86): cold text does the same
    // in ReadCommandSupport.finish, so warm `"text"` stays byte-identical to
    // cold stdout. Full warnings remain in the envelope `warnings` array.
    val answer = WarningLines.answerOnly(base)
    val text = params["warmMaxLines"]?.toIntOrNull()?.takeIf { it >= 0 }
        ?.let { TokenBudget.capLines(answer, it) }
        ?: answer
    return injectWarmText(json, text)
}

/** Inserts `"text"` before the trailing `"warnings"` field; no marker returns [json] unchanged. */
internal fun injectWarmText(json: String, text: String): String {
    val marker = ",\"warnings\":"
    val index = json.lastIndexOf(marker)
    if (index < 0) return json
    return json.substring(0, index) + ",\"text\":" + JsonEscape.quote(text) + json.substring(index)
}

/**
 * The two ways daemon root resolution ends: roots to query with, or an exit-coded
 * outcome to serialise instead of querying (mirroring `ReadCommandSupport`).
 */
public sealed interface DaemonRoots {
    /** Resolution succeeded — query with these roots. */
    public data class Ready(val roots: RootsSpec) : DaemonRoots

    /** Resolution failed — serialise this instead of querying. */
    public data class Failed(val outcome: ServiceOutcome.Failure) : DaemonRoots
}

/**
 * Exit-5 text for a stored workspace coordinate the warm path cannot resolve
 * (issue #18). The daemon never fetches, so the cold "Re-run with --fetch" hint
 * is wrong here: name cold priming (or explicit `--jars`) instead. Keep exit 5.
 * Hermetic: no absolute cache paths — agents copy the fix, not a machine path.
 */
internal fun daemonCoordReadError(failed: MavenResolver.ResolveAllOutcome.Failed): String {
    if (!failed.fetchHint) return "artifact read error: ${failed.message}"
    return "artifact read error: Maven coordinate '${failed.coordinateText}' is not in " +
        "the local caches. The daemon never fetches; run once cold with --fetch to " +
        "populate ~/.gradle/caches or ~/.m2, or use explicit --jars"
}

/**
 * Optional roots an MCP call adds on top of the stored workspace (issue #20).
 *
 * Defaults leave [JdxService.daemonRoots] byte-identical to the workspace-only
 * daemon and HTTP path. The unix-socket daemon and `jdx serve` pass nothing
 * here: they still serve the stored workspace only, and they still never fetch.
 *
 * [jars] and [coords] mirror CLI `--jars` and `--coord`. Coordinates resolve
 * from the local caches only — [allowFetch][JdxService.RootsSpec.allowFetch]
 * stays false (issue #18). A missing coordinate is exit 5 naming a cold
 * `--fetch` prime, not a download.
 *
 * [discover] mirrors project auto-discovery, and only as a stand-in for a
 * workspace that is not there. A workspace that loads still wins.
 * [allowMissingWorkspace] is the MCP rule for "this call did not name a
 * workspace": explicit jars, coordinates, or discovery may answer instead of
 * exit 4. An explicit workspace name that does not exist stays exit 4, jars
 * or not — the same as CLI `-w missing --jars …`.
 */
public data class ExplicitRoots(
    public val jars: List<String> = emptyList(),
    public val coords: List<String> = emptyList(),
    public val discover: Boolean = false,
    public val allowMissingWorkspace: Boolean = false,
    public val workingDir: Path = Paths.get(""),
    public val cacheBase: Path? = null,
    public val gradleFilesRoot: Path? = null,
    public val m2Repo: Path? = null,
)

/**
 * Resolves the roots the daemon serves for one named workspace (T-082): the stored
 * workspace's jars plus its coordinates (local caches only — the daemon never
 * fetches, so stored `--repo` mirrors are inert here), its `srcs`, and the JDK
 * unless switched off. This is `-w <name>` semantics exactly: a missing workspace
 * reads as exit 4 naming the fix, like the one-shot CLI — never a silent fallback
 * to other roots. Call per request (not per start), so `ws create` while the daemon
 * runs is picked up. Never throws.
 *
 * [command] is the request being served, and exists for one reason: a `diff`
 * names the two artifacts it compares and resolves them itself, so classpath
 * resolution is a no-op for it. Without this short-circuit `diff` over MCP or
 * HTTP would exit 4 whenever no workspace is selected — the *most common* way to
 * ask for it ("compare these two jars"). An empty [RootsSpec] is exactly what
 * `diff` ignores, so nothing is lost by answering it with one. `null` (the
 * default) keeps every other command's behaviour byte-identical to before.
 *
 * [explicit] is the MCP extension (issue #20). Empty defaults — what the unix
 * daemon and HTTP server pass — keep the paragraph above true.
 */
public fun JdxService.daemonRoots(
    workspace: String,
    query: String,
    store: WorkspaceStore = FileWorkspaceStore.system(),
    command: RpcCommand? = null,
    explicit: ExplicitRoots = ExplicitRoots(),
): DaemonRoots {
    // `diff` names its own artifacts, `mappings` reads one mapping file and `since` reads the
    // JDK's ct.sym (issue #310): none of them needs a classpath.
    if (command in ROOTLESS_COMMANDS) return DaemonRoots.Ready(RootsSpec())
    val explicitJars = explicit.jars.map { it.trim() }.filter { it.isNotEmpty() }
    val explicitCoords = explicit.coords.map { it.trim() }.filter { it.isNotEmpty() }
    for (text in explicitCoords) {
        if (MavenCoords.parse(text) == null) {
            return DaemonRoots.Failed(
                ServiceOutcome.Failure(
                    ErrorResult.generic(
                        query,
                        exitCode = 3,
                        message = "usage error: ${MavenCoords.invalidReason(text)}",
                    ),
                ),
            )
        }
    }
    val resolved = WorkspaceResolver.resolve(
        flagWorkspace = workspace,
        loadWorkspace = store::load,
        listNames = {
            try {
                store.listNames()
            } catch (_: Exception) {
                emptyList()
            }
        },
    )
    return when (resolved) {
        is WorkspaceResolver.Result.success ->
            workspaceReady(query, resolved.value, explicitJars, explicitCoords)
        is WorkspaceResolver.Result.failure -> {
            val standAlone = explicit.allowMissingWorkspace &&
                (explicitJars.isNotEmpty() || explicitCoords.isNotEmpty() || explicit.discover)
            // Only a missing name can fall through. A corrupt file or an illegal
            // name is still exit 4 with the resolver's own message.
            if (!standAlone || !resolved.error.message.startsWith("no such workspace ")) {
                missingWorkspace(query, resolved.error.message)
            } else {
                standAloneRoots(query, explicit, explicitJars, explicitCoords, resolved.error.message)
            }
        }
    }
}

/** Stored workspace plus explicit jars and coordinates in CLI merge order. */
private fun workspaceReady(
    query: String,
    value: WorkspaceResolver.ResolvedRoots,
    explicitJars: List<String>,
    explicitCoords: List<String>,
): DaemonRoots {
    // No explicit roots: one resolve of the stored coordinates, same shape as
    // before issue #20. A new branch here would change jar order or the
    // function identity inside RootsSpec.
    if (explicitJars.isEmpty() && explicitCoords.isEmpty()) {
        return when (val coords = MavenResolver.resolveAll(value.coords, allowFetch = false)) {
            is MavenResolver.ResolveAllOutcome.Ok -> DaemonRoots.Ready(
                RootsSpec(
                    jarSpecs = value.jarSpecs + coords.artifacts.map { it.binaryJar.toString() },
                    includeJdk = value.includeJdk,
                    extraWarnings = value.warnings,
                    allowFetch = false,
                    srcSpecs = value.srcSpecs,
                ),
            )
            is MavenResolver.ResolveAllOutcome.Failed -> coordFailure(query, coords)
        }
    }
    val front = when (val coords = MavenResolver.resolveAll(explicitCoords, allowFetch = false)) {
        is MavenResolver.ResolveAllOutcome.Ok -> coords.artifacts.map { it.binaryJar.toString() }
        is MavenResolver.ResolveAllOutcome.Failed -> return coordFailure(query, coords)
    }
    val stored = when (val coords = MavenResolver.resolveAll(value.coords, allowFetch = false)) {
        is MavenResolver.ResolveAllOutcome.Ok -> coords.artifacts.map { it.binaryJar.toString() }
        is MavenResolver.ResolveAllOutcome.Failed -> return coordFailure(query, coords)
    }
    return DaemonRoots.Ready(
        RootsSpec(
            // CLI order: explicit --jars, explicit --coord jars, workspace jars, stored coords.
            jarSpecs = explicitJars + front + value.jarSpecs + stored,
            includeJdk = value.includeJdk,
            extraWarnings = value.warnings,
            allowFetch = false,
            srcSpecs = value.srcSpecs,
        ),
    )
}

/**
 * Answers from explicit jars, explicit coordinates, and (when asked) the
 * project that encloses [ExplicitRoots.workingDir]. The JDK stays included,
 * matching a CLI invocation with no `--no-jdk` and no workspace.
 */
private fun standAloneRoots(
    query: String,
    explicit: ExplicitRoots,
    explicitJars: List<String>,
    explicitCoords: List<String>,
    missingMessage: String,
): DaemonRoots {
    val discovered = if (explicit.discover) {
        val cache = explicit.cacheBase ?: CacheService.defaultCacheRoot().resolve("auto")
        val gradle = explicit.gradleFilesRoot ?: defaultGradleFilesRoot()
        val m2 = explicit.m2Repo ?: defaultM2Repo()
        ProjectDiscovery.discoverQueryRoots(
            explicit.workingDir.toAbsolutePath(),
            cache,
            gradle,
            m2,
        )
    } else {
        null
    }
    if (discovered == null && explicitJars.isEmpty() && explicitCoords.isEmpty()) {
        val extra = if (explicit.discover) {
            " Project auto-discovery from the working directory found no Gradle or Maven project."
        } else {
            ""
        }
        return missingWorkspace(query, missingMessage + extra)
    }
    val coordJars = when (val coords = MavenResolver.resolveAll(explicitCoords, allowFetch = false)) {
        is MavenResolver.ResolveAllOutcome.Ok -> coords.artifacts.map { it.binaryJar.toString() }
        is MavenResolver.ResolveAllOutcome.Failed -> return coordFailure(query, coords)
    }
    return DaemonRoots.Ready(
        RootsSpec(
            jarSpecs = explicitJars + coordJars + (discovered?.jars ?: emptyList()),
            includeJdk = true,
            extraWarnings = ProjectDiscovery.warningsBeside(
                discovered?.warnings ?: emptyList(),
                hasExplicitRoots = explicitJars.isNotEmpty() || explicitCoords.isNotEmpty(),
            ),
            allowFetch = false,
        ),
    )
}

private fun coordFailure(query: String, failed: MavenResolver.ResolveAllOutcome.Failed): DaemonRoots =
    DaemonRoots.Failed(
        ServiceOutcome.Failure(
            ErrorResult.generic(query, exitCode = 5, message = daemonCoordReadError(failed)),
        ),
    )

private fun missingWorkspace(query: String, message: String): DaemonRoots =
    DaemonRoots.Failed(
        ServiceOutcome.Failure(
            ErrorResult.generic(query, exitCode = 4, message = message),
        ),
    )

/** `~/.gradle/caches/modules-2/files-2.1`, or null when `user.home` cannot be read. */
private fun defaultGradleFilesRoot(): Path? = runCatching {
    Paths.get(System.getProperty("user.home")).resolve(".gradle/caches/modules-2/files-2.1")
}.getOrNull()

/** `~/.m2/repository`, or null when `user.home` cannot be read. */
private fun defaultM2Repo(): Path? = runCatching {
    Paths.get(System.getProperty("user.home")).resolve(".m2/repository")
}.getOrNull()

// -- param parsing (per-call scope; no shared state, so concurrent dispatches are safe) ---

/**
 * One request's view over its raw params: typed accessors that record an exit-3
 * [ServiceOutcome.Failure] instead of throwing. A fresh scope per [dispatch] call,
 * so concurrent daemon connections never share parse state.
 */
private class ParamScope(
    val query: String,
    val commandWire: String,
    val params: Map<String, String>,
) {
    private var failure: ServiceOutcome.Failure? = null

    /** The recorded failure. Callers use `… ?: return scope.failure()` after each accessor. */
    fun failure(): ServiceOutcome.Failure =
        failure ?: ServiceOutcome.Failure(ErrorResult.generic(query, exitCode = 3, message = "usage error"))

    private fun fail(message: String) {
        if (failure == null) {
            failure = ServiceOutcome.Failure(ErrorResult.generic(query, exitCode = 3, message = message))
        }
    }

    /** `"true"` (any case) is true; absent and anything else is false — the CLI flag spelling. */
    fun bool(name: String): Boolean = params[name]?.equals("true", ignoreCase = true) == true

    /** An integer param, or the default when absent; unparseable records the usage error. */
    fun int(name: String, default: Int): Int? {
        val raw = params[name] ?: return default
        return raw.toIntOrNull() ?: run {
            fail("usage error: --$name must be an integer, got '$raw'")
            null
        }
    }

    fun memberFilters(): MemberFilters? {
        if (bool("static") && bool("instance")) {
            fail("usage error: --static and --instance are mutually exclusive")
            return null
        }
        val grep = params["grep"]?.let { raw ->
            try {
                Regex(raw)
            } catch (e: Exception) {
                fail("usage error: invalid --grep regex '$raw': ${e.message}")
                return null
            }
        }
        return MemberFilters(
            kind = when (params["kind"]?.lowercase()) {
                null, "all" -> KindFilter.ALL
                "method" -> KindFilter.METHOD
                "field" -> KindFilter.FIELD
                "ctor" -> KindFilter.CTOR
                "property" -> KindFilter.PROPERTY
                else -> {
                    fail("usage error: --kind '${params["kind"]}' is not valid for $commandWire (expected all|method|field|ctor|property)")
                    return null
                }
            },
            access = when (params["access"]?.lowercase()) {
                null -> null
                "all" -> setOf(Visibility.PUBLIC, Visibility.PROTECTED, Visibility.PACKAGE_PRIVATE, Visibility.PRIVATE)
                "public" -> setOf(Visibility.PUBLIC)
                "protected" -> setOf(Visibility.PROTECTED)
                "package" -> setOf(Visibility.PACKAGE_PRIVATE)
                "private" -> setOf(Visibility.PRIVATE)
                else -> {
                    fail("usage error: --access '${params["access"]}' is not valid for $commandWire (expected all|public|protected|package|private)")
                    return null
                }
            },
            staticOnly = when {
                bool("static") -> true
                bool("instance") -> false
                else -> null
            },
            fromRef = params["from"],
            grep = grep,
            sort = when (params["sort"]?.lowercase()) {
                null, "kind" -> MemberSort.KIND
                "name" -> MemberSort.NAME
                "declaring" -> MemberSort.DECLARING
                else -> {
                    fail("usage error: --sort '${params["sort"]}' is not valid for $commandWire (expected kind|name|declaring)")
                    return null
                }
            },
            withDoc = bool("withDoc"),
            view = view() ?: return null,
            since = bool("since"),
        )
    }

    fun view(): MemberView? =
        when (params["view"]?.lowercase()) {
            null, "kotlin" -> MemberView.KOTLIN
            "jvm" -> MemberView.JVM
            else -> {
                fail("usage error: --view '${params["view"]}' is not valid for $commandWire (expected kotlin|jvm)")
                null
            }
        }

    /** Whether the request carried this param at all (absent means the CLI default). */
    fun has(name: String): Boolean = name in params

    /**
     * A required text param. Absent or blank records the usage error naming the
     * CLI flag: a diff has two subjects and inventing a default for the missing
     * one would silently compare an artifact against nothing.
     */
    /** The required `mappings` file param as a path; an unparseable path is a usage error. */
    fun mappingFile(): Path? {
        val raw = requiredParam("mappings") ?: return null
        return try {
            Path.of(raw)
        } catch (e: java.nio.file.InvalidPathException) {
            fail("usage error: --mappings is not a valid path: ${e.reason}")
            null
        }
    }

    fun requiredParam(name: String): String? {
        val raw = params[name]?.trim()
        if (raw.isNullOrEmpty()) {
            fail("usage error: --$name is required for $commandWire")
            return null
        }
        return raw
    }

    /**
     * The `--repo` mirrors, in flag order. The wire carries one text value per
     * param name (T-040), so a repeatable flag arrives comma-separated; entries
     * are trimmed and blanks dropped. That split is wire grammar, not a product
     * rule — nothing else in `jdx` treats a comma inside a URL specially.
     */
    fun repos(): List<String> = csv("repo")

    /** A comma-separated list parameter (the wire form of a repeatable flag). */
    fun csv(name: String): List<String> = (params[name] ?: "")
        .split(",")
        .map { it.trim() }
        .filter { it.isNotEmpty() }

    /** `--visibility` for `diff`; an unknown value is a usage error, never a guess. */
    fun diffVisibility(): ApiSurface? =
        enumParam("visibility", "visibility", ApiSurface.PUBLIC, ApiSurface::fromFlag)

    /** `--severity` for `diff`; an unknown value is a usage error, never a guess. */
    fun severityFilter(): SeverityFilter? =
        enumParam("severity", "severity", SeverityFilter.ALL, SeverityFilter::fromFlag)

    /** `--fail-on` for `diff`; an unknown value is a usage error, never a guess. */
    fun failOn(): FailOn? = enumParam("failOn", "fail-on", FailOn.NONE, FailOn::fromFlag)

    /**
     * One enum-valued param, resolved through its own `fromFlag` so the accepted
     * spellings live with the enum (CONTRIBUTING: no logic in adapters). [wire]
     * is the param name; [flag] is the CLI spelling used in the message, because
     * that is what the caller typed and what it must retype.
     */
    private inline fun <E> enumParam(
        wire: String,
        flag: String,
        default: E,
        fromFlag: (String) -> E?,
    ): E? {
        val raw = params[wire] ?: return default
        return fromFlag(raw) ?: run {
            fail("usage error: --$flag '$raw' is not valid for $commandWire")
            null
        }
    }

    /** Absent or `psi` keeps the sidecar ladder. Unknown values are a usage error. */
    fun kotlinMode(): KotlinMode? {
        val raw = params["kotlinMode"] ?: return KotlinMode.PSI
        return KotlinMode.fromFlag(raw) ?: run {
            fail("usage error: --kotlin-mode '$raw' is not valid (psi|lexer|auto)")
            null
        }
    }

    /** `null` means the ladder default (paired sources first); unknown engines fail. */
    fun engineOrNull(): DecompilerId? {
        return when (params["engine"]?.lowercase()) {
            null -> null
            "vineflower" -> DecompilerId.VINEFLOWER
            "javap" -> DecompilerId.JAVAP
            else -> {
                fail("usage error: --engine ${params["engine"]} is not a known engine (vineflower|javap)")
                null
            }
        }
    }

    fun inherit(): Boolean? {
        if (bool("inherited") && bool("no-inherited")) {
            fail("usage error: --inherited and --no-inherited are mutually exclusive")
            return null
        }
        return !bool("no-inherited")
    }

    fun searchKind(): SearchKindFilter? =
        when (params["kind"]?.lowercase()) {
            null, "all" -> SearchKindFilter.ALL
            "type" -> SearchKindFilter.TYPE
            "class" -> SearchKindFilter.CLASS
            "interface" -> SearchKindFilter.INTERFACE
            "enum" -> SearchKindFilter.ENUM
            "record" -> SearchKindFilter.RECORD
            "annotation" -> SearchKindFilter.ANNOTATION
            "object" -> SearchKindFilter.OBJECT
            "companion" -> SearchKindFilter.COMPANION
            "method" -> SearchKindFilter.METHOD
            "field" -> SearchKindFilter.FIELD
            "package" -> SearchKindFilter.PACKAGE
            "module" -> SearchKindFilter.MODULE
            else -> {
                fail("usage error: --kind '${params["kind"]}' is not valid for search (expected all|type|class|interface|enum|record|annotation|object|companion|method|field|package|module)")
                null
            }
        }

    fun usagesKind(): UsageKindFilter? =
        when (params["kind"]?.lowercase()) {
            null, "all" -> UsageKindFilter.ALL
            "call" -> UsageKindFilter.CALL
            "read" -> UsageKindFilter.READ
            "write" -> UsageKindFilter.WRITE
            "ref" -> UsageKindFilter.REF
            "impl" -> UsageKindFilter.IMPL
            "override" -> UsageKindFilter.OVERRIDE
            "new" -> UsageKindFilter.NEW
            "throw" -> UsageKindFilter.THROW
            "annotation" -> UsageKindFilter.ANNOTATION
            else -> {
                fail("usage error: --kind '${params["kind"]}' is not valid for usages (expected all|call|read|write|ref|new|throw|annotation)")
                null
            }
        }

    /**
     * Comma-separated `--where key=value` clauses (issue #26). Empty/absent
     * means no value filter. A malformed clause records the usage error and
     * returns null so the dispatch exits 3 without guessing.
     */
    fun annotationWhere(): List<AnnotationWhere>? {
        val raw = params["where"] ?: return emptyList()
        if (raw.isBlank()) return emptyList()
        val clauses = mutableListOf<AnnotationWhere>()
        for (part in raw.split(",")) {
            val trimmed = part.trim()
            if (trimmed.isEmpty()) continue
            val parsed = parseAnnotationWhere(trimmed)
            if (parsed.isFailure) {
                fail(parsed.exceptionOrNull()!!.message!!)
                return null
            }
            clauses.add(parsed.getOrThrow())
        }
        return clauses
    }

    /**
     * The `source` `lines` (`A:B`) window. Callers check [has] first: absent reads as
     * the whole-file default, while a present but misshapen window records the usage
     * error (mirroring the CLI's `--lines` validation).
     */
    fun linesWindowOrNull(): Pair<Int, Int>? {
        val text = params["lines"] ?: return null
        val parts = text.trim().split(":")
        val first = parts.getOrNull(0)?.trim()?.toIntOrNull()
        val second = parts.getOrNull(1)?.trim()?.toIntOrNull()
        if (parts.size != 2 || first == null || second == null || first < 1 || second < first) {
            fail("usage error: --lines must be A:B with 1 <= A <= B, got '$text'")
            return null
        }
        return first to second
    }
}

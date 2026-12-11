package dev.jdx.cli

import com.github.ajalt.clikt.core.CoreCliktCommand
import dev.jdx.core.render.Ansi
import dev.jdx.core.render.WarningLines
import dev.jdx.core.rpc.RpcCommand
import dev.jdx.core.rpc.RpcRequest
import dev.jdx.index.workspace.WorkspaceStore
import dev.jdx.server.DaemonPaths
import dev.jdx.server.DaemonProbe
import java.nio.file.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The transparent CLI daemon client (T-042; PROPOSAL.md §14.1).
 *
 * One-shot CLI forwards its T-040 request to a running daemon when the socket
 * answers, else runs in-process. Failure to reach the daemon degrades to
 * in-process, never an error. `--no-daemon` forces in-process.
 *
 * Thin by rule (D-004): this file owns transport (socket location, round-trip,
 * envelope exit-code parsing) plus the flag→param builders (flag names without
 * dashes, text values — the D-058 contract, so flags forward verbatim).
 * Behaviour stays in `JdxService` on both sides.
 *
 * v1 scope (D-059, lifted by T-086): `--json` queries go warm verbatim and
 * text queries go warm via the server-rendered `"text"` envelope field
 * (always plain on the wire — the daemon has no TTY; issue #17). The CLI
 * adapter re-colorizes that plain text locally when [serveWarmIfReady]'s
 * `color` is true (same gate as cold: TTY and not `--no-color`), so piped
 * warm stays byte-identical to piped cold while a TTY gets the bold-header
 * pass. Warnings peel to stderr like cold text (issue #86). A
 * missing/unreachable daemon, a usage error, explicit root overrides, or a
 * daemon that answers without the `text` field (pre-T-086) all read as
 * "run in-process".
 */
public object DaemonClient {
    private val lenientJson: Json = Json { ignoreUnknownKeys = true }

    /**
     * The answer when the daemon served the query: the raw envelope line to
     * print verbatim (byte-identical to the in-process `--json` bytes, D-056
     * §1) plus the process exit code parsed out of it.
     */
    public data class WarmHit(val line: String, val exitCode: Int)

    /**
     * The answer when the daemon served a text query: the server-rendered
     * plain answer text (warnings already peeled, issue #86), the process
     * exit code, and the envelope's warning lines for stderr (capped like
     * cold text).
     */
    public data class WarmTextHit(
        val text: String,
        val exitCode: Int,
        val warningLines: List<String> = emptyList(),
    )

    /**
     * Decides whether this query may leave the process. Every clause is a
     * correctness guard, not an optimisation:
     *
     * - `noDaemon` — the user forced in-process.
     * - explicit roots (`jars`, `coords`, `repos`, `fetch`, `srcs`, `noJdk`) —
     *   the daemon serves its stored workspace only (D-058 §3); anything the
     *   caller added or removed would answer about different roots.
     * - no named workspace — auto-discovered project roots have no daemon
     *   socket; only `-w`/`JDX_WORKSPACE`/`jdx ws use` selections do.
     * - no runtime dir — the per-OS socket dir always resolves in production
     *   (D-044 fallback); null only when a test injects no environment.
     *
     * Both `--json` and text may go warm (T-086): the JSON path prints the
     * envelope verbatim, the text path prints the server-rendered `"text"`
     * field. Presentation-only flags (`brief`, `warmMaxLines`) ride the
     * request as `warmBrief`/`warmMaxLines` params.
     */
    public fun shouldAttempt(
        noDaemon: Boolean,
        json: Boolean,
        roots: WarmRoots,
        workspaceName: String?,
        runtimeDir: Path?,
    ): Boolean {
        if (noDaemon) return false
        if (roots.hasExplicitRoots()) return false
        if (workspaceName.isNullOrBlank()) return false
        if (runtimeDir == null) return false
        return true
    }

    /**
     * Forwards [request] to the daemon at [socketPath], or returns `null` when
     * the query must run in-process instead. `null` covers every failure: no
     * daemon, version mismatch, truncated write, an envelope for a different
     * command/query — never an error, never a throw.
     */
    public fun tryWarm(
        request: RpcRequest,
        socketPath: Path,
        roundTrip: DaemonRoundTrip = defaultRoundTrip,
    ): WarmHit? {
        val line = runCatching { roundTrip(socketPath, request) }.getOrNull() ?: return null
        val code = parseExitCode(line, request.command.wire) ?: return null
        return WarmHit(line, code)
    }

    /**
     * Prints the warm envelope and maps its exit code, returning `true` when
     * the caller must stop (warm served). Returns `false` when the caller must
     * run in-process instead. Never throws for any input — a refusal here is
     * routine, not an error.
     *
     * When [json] is true the envelope line prints verbatim; otherwise the
     * server-rendered `"text"` field prints (T-086). [brief] and
     * [warmMaxLines] are the text-only presentation flags (`members`/`outline`
     * `--brief`/`--max-lines`); every other text-affecting flag already rides
     * the request as a query param.
     *
     * [color] is the CLI-side ANSI gate (issue #17): the daemon always sends
     * plain text; when true this adapter runs [Ansi.colorizeListing] before
     * printing so a TTY matches cold. Piped/`--no-color` callers pass false
     * and stay byte-identical to the wire. JSON is never colourised.
     *
     * [mappings] is the ref commands' `--mappings` file (issue #24). It rides
     * the request as an absolute `mappings` param and the daemon runs the
     * query through `MappedQuery` server-side. A file that is not a readable
     * regular file stays in-process (the cold path owns that error), and a
     * warm exit 1 also re-runs in-process: a daemon older than this change
     * ignores the param and answers as typed, so its miss is not trusted.
     *
     * [printNamespace] (`--print-namespace`, issue #286) rides along as a
     * `printNamespace` param next to `mappings`. Without [mappings] the query
     * stays in-process (the cold path owns that usage error), and a warm answer
     * that lacks the `names` note (a daemon older than this change) is re-run
     * in-process too.
     */
    public fun serveWarmIfReady(
        request: RpcRequest,
        flagWorkspace: String?,
        roots: WarmRoots,
        noDaemon: Boolean,
        json: Boolean,
        terminate: (Int) -> Nothing,
        store: WorkspaceStore,
        getenv: (String) -> String?,
        runtimeDir: Path?,
        roundTrip: DaemonRoundTrip = defaultRoundTrip,
        printer: (String) -> Unit = ::println,
        errPrinter: (String) -> Unit = System.err::println,
        brief: Boolean = false,
        warmMaxLines: Int? = null,
        color: Boolean = false,
        mappings: String? = null,
        printNamespace: String? = null,
    ): Boolean {
        if (printNamespace != null && mappings == null) return false
        val workspaceName = workspaceNameForDaemon(flagWorkspace, getenv, store)
        if (!shouldAttempt(noDaemon, json, roots, workspaceName, runtimeDir)) return false
        val socket = DaemonPaths.socketPathIn(runtimeDir!!, workspaceName!!.trim())
        val request = if (mappings == null) {
            request
        } else {
            val file = mappingFileForDaemon(mappings) ?: return false
            request.copy(
                params = request.params + ("mappings" to file) +
                    (if (printNamespace != null) mapOf(PRINT_NAMESPACE_PARAM to printNamespace) else emptyMap()),
            )
        }
        val mapped = mappings != null
        if (json) {
            val hit = tryWarm(request, socket, roundTrip) ?: return false
            if (mapped && hit.exitCode == 1) return false
            if (printNamespace != null && hit.exitCode == 0 && "\"names\":{" !in hit.line) return false
            printer(hit.line)
            if (hit.exitCode != 0) terminate(hit.exitCode)
            return true
        }
        val textRequest = request.copy(
            params = request.params + buildMap {
                put("warmText", "true")
                if (brief) put("warmBrief", "true")
                if (warmMaxLines != null) put("warmMaxLines", warmMaxLines.toString())
            },
        )
        val hit = tryWarmText(textRequest, socket, roundTrip) ?: return false
        if (mapped && hit.exitCode == 1) return false
        if (printNamespace != null && hit.exitCode == 0 && !hit.text.lines().any { it.startsWith("names: ") }) return false
        val answer = if (color) Ansi.colorizeListing(hit.text) else hit.text
        printer(answer)
        for (line in WarningLines.cap(hit.warningLines)) errPrinter(line)
        if (hit.exitCode != 0) terminate(hit.exitCode)
        return true
    }

    /** The wire param that carries `--print-namespace` (issue #286). */
    public const val PRINT_NAMESPACE_PARAM: String = "printNamespace"

    /**
     * The absolute path a `--mappings` value is forwarded as (issue #24), or
     * `null` — stay in-process — when it does not name a readable regular file.
     * Never throws.
     */
    public fun mappingFileForDaemon(mappings: String): String? = try {
        val path = java.nio.file.Path.of(mappings).toAbsolutePath().normalize()
        if (java.nio.file.Files.isRegularFile(path) && java.nio.file.Files.isReadable(path)) path.toString() else null
    } catch (_: Exception) {
        null
    }

    /**
     * Forwards a text [request] (carrying the `warmText` params) to the daemon
     * at [socketPath], or returns `null` when the query must run in-process
     * instead. `null` covers every failure: no daemon, a daemon that answers
     * without the `text` field (pre-T-086), version mismatch, truncated write,
     * an envelope for a different command — never an error, never a throw.
     */
    public fun tryWarmText(
        request: RpcRequest,
        socketPath: Path,
        roundTrip: DaemonRoundTrip = defaultRoundTrip,
    ): WarmTextHit? {
        val line = runCatching { roundTrip(socketPath, request) }.getOrNull() ?: return null
        val code = parseExitCode(line, request.command.wire) ?: return null
        val text = parseWarmText(line) ?: return null
        return WarmTextHit(text, code, parseWarningLines(line))
    }

    /**
     * Resolves which daemon socket a query belongs to: `-w` beats
     * `JDX_WORKSPACE` beats `jdx ws use` (the PROPOSAL.md §13 precedence the
     * resolver itself uses). Blank selections read as absent; any failure to
     * read the environment or the store reads as "no named workspace" (the
     * auto-discovery path), never a throw.
     */
    public fun workspaceNameForDaemon(
        flagWorkspace: String?,
        getenv: (String) -> String?,
        store: WorkspaceStore,
    ): String? {
        flagWorkspace?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        try {
            getenv("JDX_WORKSPACE")?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        } catch (_: Exception) {
            // A hostile SecurityManager: fall through to the stored workspace.
        }
        return try {
            store.activeName()?.trim()?.takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Reads the process exit code out of a warm envelope line: `0` for
     * `ok:true`, the `error.code` for `ok:false`. Returns `null` — degrade to
     * in-process — when the line is not this command's envelope: unparseable,
     * a different `command`, a non-v1 `jdx` marker, or a missing exit signal.
     * Never throws, on any input.
     *
     * The envelope's `query` is deliberately unchecked: the service normalises
     * it (`ls`/`tree` answer an empty query as `"*"`), so byte-comparing it
     * would refuse honest answers. Pairing is the transport's job — the
     * strict 1:1 line mapping (D-057 §3) means the response to our line is
     * ours; the command check catches a handler answering a different command.
     */
    public fun parseExitCode(line: String, expectedCommand: String): Int? {
        return try {
            val root = lenientJson.parseToJsonElement(line).jsonObject
            root["jdx"]?.jsonPrimitive?.intOrNull?.let { if (it != 1) return null }
            if (root["command"]?.jsonPrimitive?.content != expectedCommand) return null
            val ok = root["ok"]?.jsonPrimitive?.booleanOrNull ?: return null
            if (ok) {
                0
            } else {
                root["error"]?.jsonObject?.get("code")?.jsonPrimitive?.intOrNull
                    ?.takeIf { it in 1..6 }
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Reads the server-rendered plain text out of a warm envelope line.
     * Returns `null` — degrade to in-process — when the line carries no
     * `"text"` string (a pre-T-086 daemon, or a hand-written envelope).
     * Never throws, on any input.
     */
    public fun parseWarmText(line: String): String? {
        return try {
            val primitive = lenientJson.parseToJsonElement(line).jsonObject["text"]?.jsonPrimitive ?: return null
            if (!primitive.isString) return null
            primitive.content
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Reads envelope `warnings[]` as `warning CODE: message` lines for stderr
     * (issue #86). Returns an empty list when the field is missing or malformed
     * — never throws, never blocks the warm answer.
     */
    public fun parseWarningLines(line: String): List<String> {
        return try {
            val warnings = lenientJson.parseToJsonElement(line).jsonObject["warnings"]?.jsonArray
                ?: return emptyList()
            warnings.mapNotNull { element ->
                val obj = element.jsonObject
                val code = obj["code"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val message = obj["message"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                "${WarningLines.LINE_PREFIX}$code: $message"
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    // -- request builders (one per read command; flags forwarded verbatim, D-058) --

    public fun showRequest(ref: String): RpcRequest =
        RpcRequest(RpcCommand.SHOW, ref)

    public fun membersRequest(
        ref: String,
        kind: String = "all",
        access: String? = null,
        staticOnly: Boolean = false,
        instanceOnly: Boolean = false,
        from: String? = null,
        grep: String? = null,
        includeSynthetic: Boolean = false,
        limit: Int = 50,
        withDoc: Boolean = false,
        sort: String = "kind",
        view: String = "kotlin",
        declared: Boolean = false,
        since: Boolean = false,
    ): RpcRequest = RpcRequest(
        command = RpcCommand.MEMBERS,
        query = ref,
        params = buildMap {
            put("kind", kind.lowercase())
            if (access != null) put("access", access.lowercase())
            put("static", staticOnly.toText())
            put("instance", instanceOnly.toText())
            if (from != null) put("from", from)
            if (grep != null) put("grep", grep)
            put("includeSynthetic", includeSynthetic.toText())
            put("limit", limit.toString())
            put("withDoc", withDoc.toText())
            put("sort", sort.lowercase())
            put("view", view.lowercase())
            put("declared", declared.toText())
            // Only when asked: a default warm request stays byte-identical (issue #27).
            if (since) put("since", "true")
        },
    )

    public fun outlineRequest(
        ref: String,
        kind: String = "all",
        access: String? = null,
        staticOnly: Boolean = false,
        instanceOnly: Boolean = false,
        from: String? = null,
        grep: String? = null,
        includeSynthetic: Boolean = false,
        limit: Int = 50,
        withDoc: Boolean = false,
        sort: String = "kind",
        view: String = "kotlin",
        since: Boolean = false,
    ): RpcRequest = RpcRequest(
        command = RpcCommand.OUTLINE,
        query = ref,
        params = buildMap {
            put("kind", kind.lowercase())
            if (access != null) put("access", access.lowercase())
            put("static", staticOnly.toText())
            put("instance", instanceOnly.toText())
            if (from != null) put("from", from)
            if (grep != null) put("grep", grep)
            put("includeSynthetic", includeSynthetic.toText())
            put("limit", limit.toString())
            put("withDoc", withDoc.toText())
            put("sort", sort.lowercase())
            put("view", view.lowercase())
            if (since) put("since", "true")
        },
    )

    public fun bodyRequest(
        ref: String,
        context: Int = 0,
        lineNumbers: Boolean = false,
        maxLines: Int = 200,
        withSignature: Boolean = false,
        withDoc: Boolean = false,
        engine: String? = null,
        kotlinMode: String? = null,
    ): RpcRequest = RpcRequest(
        command = RpcCommand.BODY,
        query = ref,
        params = buildMap {
            put("context", context.toString())
            put("lineNumbers", lineNumbers.toText())
            put("maxLines", maxLines.toString())
            put("withSignature", withSignature.toText())
            put("withDoc", withDoc.toText())
            if (engine != null) put("engine", engine.lowercase())
            // psi is the dispatch default. Omitting it keeps a default warm
            // request byte-identical to one that never heard of the flag.
            if (kotlinMode != null && !kotlinMode.equals("psi", ignoreCase = true)) {
                put("kotlinMode", kotlinMode.lowercase())
            }
        },
    )

    public fun sourceRequest(
        ref: String,
        lines: String? = null,
        around: String? = null,
        context: Int = 0,
        lineNumbers: Boolean = false,
        maxLines: Int = 200,
        engine: String? = null,
    ): RpcRequest = RpcRequest(
        command = RpcCommand.SOURCE,
        query = ref,
        params = buildMap {
            if (lines != null) put("lines", lines)
            if (around != null) put("around", around)
            put("context", context.toString())
            put("lineNumbers", lineNumbers.toText())
            put("maxLines", maxLines.toString())
            if (engine != null) put("engine", engine.lowercase())
        },
    )

    public fun signatureRequest(
        ref: String,
        includeSynthetic: Boolean = false,
        limit: Int = 50,
        view: String = "kotlin",
    ): RpcRequest = RpcRequest(
        command = RpcCommand.SIGNATURE,
        query = ref,
        params = mapOf(
            "includeSynthetic" to includeSynthetic.toText(),
            "limit" to limit.toString(),
            "view" to view.lowercase(),
        ),
    )

    public fun docRequest(
        ref: String,
        inherited: Boolean = false,
        noInherited: Boolean = false,
        raw: Boolean = false,
        maxLines: Int = 200,
    ): RpcRequest = RpcRequest(
        command = RpcCommand.DOC,
        query = ref,
        params = mapOf(
            "inherited" to inherited.toText(),
            "no-inherited" to noInherited.toText(),
            "raw" to raw.toText(),
            "maxLines" to maxLines.toString(),
        ),
    )

    public fun searchRequest(
        pattern: String,
        kind: String = "all",
        regex: Boolean = false,
        fuzzy: Boolean = false,
        inArtifact: String? = null,
        inPackage: String? = null,
        limit: Int = 50,
    ): RpcRequest = RpcRequest(
        command = RpcCommand.SEARCH,
        query = pattern,
        params = buildMap {
            put("kind", kind.lowercase())
            put("regex", regex.toText())
            put("fuzzy", fuzzy.toText())
            if (inArtifact != null) put("in", inArtifact)
            if (inPackage != null) put("package", inPackage)
            put("limit", limit.toString())
        },
    )

    public fun resolveRequest(name: String, limit: Int = 50): RpcRequest =
        RpcRequest(RpcCommand.RESOLVE, name, mapOf("limit" to limit.toString()))

    public fun lsRequest(packageGlob: String?, limit: Int = 50): RpcRequest =
        RpcRequest(RpcCommand.LS, packageGlob ?: "", mapOf("limit" to limit.toString()))

    public fun treeRequest(
        artifactGlob: String?,
        depth: Int = 8,
        counts: Boolean = false,
        limit: Int = 50,
    ): RpcRequest = RpcRequest(
        command = RpcCommand.TREE,
        query = artifactGlob ?: "",
        params = mapOf(
            "depth" to depth.toString(),
            "counts" to counts.toText(),
            "limit" to limit.toString(),
        ),
    )

    public fun usagesRequest(
        ref: String,
        kind: String = "all",
        inArtifact: String? = null,
        exclude: String? = null,
        limit: Int = 50,
        context: Int = 0,
        where: List<String> = emptyList(),
        sites: Boolean = false,
    ): RpcRequest = RpcRequest(
        command = RpcCommand.USAGES,
        query = ref,
        params = buildMap {
            put("kind", kind.lowercase())
            if (inArtifact != null) put("in", inArtifact)
            if (exclude != null) put("exclude", exclude)
            put("limit", limit.toString())
            put("context", context.toString())
            // Repeatable --where arrives comma-joined on the wire (same shape
            // as --repo); key=value clauses never contain commas.
            if (where.isNotEmpty()) put("where", where.joinToString(","))
            if (sites) put("sites", "true")
        },
    )

    public fun annotatedRequest(
        ref: String,
        inArtifact: String? = null,
        exclude: String? = null,
        limit: Int = 50,
        context: Int = 0,
        where: List<String> = emptyList(),
    ): RpcRequest = RpcRequest(
        command = RpcCommand.ANNOTATED,
        query = ref,
        params = buildMap {
            if (inArtifact != null) put("in", inArtifact)
            if (exclude != null) put("exclude", exclude)
            put("limit", limit.toString())
            put("context", context.toString())
            if (where.isNotEmpty()) put("where", where.joinToString(","))
        },
    )

    public fun hierarchyRequest(
        ref: String,
        up: Boolean = false,
        down: Boolean = false,
        direct: Boolean = false,
        depth: Int = Int.MAX_VALUE,
        inArtifact: String? = null,
        exclude: String? = null,
        limit: Int = 50,
    ): RpcRequest = RpcRequest(
        command = RpcCommand.HIERARCHY,
        query = ref,
        params = buildMap {
            put("up", up.toText())
            put("down", down.toText())
            put("direct", direct.toText())
            put("depth", depth.toString())
            if (inArtifact != null) put("in", inArtifact)
            if (exclude != null) put("exclude", exclude)
            put("limit", limit.toString())
        },
    )

    public fun implementorsRequest(
        ref: String,
        direct: Boolean = false,
        depth: Int = Int.MAX_VALUE,
        inArtifact: String? = null,
        exclude: String? = null,
        limit: Int = 50,
    ): RpcRequest = RpcRequest(
        command = RpcCommand.IMPLEMENTORS,
        query = ref,
        params = buildMap {
            put("direct", direct.toText())
            put("depth", depth.toString())
            if (inArtifact != null) put("in", inArtifact)
            if (exclude != null) put("exclude", exclude)
            put("limit", limit.toString())
        },
    )

    public fun callersRequest(
        ref: String,
        depth: Int = 1,
        inArtifact: String? = null,
        exclude: String? = null,
        limit: Int = 50,
        exact: Boolean = false,
    ): RpcRequest = RpcRequest(
        command = RpcCommand.CALLERS,
        query = ref,
        params = buildMap {
            put("depth", depth.toString())
            if (inArtifact != null) put("in", inArtifact)
            if (exclude != null) put("exclude", exclude)
            put("limit", limit.toString())
            if (exact) put("exact", "true")
        },
    )

    public fun callsRequest(
        ref: String,
        depth: Int = 1,
        inArtifact: String? = null,
        exclude: String? = null,
        externalOnly: Boolean = false,
        limit: Int = 50,
    ): RpcRequest = RpcRequest(
        command = RpcCommand.CALLS,
        query = ref,
        params = buildMap {
            put("depth", depth.toString())
            if (inArtifact != null) put("in", inArtifact)
            if (exclude != null) put("exclude", exclude)
            put("externalOnly", externalOnly.toText())
            put("limit", limit.toString())
        },
    )

    /** `flow <method>` on the wire (issue #291): only `limit`. */
    public fun flowRequest(ref: String, limit: Int = dev.jdx.core.render.DEFAULT_FLOW_LIMIT): RpcRequest = RpcRequest(
        command = RpcCommand.FLOW,
        query = ref,
        params = mapOf("limit" to limit.toString()),
    )

    public fun samplesRequest(
        ref: String,
        limit: Int = 3,
        inArtifact: String? = null,
        exclude: String? = null,
        preferSources: Boolean = false,
        maxLines: Int = 15,
    ): RpcRequest = RpcRequest(
        command = RpcCommand.SAMPLES,
        query = ref,
        params = buildMap {
            put("limit", limit.toString())
            if (inArtifact != null) put("in", inArtifact)
            if (exclude != null) put("exclude", exclude)
            put("preferSources", preferSources.toText())
            put("maxLines", maxLines.toString())
        },
    )

    public fun literalsRequest(
        text: String,
        regex: Boolean = false,
        ignoreCase: Boolean = false,
        inArtifact: String? = null,
        exclude: String? = null,
        limit: Int = 50,
    ): RpcRequest = RpcRequest(
        command = RpcCommand.LITERALS,
        query = text,
        params = buildMap {
            put("regex", regex.toText())
            put("ignoreCase", ignoreCase.toText())
            if (inArtifact != null) put("in", inArtifact)
            if (exclude != null) put("exclude", exclude)
            put("limit", limit.toString())
        },
    )

    public fun servicesRequest(
        pattern: String? = null,
        regex: Boolean = false,
        ignoreCase: Boolean = false,
        inArtifact: String? = null,
        exclude: String? = null,
        limit: Int = 50,
    ): RpcRequest = RpcRequest(
        command = RpcCommand.SERVICES,
        query = pattern.orEmpty(),
        params = buildMap {
            put("regex", regex.toText())
            put("ignoreCase", ignoreCase.toText())
            if (inArtifact != null) put("in", inArtifact)
            if (exclude != null) put("exclude", exclude)
            put("limit", limit.toString())
        },
    )

    public fun modulesRequest(
        pattern: String? = null,
        regex: Boolean = false,
        ignoreCase: Boolean = false,
        inArtifact: String? = null,
        exclude: String? = null,
        limit: Int = 50,
    ): RpcRequest = RpcRequest(
        command = RpcCommand.MODULES,
        query = pattern.orEmpty(),
        params = buildMap {
            put("regex", regex.toText())
            put("ignoreCase", ignoreCase.toText())
            if (inArtifact != null) put("in", inArtifact)
            if (exclude != null) put("exclude", exclude)
            put("limit", limit.toString())
        },
    )

    public fun manifestRequest(
        pattern: String? = null,
        regex: Boolean = false,
        ignoreCase: Boolean = false,
        inArtifact: String? = null,
        exclude: String? = null,
        limit: Int = 50,
        entries: Boolean = false,
    ): RpcRequest = RpcRequest(
        command = RpcCommand.MANIFEST,
        query = pattern.orEmpty(),
        params = buildMap {
            put("regex", regex.toText())
            put("ignoreCase", ignoreCase.toText())
            if (inArtifact != null) put("in", inArtifact)
            if (exclude != null) put("exclude", exclude)
            put("limit", limit.toString())
            if (entries) put("entries", "true")
        },
    )

    public fun resourcesRequest(
        pattern: String? = null,
        regex: Boolean = false,
        ignoreCase: Boolean = false,
        inArtifact: String? = null,
        exclude: String? = null,
        limit: Int = 50,
        cat: Boolean = false,
        maxLines: Int = 200,
        check: Boolean = false,
    ): RpcRequest = RpcRequest(
        command = RpcCommand.RESOURCES,
        query = pattern.orEmpty(),
        params = buildMap {
            put("regex", regex.toText())
            put("ignoreCase", ignoreCase.toText())
            if (inArtifact != null) put("in", inArtifact)
            if (exclude != null) put("exclude", exclude)
            put("limit", limit.toString())
            if (cat) put("cat", "true")
            if (cat) put("maxLines", maxLines.toString())
            if (check) put("check", "true")
        },
    )

    private fun Boolean.toText(): String = if (this) "true" else "false"
}

/** The root flags a warm attempt must stay clear of: any of these means daemon roots would differ. */
public data class WarmRoots(
    val jars: List<String> = emptyList(),
    val coords: List<String> = emptyList(),
    val repos: List<String> = emptyList(),
    val fetch: Boolean = false,
    val srcs: List<String> = emptyList(),
    val noJdk: Boolean = false,
    /**
     * Explicit `--release`. Non-null forces the cold path: a warm daemon has
     * already opened its jars at the daemon JVM's feature.
     */
    val release: Int? = null,
) {
    internal fun hasExplicitRoots(): Boolean =
        jars.isNotEmpty() || coords.isNotEmpty() || repos.isNotEmpty() ||
            fetch || srcs.isNotEmpty() || noJdk || release != null
}

/** One request in, one envelope line out; `null` on any failure (never throws). */
public typealias DaemonRoundTrip = (socket: Path, request: RpcRequest) -> String?

/** The production transport: one framed request over the unix socket. */
public val defaultRoundTrip: DaemonRoundTrip = { socket, request ->
    DaemonProbe.roundTrip(socket, request)
}

/**
 * Effective `--no-daemon`: the command's own flag or the root's (`jdx
 * --no-daemon members ...` and `jdx members --no-daemon ...` are equivalent,
 * mirroring [effectiveJson]).
 */
internal fun CoreCliktCommand.effectiveNoDaemon(ownNoDaemon: Boolean): Boolean =
    ownNoDaemon || rootCommand()?.noDaemon == true

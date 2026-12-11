package dev.jdx.server

import dev.jdx.core.rpc.RpcCommand
import dev.jdx.core.rpc.RpcRequest
import dev.jdx.index.mappings.MappedQuery
import dev.jdx.index.service.DaemonRoots
import dev.jdx.index.service.JdxService
import dev.jdx.index.service.daemonRoots
import dev.jdx.index.service.dispatch
import dev.jdx.index.service.dispatchJson
import dev.jdx.index.service.toJsonWithWarmText
import dev.jdx.index.workspace.FileWorkspaceStore
import dev.jdx.index.workspace.WorkspaceStore
import java.nio.file.Path

/**
 * The daemon's `JdxService` query dispatch (T-082): the [DaemonHandler] the
 * foreground server runs with.
 *
 * `health` and `version` stay on the T-041 internals (no index involved);
 * `doctor` is refused honestly (issue #19) — it reports the caller's machine
 * environment and `DoctorService` lives in `:cli`, which this module cannot
 * depend on (`:cli` already depends on `:server`). The message names the fix:
 * run the same query without the daemon (`jdx doctor`). Every other command resolves the
 * daemon's workspace roots per request and dispatches to the same `JdxService`
 * methods the one-shot CLI calls; responses are `ServiceOutcome.toJson(wire)`
 * verbatim, so warm answers are byte-identical to cold ones (D-056 §1).
 *
 * Malformed/unknown lines never reach this handler: the transport owns that
 * envelope (T-041). Root failures (missing workspace → exit 4, unresolvable
 * stored coordinate → exit 5) serialise as the query's envelope, never a drop.
 * Warm-text requests (`warmText=true`, T-086) carry the server-rendered plain
 * text in a `"text"` field on both paths.
 *
 * On the ref commands in [HTTP_MAPPABLE_COMMANDS] a `mappings` param is a
 * mapping-file path (issue #24, CLI `--mappings` forwarded warm): it is
 * consumed, never passed to the service, and the query runs through
 * [MappedQuery] server-side, so the warm answer matches the in-process one.
 * The CLI sends an absolute path; a relative one resolves against the
 * daemon's working directory.
 */
public fun jdxServiceHandler(
    workspace: String,
    status: () -> DaemonStatusSnapshot,
    appVersion: String,
    store: WorkspaceStore = FileWorkspaceStore.system(),
): DaemonHandler {
    val internal = defaultDaemonHandler(status, appVersion)
    return DaemonHandler { request ->
        when (request.command) {
            RpcCommand.HEALTH, RpcCommand.VERSION -> internal.handle(request)
            RpcCommand.DOCTOR -> errorEnvelope(
                command = request.command.wire,
                query = request.query,
                code = 6,
                message = "daemon cannot answer 'doctor': it reports this machine's environment — " +
                    "run the same query without the daemon (`jdx doctor`)",
            )
            else -> when (val resolved = JdxService.daemonRoots(workspace, request.query, store, request.command)) {
                is DaemonRoots.Ready -> {
                    val mappings = request.params[MAPPINGS_PARAM_KEY]?.trim()?.takeIf { it.isNotEmpty() }
                    if (request.command in HTTP_MAPPABLE_COMMANDS && mappings == null &&
                        printNamespaceOf(request.params) != null
                    ) {
                        printNamespaceWithoutMappings(request.query)
                            .toJsonWithWarmText(request.command.wire, request.params)
                    } else if (request.command in HTTP_MAPPABLE_COMMANDS && mappings != null) {
                        mappedJson(request, mappings, resolved.roots)
                    } else {
                        JdxService.dispatchJson(request, resolved.roots)
                    }
                }
                is DaemonRoots.Failed ->
                    resolved.outcome.toJsonWithWarmText(request.command.wire, request.params)
            }
        }
    }
}

private const val MAPPINGS_PARAM_KEY: String = "mappings"

/** Answers a `mappings`-carrying ref request (issue #24) through [MappedQuery]. */
private fun mappedJson(request: RpcRequest, mappings: String, roots: JdxService.RootsSpec): String {
    val file = try {
        Path.of(mappings).toAbsolutePath()
    } catch (e: Exception) {
        return errorEnvelope(request.command.wire, request.query, 3, "usage error: --mappings: ${e.message}")
    }
    val inner = request.copy(params = request.params - MAPPINGS_PARAM_KEY - PRINT_NAMESPACE_KEY)
    val outcome = MappedQuery.run(request.query, file, printNamespaceOf(request.params)) { ref ->
        JdxService.dispatch(inner.copy(query = ref), roots)
    }
    return outcome.toJsonWithWarmText(request.command.wire, request.params)
}

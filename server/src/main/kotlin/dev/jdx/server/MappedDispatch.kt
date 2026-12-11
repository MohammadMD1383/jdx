package dev.jdx.server

import dev.jdx.core.render.ErrorResult
import dev.jdx.core.rpc.RpcRequest
import dev.jdx.index.mappings.MappedQuery
import dev.jdx.index.service.JdxService
import java.nio.file.Path

/**
 * Answers one NDJSON batch line (issue #282, part of #24), shared by
 * `POST /v1/batch` and `jdx batch` so both adapters agree. On the ref commands
 * in [HTTP_MAPPABLE_COMMANDS] a non-blank `mappings` param is a mapping-file
 * path: it is consumed, never passed to [dispatch], and the line runs through
 * [MappedQuery] exactly like `GET /v1/<command>?mappings=` and CLI `--mappings`.
 * A relative path resolves against the process working directory. Every other
 * line (including `mappings` itself, whose `mappings` param names the file to
 * look up in) goes to [dispatch] unchanged. An unusable path fails only this
 * line, as an exit-3 usage error.
 */
public fun dispatchMappedLine(
    request: RpcRequest,
    dispatch: (RpcRequest) -> JdxService.ServiceOutcome,
): JdxService.ServiceOutcome {
    val mappings = request.params[BATCH_MAPPINGS_KEY]?.trim()?.takeIf { it.isNotEmpty() }
    val printNamespace = printNamespaceOf(request.params)
    if (request.command in HTTP_MAPPABLE_COMMANDS && mappings == null && printNamespace != null) {
        return printNamespaceWithoutMappings(request.query)
    }
    if (request.command !in HTTP_MAPPABLE_COMMANDS || mappings == null) return dispatch(request)
    val file = try {
        Path.of(mappings).toAbsolutePath()
    } catch (e: Exception) {
        return JdxService.ServiceOutcome.Failure(
            ErrorResult.Generic(request.query, 3, "usage error: --mappings: ${e.message}"),
        )
    }
    val inner = request.copy(params = request.params - BATCH_MAPPINGS_KEY - PRINT_NAMESPACE_KEY)
    return MappedQuery.run(request.query, file, printNamespace) { ref -> dispatch(inner.copy(query = ref)) }
}

/**
 * The `printNamespace` param (`--print-namespace`, issue #286) of a mappable
 * ref request: the mapping-file namespace to print the answer's names in, or
 * `null` when absent or blank. It is consumed with `mappings`, never dispatched.
 */
public fun printNamespaceOf(params: Map<String, String>): String? =
    params[PRINT_NAMESPACE_KEY]?.trim()?.takeIf { it.isNotEmpty() }

/** `printNamespace` without `mappings`: a usage error (exit 3), as on the CLI. */
public fun printNamespaceWithoutMappings(query: String): JdxService.ServiceOutcome =
    JdxService.ServiceOutcome.Failure(
        ErrorResult.Generic(query, 3, "usage error: --print-namespace needs --mappings FILE"),
    )

/** The wire name of `--print-namespace` (issue #286). */
public const val PRINT_NAMESPACE_KEY: String = "printNamespace"

private const val BATCH_MAPPINGS_KEY: String = "mappings"

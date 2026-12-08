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
    if (request.command !in HTTP_MAPPABLE_COMMANDS || mappings == null) return dispatch(request)
    val file = try {
        Path.of(mappings).toAbsolutePath()
    } catch (e: Exception) {
        return JdxService.ServiceOutcome.Failure(
            ErrorResult.Generic(request.query, 3, "usage error: --mappings: ${e.message}"),
        )
    }
    val inner = request.copy(params = request.params - BATCH_MAPPINGS_KEY)
    return MappedQuery.run(request.query, file) { ref -> dispatch(inner.copy(query = ref)) }
}

private const val BATCH_MAPPINGS_KEY: String = "mappings"

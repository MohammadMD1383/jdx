package dev.jdx.index.mappings

import dev.jdx.core.mappings.RefTranslation
import dev.jdx.core.render.ErrorResult
import dev.jdx.index.service.JdxService.ServiceOutcome
import java.nio.file.Path

/**
 * Runs a type- or member-ref query with `--mappings FILE` (issues #264 and
 * #270, part of #24); a `Type#member` ref maps both the class and the member.
 * The ref is tried as typed; only on exit 1 (unknown type) are the mapping
 * file's other-namespace spellings tried in file order, and the first the jar
 * answers is returned as [ServiceOutcome.Mapped]. A candidate whose target
 * resolves but whose answer is empty (no calls, callers, usages or samples:
 * exit 1 with [ErrorResult.NotFound.targetResolved], issue #294) is kept too,
 * so the user sees `no calls from '<jar name>'` under the `mapped:` line rather
 * than `not found: <typed ref>`; a later candidate with a real answer still
 * wins, and a ref that resolved as typed (empty too) keeps its own answer
 * untranslated. When nothing resolves, the as-typed failure stands. A missing or
 * unreadable file fails before any query.
 */
public object MappedQuery {
    public fun run(ref: String, mappingFile: Path, query: (String) -> ServiceOutcome): ServiceOutcome {
        val table = when (val read = MappingService.readTable(ref, mappingFile)) {
            is MappingService.TableOrFailure.Ok -> read.table
            is MappingService.TableOrFailure.Failed -> return ServiceOutcome.Failure(read.error)
        }
        val asTyped = query(ref)
        if (asTyped.exitCode != 1) return asTyped
        val file = mappingFile.fileName.toString()
        var empty: ServiceOutcome.Mapped? = null
        for (candidate in RefTranslation.candidates(table, file, ref)) {
            val answer = query(candidate.toName)
            if (answer.exitCode == 0) return ServiceOutcome.Mapped(answer, candidate)
            if (empty == null && resolvedEmpty(answer)) empty = ServiceOutcome.Mapped(answer, candidate)
        }
        // A ref that resolved as typed keeps its own empty answer.
        return if (resolvedEmpty(asTyped)) asTyped else empty ?: asTyped
    }

    private fun resolvedEmpty(outcome: ServiceOutcome): Boolean =
        outcome is ServiceOutcome.Failure && (outcome.error as? ErrorResult.NotFound)?.targetResolved == true
}

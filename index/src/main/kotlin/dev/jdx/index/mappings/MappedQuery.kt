package dev.jdx.index.mappings

import dev.jdx.core.mappings.MappingTable
import dev.jdx.core.mappings.NamesNote
import dev.jdx.core.mappings.NamespaceRenamer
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
 *
 * With [printNamespace] (`--print-namespace NS`, issue #286) a successful
 * answer is printed with its names rewritten into that namespace of the file
 * ([ServiceOutcome.Renamed], under the `mapped:` line when there is one). The
 * jar's namespace is the translation's target namespace when the ref was
 * translated; otherwise it is the namespace with the most names in the
 * answer. Failures print unchanged. A namespace the file does not declare is
 * a usage error (exit 3) before any query.
 */
public object MappedQuery {
    public fun run(ref: String, mappingFile: Path, query: (String) -> ServiceOutcome): ServiceOutcome =
        run(ref, mappingFile, null, query)

    public fun run(
        ref: String,
        mappingFile: Path,
        printNamespace: String?,
        query: (String) -> ServiceOutcome,
    ): ServiceOutcome {
        val table = when (val read = MappingService.readTable(ref, mappingFile)) {
            is MappingService.TableOrFailure.Ok -> read.table
            is MappingService.TableOrFailure.Failed -> return ServiceOutcome.Failure(read.error)
        }
        val file = mappingFile.fileName.toString()
        if (printNamespace == null) return translate(ref, table, file, query)
        val to = table.namespaces.indexOf(printNamespace)
        if (to < 0) {
            return ServiceOutcome.Failure(
                ErrorResult.generic(
                    ref,
                    3,
                    "usage error: --print-namespace: '$printNamespace' is not a namespace of $file " +
                        "(namespaces: ${table.namespaces.joinToString(", ")})",
                ),
            )
        }
        return rename(translate(ref, table, file, query), table, file, to)
    }

    /** [outcome] printed in namespace [to] (issue #286); failures and empty answers stay as they are. */
    public fun rename(outcome: ServiceOutcome, table: MappingTable, file: String, to: Int): ServiceOutcome {
        if (outcome is ServiceOutcome.Mapped) {
            if (outcome.inner is ServiceOutcome.Failure) return outcome
            val from = table.namespaces.indexOf(outcome.mapping.toNamespace)
            val inner = if (from >= 0) renamed(outcome.inner, table, file, from, to) else rename(outcome.inner, table, file, to)
            return ServiceOutcome.Mapped(inner, outcome.mapping)
        }
        if (outcome is ServiceOutcome.Failure) return outcome
        val text = outcome.renderText(false)
        var best = -1
        var bestHits = 0
        for (ns in table.namespaces.indices) {
            if (ns == to) continue
            val hits = NamespaceRenamer(table, ns, to).hits(text)
            if (hits > bestHits) {
                best = ns
                bestHits = hits
            }
        }
        return if (best < 0) {
            ServiceOutcome.Renamed(outcome, null, NamesNote(file, table.format, null, table.namespaces[to]))
        } else {
            renamed(outcome, table, file, best, to)
        }
    }

    private fun renamed(outcome: ServiceOutcome, table: MappingTable, file: String, from: Int, to: Int): ServiceOutcome =
        if (from == to) {
            ServiceOutcome.Renamed(outcome, null, NamesNote(file, table.format, table.namespaces[from], table.namespaces[to]))
        } else {
            ServiceOutcome.Renamed(
                outcome,
                NamespaceRenamer(table, from, to),
                NamesNote(file, table.format, table.namespaces[from], table.namespaces[to]),
            )
        }

    private fun translate(
        ref: String,
        table: MappingTable,
        file: String,
        query: (String) -> ServiceOutcome,
    ): ServiceOutcome {
        val asTyped = query(ref)
        if (asTyped.exitCode != 1) return asTyped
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

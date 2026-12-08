package dev.jdx.index.mappings

import dev.jdx.core.mappings.DEFAULT_MAPPINGS_LIMIT
import dev.jdx.core.mappings.MappingListing
import dev.jdx.core.mappings.MappingLookup
import dev.jdx.core.mappings.MappingParseResult
import dev.jdx.core.mappings.MappingReader
import dev.jdx.core.mappings.MappingTable
import dev.jdx.core.render.ErrorResult
import java.io.IOException
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

/**
 * The behaviour behind `jdx mappings` (issue #230, part 1 of #227): read one
 * mapping file from disk, parse it with [MappingReader], and run
 * [MappingLookup]. No classpath, no network, nothing written.
 *
 * Exit codes: 0 found · 1 nothing matched · 3 usage error (missing file,
 * unknown namespace, negative limit) · 5 unreadable or unrecognised file.
 */
public object MappingService {

    /** One lookup's answer: a listing, or an error with its exit code. */
    public sealed interface Outcome {
        public val exitCode: Int
        public fun renderText(): String
        public fun toJson(command: String): String

        public data class Found(public val listing: MappingListing) : Outcome {
            override val exitCode: Int get() = listing.exitCode
            override fun renderText(): String = listing.renderText()
            override fun toJson(command: String): String = listing.toJson(command)
        }

        public data class Failure(public val error: ErrorResult) : Outcome {
            override val exitCode: Int get() = error.exitCode
            override fun renderText(): String = error.renderText()
            override fun toJson(command: String): String = error.toJson(command)
        }
    }

    public fun lookup(
        query: String,
        mappingFile: Path,
        from: String? = null,
        to: String? = null,
        limit: Int = DEFAULT_MAPPINGS_LIMIT,
    ): Outcome {
        fun fail(code: Int, message: String) = Outcome.Failure(ErrorResult.generic(query, code, message))
        if (limit < 0) return fail(3, "usage error: --limit must be >= 0, got $limit")
        if (query.isBlank()) return fail(3, "usage error: the name to look up is empty")
        val table = when (val read = readTable(query, mappingFile)) {
            is TableOrFailure.Ok -> read.table
            is TableOrFailure.Failed -> return Outcome.Failure(read.error)
        }
        val (listing, error) = MappingLookup.lookup(
            table = table,
            file = mappingFile.fileName.toString(),
            query = query,
            from = from,
            to = to,
            limit = limit,
        )
        return if (listing != null) Outcome.Found(listing) else fail(3, error!!.message)
    }

    /** A parsed mapping file, or the error (exit 3 missing, 5 unreadable) explaining why not. */
    public sealed interface TableOrFailure {
        public data class Ok(public val table: MappingTable) : TableOrFailure
        public data class Failed(public val error: ErrorResult) : TableOrFailure
    }

    /** Reads and parses [mappingFile]; errors name [query] as `jdx mappings` does. */
    public fun readTable(query: String, mappingFile: Path): TableOrFailure {
        fun fail(code: Int, message: String) = TableOrFailure.Failed(ErrorResult.generic(query, code, message))
        if (!Files.isRegularFile(mappingFile)) {
            return fail(3, "usage error: mapping file not found: $mappingFile")
        }
        val text = try {
            val bytes = Files.readAllBytes(mappingFile)
            StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(java.nio.ByteBuffer.wrap(bytes))
                .toString()
        } catch (e: CharacterCodingException) {
            return fail(5, "artifact read error: ${mappingFile.fileName} is not UTF-8 text")
        } catch (e: IOException) {
            return fail(5, "artifact read error: cannot read ${mappingFile.fileName}: ${e.message}")
        }
        return when (val parsed = MappingReader.parse(text)) {
            is MappingParseResult.Ok -> TableOrFailure.Ok(parsed.table)
            is MappingParseResult.Unrecognized ->
                fail(5, "artifact read error: ${mappingFile.fileName}: ${parsed.message}")
        }
    }
}

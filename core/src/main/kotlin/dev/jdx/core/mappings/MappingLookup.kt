package dev.jdx.core.mappings

import dev.jdx.core.render.JsonEscape
import dev.jdx.core.render.Truncation
import dev.jdx.core.render.envelopeJson
import dev.jdx.core.render.truncateEntities

/** Default cap on `jdx mappings` matches; the footer names `--limit` to see more. */
public const val DEFAULT_MAPPINGS_LIMIT: Int = 50

/** What a [MappingMatch] names. Sort order is declaration order. */
public enum class MatchKind(public val label: String) { CLASS("class"), FIELD("field"), METHOD("method") }

/**
 * One namespace's spelling of a match. [name] is a canonical jdx ref
 * (`net.minecraft.class_1297`, `a.b.C#tick()`, `a.b.C#age`), or `null` when the
 * file gives no name in that namespace. [descriptor] is the member's JVM
 * descriptor in that namespace (null for classes).
 */
public data class NamespaceName(
    public val namespace: String,
    public val name: String?,
    public val descriptor: String?,
)

/** One class, field or method the query matched, with every namespace's name. */
public data class MappingMatch(
    public val kind: MatchKind,
    public val names: List<NamespaceName>,
)

/**
 * The answer to `jdx mappings`: matches in a fixed order (classes, fields,
 * methods; then by first-namespace name), the file they came from and the
 * namespaces it declares. [labelNamespace] picks the namespace whose name heads
 * each match; when that namespace has no name, the nearest earlier namespace
 * that has one heads it instead.
 */
public data class MappingListing(
    public val query: String,
    public val file: String,
    public val format: MappingFormat,
    public val namespaces: List<String>,
    public val shownNamespaces: List<String>,
    public val labelNamespace: String,
    public val matches: List<MappingMatch>,
    public val truncation: Truncation?,
    public val warnings: List<dev.jdx.core.model.Warning>,
) {
    private val sourceLine: String
        get() = "source: $file (${format.label}: ${namespaces.joinToString(", ")})"

    /** The [labelNamespace] name, or the nearest earlier namespace that has one (the first always does). */
    private fun label(match: MappingMatch): String {
        val at = namespaces.indexOf(labelNamespace).coerceAtLeast(0)
        return (at downTo 0).firstNotNullOfOrNull { match.names.getOrNull(it)?.name }.orEmpty()
    }

    public fun renderText(): String {
        val lines = mutableListOf<String>()
        if (matches.isEmpty()) {
            lines += "no mappings matching '$query'"
            lines += sourceLine
        } else {
            lines += "mappings matching '$query'"
            val width = shownNamespaces.maxOf { it.length }
            for (match in matches) {
                lines += "${match.kind.label} ${label(match)}"
                for (ns in match.names) {
                    if (ns.namespace !in shownNamespaces) continue
                    lines += "  ${ns.namespace.padEnd(width)}  ${ns.name ?: "-"}"
                }
            }
            truncation?.let { lines += "${it.shown} of ${it.total} matches shown (${it.hint} to see more)" }
            lines += sourceLine
        }
        for (warning in warnings) lines += "warning ${warning.code}: ${warning.message}"
        return lines.joinToString("\n")
    }

    public fun toJson(command: String): String {
        val result = buildString {
            append("{\"file\":").append(JsonEscape.quote(file))
            append(",\"format\":").append(JsonEscape.quote(format.label))
            append(",\"namespaces\":").append(namespaces.joinToString(",", "[", "]") { JsonEscape.quote(it) })
            append(",\"matches\":[")
            append(
                matches.joinToString(",") { match ->
                    "{\"kind\":" + JsonEscape.quote(match.kind.label) +
                        ",\"ref\":" + JsonEscape.quote(label(match)) +
                        ",\"names\":[" + match.names.filter { it.namespace in shownNamespaces }.joinToString(",") { ns ->
                            "{\"namespace\":" + JsonEscape.quote(ns.namespace) +
                                ",\"name\":" + (ns.name?.let { JsonEscape.quote(it) } ?: "null") +
                                ",\"descriptor\":" + (ns.descriptor?.let { JsonEscape.quote(it) } ?: "null") + "}"
                        } + "]}"
                },
            )
            append("]}")
        }
        return envelopeJson(
            ok = true,
            command = command,
            query = query,
            resultJson = result,
            truncation = truncation,
            warnings = warnings,
            provenance = emptyList(),
        )
    }

    /** 0 when something matched, 1 otherwise (AGENTS.md §6). */
    public val exitCode: Int get() = if (matches.isEmpty()) 1 else 0
}

/** Why a lookup could not run: an unknown `--from` / `--to` namespace (usage error, exit 3). */
public data class MappingLookupError(public val message: String)

/**
 * Name lookup over a [MappingTable] (issue #230). The query is matched in every
 * namespace, or only in [from] when given:
 *
 * - `a.b.C`, `a/b/C`, `a.b.Outer$Inner`: a class by full name (`$` separates nesting).
 * - `a.b.C#name`, `a.b.C::name`, `a.b.C#name(...)`: members of that class by name
 *   (a parameter list is ignored: every overload is listed).
 * - a bare `name` (no `.`, `/` or `#`): classes whose simple name is `name`
 *   (`class_1297`, `Entity`), plus fields and methods named `name`.
 *
 * [to] limits the printed namespaces to that one and heads each match with it;
 * otherwise every namespace prints, headed by the last namespace for Tiny, SRG
 * and TSRG v1 files (usually `named` / `srg`), the last one other than `id` for
 * TSRG v2 files, and by `original` for ProGuard files.
 */
public object MappingLookup {

    public fun lookup(
        table: MappingTable,
        file: String,
        query: String,
        from: String? = null,
        to: String? = null,
        limit: Int = DEFAULT_MAPPINGS_LIMIT,
    ): Pair<MappingListing?, MappingLookupError?> {
        val known = table.namespaces.joinToString(", ")
        val fromIndex = from?.let { ns ->
            table.namespaces.indexOf(ns).takeIf { it >= 0 }
                ?: return null to MappingLookupError("usage error: unknown --from namespace '$ns' (this file has: $known)")
        }
        if (to != null && to !in table.namespaces) {
            return null to MappingLookupError("usage error: unknown --to namespace '$to' (this file has: $known)")
        }
        val q = query.trim()
        val nsRange = fromIndex?.let { listOf(it) } ?: table.namespaces.indices.toList()
        val found = mutableListOf<Pair<MappingMatch, String>>()
        val memberSep = when {
            "#" in q -> "#"
            "::" in q -> "::"
            else -> null
        }
        if (memberSep != null) {
            val ownerQuery = q.substringBefore(memberSep).replace('.', '/')
            val memberName = q.substringAfter(memberSep).substringBefore('(')
            for (cls in table.classes) {
                if (nsRange.none { cls.names[it] == ownerQuery }) continue
                for (member in cls.fields + cls.methods) {
                    if (nsRange.any { member.names[it] == memberName }) found += memberMatch(table, cls, member)
                }
            }
        } else if ('.' in q || '/' in q) {
            val wanted = q.replace('.', '/')
            for (cls in table.classes) {
                if (nsRange.any { cls.names[it] == wanted }) found += classMatch(table, cls)
            }
        } else if (q.isNotEmpty()) {
            for (cls in table.classes) {
                if (nsRange.any { cls.names[it]?.substringAfterLast('/') == q }) found += classMatch(table, cls)
                for (member in cls.fields + cls.methods) {
                    if (nsRange.any { member.names[it] == q }) found += memberMatch(table, cls, member)
                }
            }
        }
        val sorted = found.distinct()
            .sortedWith(compareBy<Pair<MappingMatch, String>>({ it.first.kind.ordinal }, { it.second }))
            .map { it.first }
        val (shown, truncation) = truncateEntities(sorted, limit) { total -> "--limit $total" }
        val shownNamespaces = if (to != null) listOf(to) else table.namespaces
        return MappingListing(
            query = query,
            file = file,
            format = table.format,
            namespaces = table.namespaces,
            shownNamespaces = shownNamespaces,
            labelNamespace = to ?: defaultLabel(table),
            matches = shown,
            truncation = truncation,
            warnings = table.warnings,
        ) to null
    }

    /** ProGuard: `original`; TSRG v2: the last namespace that is not the numeric `id`; otherwise the last. */
    private fun defaultLabel(table: MappingTable): String = when (table.format) {
        MappingFormat.PROGUARD -> table.namespaces.first()
        MappingFormat.TSRG_V2 -> table.namespaces.lastOrNull { it != "id" } ?: table.namespaces.last()
        else -> table.namespaces.last()
    }

    private fun dotted(internal: String): String = internal.replace('/', '.')

    private fun classMatch(table: MappingTable, cls: MappedClass): Pair<MappingMatch, String> {
        val names = table.namespaces.mapIndexed { i, ns -> NamespaceName(ns, cls.names[i]?.let(::dotted), null) }
        return MappingMatch(MatchKind.CLASS, names) to cls.names[0]!!
    }

    private fun memberMatch(table: MappingTable, cls: MappedClass, member: MappedMember): Pair<MappingMatch, String> {
        val names = table.namespaces.mapIndexed { i, ns ->
            val owner = dotted(cls.names[i] ?: cls.names[0]!!)
            val desc = table.remapDescriptor(member.descriptor, i)
            val name = member.names[i]?.let { n ->
                if (member.kind == MemberKind.FIELD) "$owner#$n" else "$owner#$n(${parameterText(desc)})"
            }
            NamespaceName(ns, name, desc.ifEmpty { null }) // "" = the file gives no descriptor
        }
        val kind = if (member.kind == MemberKind.FIELD) MatchKind.FIELD else MatchKind.METHOD
        return MappingMatch(kind, names) to (cls.names[0] + "#" + member.names[0] + member.descriptor)
    }

    private val PRIMITIVE_NAMES = mapOf(
        'Z' to "boolean", 'B' to "byte", 'C' to "char", 'S' to "short",
        'I' to "int", 'J' to "long", 'F' to "float", 'D' to "double", 'V' to "void",
    )

    /**
     * `(Ljava/lang/String;[I)V` → `java.lang.String, int[]`, the parameter text of a
     * canonical ref. A descriptor that does not parse is shown raw rather than guessed.
     */
    internal fun parameterText(descriptor: String): String {
        if (!descriptor.startsWith("(")) return descriptor
        val close = descriptor.indexOf(')')
        if (close < 0) return descriptor
        val params = mutableListOf<String>()
        var i = 1
        while (i < close) {
            var dims = 0
            while (i < close && descriptor[i] == '[') {
                dims++
                i++
            }
            if (i >= close) return descriptor
            val c = descriptor[i]
            val base = if (c == 'L') {
                val end = descriptor.indexOf(';', i)
                if (end < 0 || end > close) return descriptor
                dotted(descriptor.substring(i + 1, end)).also { i = end + 1 }
            } else {
                (PRIMITIVE_NAMES[c]?.takeIf { c != 'V' } ?: return descriptor).also { i++ }
            }
            params += base + "[]".repeat(dims)
        }
        return params.joinToString(", ")
    }
}

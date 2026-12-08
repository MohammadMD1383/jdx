package dev.jdx.core.mappings

import dev.jdx.core.render.JsonEscape

/**
 * How a query ref was translated through a mapping file before lookup
 * (`--mappings` on `show` / `members`, issue #264, part of #24): the ref the
 * user typed ([fromName], in [fromNamespace]) and the name the jar actually
 * answered to ([toName], in [toNamespace]), with the file that said so.
 */
public data class RefMapping(
    public val file: String,
    public val format: MappingFormat,
    public val fromNamespace: String,
    public val fromName: String,
    public val toNamespace: String,
    public val toName: String,
) {
    /** One provenance line printed above the answer. */
    public fun renderText(): String =
        "mapped: $fromName ($fromNamespace) -> $toName ($toNamespace) via $file (${format.label})"

    /** The `mapping` object added to the JSON envelope. */
    public fun toJson(): String = buildString {
        append("{\"file\":").append(JsonEscape.quote(file))
        append(",\"format\":").append(JsonEscape.quote(format.label))
        append(",\"from\":{\"namespace\":").append(JsonEscape.quote(fromNamespace))
        append(",\"name\":").append(JsonEscape.quote(fromName)).append('}')
        append(",\"to\":{\"namespace\":").append(JsonEscape.quote(toNamespace))
        append(",\"name\":").append(JsonEscape.quote(toName)).append("}}")
    }
}

/**
 * Translates a type ref through a [MappingTable] (issue #264, part of #24).
 *
 * Namespace policy: accept generously, print canonically. The ref may be
 * spelled in any namespace the file declares, with `.`, `/` or `$` as
 * separators, or as a bare simple name. The caller tries the ref as typed
 * first; only when the jar does not know it are the [classCandidates] tried,
 * and the answer is the jar's own (canonical) card with a [RefMapping] note.
 */
public object RefTranslation {

    /**
     * Every other-namespace spelling of the class [ref] names, in file order
     * (classes, then namespaces), as dotted jdx refs. Empty when the file does
     * not list the class, or [ref] is a member ref.
     */
    public fun classCandidates(table: MappingTable, file: String, ref: String): List<RefMapping> {
        val typed = ref.trim()
        if (typed.isEmpty() || '#' in typed) return emptyList()
        val key = key(typed)
        val simple = typed.none { it == '.' || it == '/' || it == '$' }
        val out = LinkedHashMap<String, RefMapping>()
        for (cls in table.classes) {
            val hit = cls.names.indexOfFirst { n ->
                n != null && (key(n) == key || (simple && simpleName(n) == typed))
            }
            if (hit < 0) continue
            for ((i, n) in cls.names.withIndex()) {
                if (n == null || i == hit || key(n) == key(cls.names[hit]!!)) continue
                val dotted = n.replace('/', '.')
                out.getOrPut(dotted) {
                    RefMapping(
                        file = file,
                        format = table.format,
                        fromNamespace = table.namespaces[hit],
                        fromName = typed,
                        toNamespace = table.namespaces[i],
                        toName = dotted,
                    )
                }
            }
        }
        return out.values.toList()
    }

    private fun key(name: String): String = name.replace('/', '.').replace('$', '.')

    private fun simpleName(internal: String): String =
        internal.substring(maxOf(internal.lastIndexOf('/'), internal.lastIndexOf('$')) + 1)
}

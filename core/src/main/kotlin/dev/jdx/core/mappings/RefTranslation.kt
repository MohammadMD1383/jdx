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
     * Every candidate spelling of [ref] in another namespace: [memberCandidates]
     * for a member ref, [classCandidates] otherwise.
     */
    public fun candidates(table: MappingTable, file: String, ref: String): List<RefMapping> =
        if ('#' in ref || "::" in ref) memberCandidates(table, file, ref) else classCandidates(table, file, ref)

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

    /**
     * Every other-namespace spelling of the member ref [ref] (`Type#member`,
     * `Type::member`, optionally `Type#member(params)`), in file order, as jdx
     * refs (issue #270, part of #24). The type part matches like
     * [classCandidates]; the member name matches a field or method name in any
     * namespace of that class. Both the class and the member are mapped into
     * each target namespace. A method whose target name is overloaded in that
     * class carries its exact JVM descriptor remapped into the target namespace
     * (`a#a(La;)Z`), so the answer stays unambiguous; otherwise the plain name.
     * A typed param list keeps only methods of that arity. Empty when [ref] is
     * not a member ref or the file does not list the class or member.
     */
    public fun memberCandidates(table: MappingTable, file: String, ref: String): List<RefMapping> {
        val typed = ref.trim()
        val sep = memberSeparator(typed) ?: return emptyList()
        val typeText = typed.substring(0, sep.first).trim()
        val memberText = typed.substring(sep.first + sep.second).trim()
        if (typeText.isEmpty() || memberText.isEmpty()) return emptyList()
        val paren = memberText.indexOf('(')
        val memberName = if (paren < 0) memberText else memberText.substring(0, paren).trim()
        val arity = if (paren < 0) null else typedArity(memberText.substring(paren))
        if (memberName.isEmpty()) return emptyList()
        val typeKey = key(typeText)
        val simple = typeText.none { it == '.' || it == '/' || it == '$' }
        val out = LinkedHashMap<String, RefMapping>()
        for (cls in table.classes) {
            val hit = cls.names.indexOfFirst { n ->
                n != null && (key(n) == typeKey || (simple && simpleName(n) == typeText))
            }
            if (hit < 0) continue
            val members = cls.fields.filter { arity == null } +
                cls.methods.filter { arity == null || descriptorArity(it.descriptor) == arity }
            for (member in members) {
                val from = if (member.names.getOrNull(hit) == memberName) hit
                else member.names.indexOfFirst { it == memberName }
                if (from < 0) continue
                for ((i, clsName) in cls.names.withIndex()) {
                    val target = member.names.getOrNull(i)
                    if (clsName == null || target == null) continue
                    val dottedClass = clsName.replace('/', '.')
                    val overloaded = member.kind == MemberKind.METHOD &&
                        cls.methods.count { it.names.getOrNull(i) == target } > 1
                    val suffix = if (overloaded && member.descriptor.isNotEmpty()) {
                        table.remapDescriptor(member.descriptor, i)
                    } else {
                        ""
                    }
                    val candidate = "$dottedClass#$target$suffix"
                    if (i == from && i == hit) continue
                    if (key(candidate) == key(typed)) continue
                    out.getOrPut(candidate) {
                        RefMapping(
                            file = file,
                            format = table.format,
                            fromNamespace = table.namespaces[from],
                            fromName = typed,
                            toNamespace = table.namespaces[i],
                            toName = candidate,
                        )
                    }
                }
            }
        }
        return out.values.toList()
    }

    /** (index, length) of the first `#` or `::` in [ref], or `null`. */
    private fun memberSeparator(ref: String): Pair<Int, Int>? {
        val hash = ref.indexOf('#')
        val colons = ref.indexOf("::")
        return when {
            hash >= 0 && (colons < 0 || hash < colons) -> hash to 1
            colons >= 0 -> colons to 2
            else -> null
        }
    }

    /** Parameter count of a typed `(…)` list: a JVM descriptor or comma-separated types. */
    private fun typedArity(params: String): Int? {
        val close = params.indexOf(')')
        if (close < 0) return null
        val inner = params.substring(1, close).trim()
        if (inner.isEmpty()) return 0
        if (',' !in inner && (';' in inner || inner.all { it in "BCDFIJSZ[" })) {
            return descriptorArity("($inner)V")
        }
        return inner.split(',').size
    }

    /** Parameter count of a JVM method descriptor, or `null` for a field / malformed text. */
    private fun descriptorArity(descriptor: String): Int? {
        if (!descriptor.startsWith("(")) return null
        var i = 1
        var n = 0
        while (i < descriptor.length && descriptor[i] != ')') {
            while (i < descriptor.length && descriptor[i] == '[') i++
            if (i >= descriptor.length) return null
            if (descriptor[i] == 'L') {
                val end = descriptor.indexOf(';', i)
                if (end < 0) return null
                i = end + 1
            } else {
                i++
            }
            n++
        }
        return n
    }

    private fun key(name: String): String = name.replace('/', '.').replace('$', '.')

    private fun simpleName(internal: String): String =
        internal.substring(maxOf(internal.lastIndexOf('/'), internal.lastIndexOf('$')) + 1)
}

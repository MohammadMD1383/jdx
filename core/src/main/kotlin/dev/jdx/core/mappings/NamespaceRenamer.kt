package dev.jdx.core.mappings

import dev.jdx.core.render.JsonEscape

/**
 * Rewrites the names in a rendered answer from namespace [from] (the jar's own)
 * into namespace [to] of a mapping [table] (`--print-namespace`, issue #286,
 * follow-up to #24). It works on the rendered text and never on the index, so
 * the answer itself is unchanged; only its spelling is.
 *
 * What is rewritten, and when:
 * - A qualified class name (`net.minecraft.class_1297`, `a.b.Outer$Inner`) the
 *   table lists in [from] is printed as its [to] name.
 * - `Owner#member`: the owner as above, and the member when every member of
 *   that owner with that name maps to one [to] name (overloads that map to
 *   different names stay as they are).
 * - A bare identifier (a simple class name, a member name in a signature row
 *   or a decompiled body, a segment of `a.b.c`) only when the table maps it to
 *   exactly one name in [to] across every class, and it either contains a
 *   digit (intermediary `class_1297` / `method_5773` / `field_6002`, SRG
 *   `func_70071_h_`) or is a capitalized simple class name (`Entity`). Short
 *   obfuscated names such as `a` or `bsr`, and member names with no digit
 *   (`tick`), are far too common to rewrite out of context, so they change
 *   only as a qualified name or inside `Owner#member`.
 * A name with no [to] name in the file keeps the jar's name (never a guess).
 * File names (`class_1297.java:42`, `mod.jar`) and path segments after a `/`
 * are real values and are never rewritten.
 */
public class NamespaceRenamer(
    private val table: MappingTable,
    public val from: Int,
    public val to: Int,
) {
    /** Dotted [from] class name (`a.b.Outer$Inner`) -> class. */
    private val classes = HashMap<String, MappedClass>()

    /** [from] simple segment -> [to] simple segment; null value = ambiguous. */
    private val simple = HashMap<String, String?>()

    /** [from] member name -> [to] member name; null value = ambiguous. */
    private val members = HashMap<String, String?>()

    init {
        for (cls in table.classes) {
            val fromName = cls.names.getOrNull(from) ?: continue
            classes.putIfAbsent(fromName.replace('/', '.'), cls)
            putUnique(simple, segment(fromName), cls.names.getOrNull(to)?.let(::segment))
            for (m in cls.fields + cls.methods) {
                val f = m.names.getOrNull(from) ?: continue
                putUnique(members, f, m.names.getOrNull(to))
            }
        }
    }

    /**
     * [text] with every name this renamer knows rewritten into [to]. ANSI color
     * sequences are kept and never glued to the name they color.
     */
    public fun rewriteText(text: String): String {
        if ('\u001b' !in text) return TOKEN.replace(text) { rewriteToken(it.value) }
        val out = StringBuilder(text.length)
        var last = 0
        for (m in ANSI.findAll(text)) {
            out.append(TOKEN.replace(text.substring(last, m.range.first)) { rewriteToken(it.value) })
            out.append(m.value)
            last = m.range.last + 1
        }
        out.append(TOKEN.replace(text.substring(last)) { rewriteToken(it.value) })
        return out.toString()
    }

    /**
     * [json] with every string value rewritten like [rewriteText]. Keys and
     * strings with nothing to rewrite keep their exact bytes.
     */
    public fun rewriteJson(json: String): String {
        val out = StringBuilder(json.length)
        var i = 0
        while (i < json.length) {
            val c = json[i]
            if (c != '"') {
                out.append(c)
                i++
                continue
            }
            val end = stringEnd(json, i)
            if (end < 0) {
                out.append(json, i, json.length)
                break
            }
            val raw = json.substring(i, end + 1)
            val decoded = decode(raw)
            val rewritten = decoded?.let(::rewriteText)
            out.append(if (decoded == null || rewritten == decoded) raw else JsonEscape.quote(rewritten!!))
            i = end + 1
        }
        return out.toString()
    }

    /** How many names in [text] this renamer would rewrite (used to tell which namespace a jar is in). */
    public fun hits(text: String): Int = TOKEN.findAll(text).count { rewriteToken(it.value) != it.value }

    private fun rewriteToken(token: String): String {
        // File names (`class_1297.java:42`, `mod.jar`) and path segments are real
        // attribute values or paths, never renamed.
        if (FILE_SUFFIX.containsMatchIn(token)) return token
        val hash = token.indexOf('#')
        val owner = if (hash >= 0) token.substring(0, hash) else token
        val member = if (hash >= 0) token.substring(hash + 1) else null
        val qualifiedOwner = member != null || '.' in owner || owner.any(Char::isDigit)
        val cls = if (qualifiedOwner) classes[owner] else null
        val newOwner = when {
            cls != null -> cls.names.getOrNull(to)?.replace('/', '.') ?: owner
            else -> rewriteSegments(owner)
        }
        if (member == null) return newOwner
        val newMember = if (cls != null) memberOf(cls, member) else bare(member) ?: member
        return "$newOwner#$newMember"
    }

    private fun memberOf(cls: MappedClass, name: String): String {
        val targets = (cls.fields + cls.methods)
            .filter { it.names.getOrNull(from) == name }
            .map { it.names.getOrNull(to) }
        if (targets.isEmpty()) return bare(name) ?: name
        val distinct = targets.distinct()
        return if (distinct.size == 1) distinct[0] ?: name else name
    }

    private fun rewriteSegments(name: String): String =
        name.split('.').joinToString(".") { seg -> seg.split('$').joinToString("$") { part -> bare(part) ?: part } }

    /**
     * A bare identifier that maps to exactly one [to] name: a digit-bearing
     * member or simple class name, or a capitalized simple class name (a
     * constructor row, a type in a signature). Member names first.
     */
    private fun bare(part: String): String? {
        if (part.length < 2) return null
        if (part.any(Char::isDigit)) {
            if (members.containsKey(part)) return members[part]
            if (simple.containsKey(part)) return simple[part]
            return null
        }
        if (part[0].isUpperCase() && simple.containsKey(part)) return simple[part]
        return null
    }

    private companion object {
        val FILE_SUFFIX = Regex("\\.(java|kt|class|jar|zip|tiny|txt)$")
        val ANSI = Regex("\u001b\\[[0-9;]*m")
        val TOKEN = Regex("(?<![A-Za-z0-9_$/])[A-Za-z_$][A-Za-z0-9_$]*(?:\\.[A-Za-z_$][A-Za-z0-9_$]*)*(?:#[A-Za-z_$][A-Za-z0-9_$]*)?")

        fun segment(internal: String): String =
            internal.substring(maxOf(internal.lastIndexOf('/'), internal.lastIndexOf('$')) + 1)

        fun putUnique(map: HashMap<String, String?>, key: String, value: String?) {
            if (!map.containsKey(key)) {
                map[key] = value
            } else if (map[key] != value) {
                map[key] = null
            }
        }

        fun stringEnd(s: String, start: Int): Int {
            var i = start + 1
            while (i < s.length) {
                when (s[i]) {
                    '\\' -> i += 2
                    '"' -> return i
                    else -> i++
                }
            }
            return -1
        }

        fun decode(raw: String): String? {
            val sb = StringBuilder(raw.length)
            var i = 1
            val end = raw.length - 1
            while (i < end) {
                val c = raw[i]
                if (c != '\\') {
                    sb.append(c)
                    i++
                    continue
                }
                if (i + 1 >= end) return null
                when (val e = raw[i + 1]) {
                    '"', '\\', '/' -> sb.append(e)
                    'b' -> sb.append('\b')
                    'f' -> sb.append('\u000c')
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    't' -> sb.append('\t')
                    'u' -> {
                        if (i + 6 > end) return null
                        sb.append(raw.substring(i + 2, i + 6).toIntOrNull(16)?.toChar() ?: return null)
                        i += 4
                    }
                    else -> return null
                }
                i += 2
            }
            return sb.toString()
        }
    }
}

/**
 * Provenance for a `--print-namespace` answer (issue #286): which namespace the
 * names were printed in, the jar namespace they were rewritten from ([from] is
 * null when the answer held no name the file lists), and the file.
 */
public data class NamesNote(
    public val file: String,
    public val format: MappingFormat,
    public val from: String?,
    public val to: String,
) {
    /** One provenance line printed above the answer. */
    public fun renderText(): String =
        if (from == null) {
            "names: printed as in the jar (no name in this answer maps to $to via $file)"
        } else {
            "names: printed in $to (the jar's names are $from) via $file (${format.label})"
        }

    /** The `names` object added to the JSON envelope. */
    public fun toJson(): String = buildString {
        append("{\"file\":").append(JsonEscape.quote(file))
        append(",\"format\":").append(JsonEscape.quote(format.label))
        append(",\"from\":").append(from?.let(JsonEscape::quote) ?: "null")
        append(",\"to\":").append(JsonEscape.quote(to)).append('}')
    }
}

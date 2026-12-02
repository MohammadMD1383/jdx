package dev.jdx.index.metadata

import java.util.IdentityHashMap

/**
 * A dependency-free TOML 1.0 reader for the metadata checker (issue #179):
 * enough to tell whether a `mods.toml` is well formed and to read the fields
 * the checker looks at.
 *
 * Supported: comments, bare/quoted/dotted keys, `[table]` and `[[array of
 * tables]]` headers, basic/literal strings (single and multi-line), integers
 * (decimal, hex, octal, binary, `_` separators), floats (`inf`, `nan`,
 * exponents), booleans, date/time values (shape-checked, kept as text),
 * arrays (multi-line, nested, trailing comma) and inline tables. A repeated
 * key, a re-opened table, or a value that follows a key on the same line are
 * [TomlError]s with a line number. Tables become [LinkedHashMap]s, arrays
 * [List]s, dates [TomlDate].
 */
internal object MiniToml {

    /** A TOML date, time or date-time, kept as written. */
    data class TomlDate(val text: String)

    class TomlError(message: String, val line: Int) : Exception("line $line: $message")

    private const val MAX_DEPTH = 64

    /** Parses [text]; throws [TomlError] on the first problem. */
    fun parse(text: String): Map<String, Any?> = Parser(text.removePrefix("\uFEFF")).parseDocument()

    private class Parser(private val s: String) {
        private var i = 0
        private var line = 1
        private val root = LinkedHashMap<String, Any?>()
        private var current: MutableMap<String, Any?> = root

        /** Tables defined by an explicit `[header]`, or sealed as inline tables / arrays: no reopening. */
        private val explicit = IdentityHashMap<Any, Boolean>()
        private val sealed = IdentityHashMap<Any, Boolean>()
        private val arraysOfTables = IdentityHashMap<Any, Boolean>()

        fun fail(message: String): Nothing = throw TomlError(message, line)

        private fun atEnd() = i >= s.length
        private fun peek(): Char = s[i]

        private fun skipSpaces() {
            while (!atEnd() && (peek() == ' ' || peek() == '\t')) i++
        }

        private fun skipComment() {
            if (!atEnd() && peek() == '#') {
                while (!atEnd() && peek() != '\n') {
                    val c = peek()
                    if (c != '\t' && (c < ' ' || c == '\u007F') && c != '\r') fail("control character in a comment")
                    i++
                }
            }
        }

        /** After a value or header: only spaces, a comment, then a newline or the end. */
        private fun endOfLine() {
            skipSpaces()
            skipComment()
            if (atEnd()) return
            if (peek() == '\r' && i + 1 < s.length && s[i + 1] == '\n') i++
            if (peek() != '\n') fail("unexpected content after the value")
            i++
            line++
        }

        fun parseDocument(): Map<String, Any?> {
            while (true) {
                skipSpacesAndNewlines()
                if (atEnd()) return root
                skipComment()
                if (atEnd()) return root
                if (peek() == '\n' || peek() == '\r') continue
                when {
                    peek() == '[' -> header()
                    else -> {
                        keyValue(current)
                        endOfLine()
                    }
                }
            }
        }

        private fun skipSpacesAndNewlines() {
            while (!atEnd()) {
                val c = peek()
                if (c == ' ' || c == '\t' || c == '\r') {
                    i++
                } else if (c == '\n') {
                    i++
                    line++
                } else {
                    return
                }
            }
        }

        // -- headers ------------------------------------------------------------

        private fun header() {
            val isArray = i + 1 < s.length && s[i + 1] == '['
            i += if (isArray) 2 else 1
            skipSpaces()
            val path = keyPath()
            skipSpaces()
            if (isArray) {
                if (!s.startsWith("]]", i)) fail("expected ']]' to close the array-of-tables header")
                i += 2
            } else {
                if (atEnd() || peek() != ']') fail("expected ']' to close the table header")
                i++
            }
            endOfLine()
            var table: MutableMap<String, Any?> = root
            for ((index, key) in path.withIndex()) {
                val last = index == path.lastIndex
                val existing = table[key]
                if (!last) {
                    table = when (existing) {
                        null -> newTable().also { table[key] = it }
                        is MutableMap<*, *> -> {
                            if (sealed.containsKey(existing)) fail("cannot extend the inline table '$key'")
                            @Suppress("UNCHECKED_CAST")
                            existing as MutableMap<String, Any?>
                        }
                        is MutableList<*> -> {
                            if (!arraysOfTables.containsKey(existing)) fail("'$key' is a static array, not a table")
                            @Suppress("UNCHECKED_CAST")
                            (existing.last() as MutableMap<String, Any?>)
                        }
                        else -> fail("'$key' is already defined as a value, not a table")
                    }
                } else if (isArray) {
                    when (existing) {
                        null -> {
                            val list = ArrayList<Any?>()
                            arraysOfTables[list] = true
                            val t = newTable()
                            explicit[t] = true
                            list.add(t)
                            table[key] = list
                            current = t
                        }
                        is MutableList<*> -> {
                            if (!arraysOfTables.containsKey(existing)) fail("'$key' is a static array, not an array of tables")
                            @Suppress("UNCHECKED_CAST")
                            val list = existing as MutableList<Any?>
                            val t = newTable()
                            explicit[t] = true
                            list.add(t)
                            current = t
                        }
                        else -> fail("'$key' is already defined, cannot be an array of tables")
                    }
                } else {
                    when (existing) {
                        null -> {
                            val t = newTable()
                            explicit[t] = true
                            table[key] = t
                            current = t
                        }
                        is MutableMap<*, *> -> {
                            if (explicit.containsKey(existing) || sealed.containsKey(existing)) {
                                fail("the table '${path.joinToString(".")}' is defined twice")
                            }
                            explicit[existing] = true
                            @Suppress("UNCHECKED_CAST")
                            current = existing as MutableMap<String, Any?>
                        }
                        else -> fail("'$key' is already defined, cannot be a table")
                    }
                }
            }
        }

        private fun newTable(): MutableMap<String, Any?> = LinkedHashMap()

        // -- keys ---------------------------------------------------------------

        private fun keyPath(): List<String> {
            val parts = ArrayList<String>()
            while (true) {
                skipSpaces()
                parts.add(singleKey())
                skipSpaces()
                if (!atEnd() && peek() == '.') {
                    i++
                } else {
                    return parts
                }
            }
        }

        private fun singleKey(): String {
            if (atEnd()) fail("expected a key")
            return when (peek()) {
                '"' -> basicString()
                '\'' -> literalString()
                else -> {
                    val start = i
                    while (!atEnd() && (peek().isLetterOrDigit() && peek().code < 128 || peek() == '_' || peek() == '-')) i++
                    if (start == i) fail("expected a key, found '${peek()}'")
                    s.substring(start, i)
                }
            }
        }

        private fun keyValue(into: MutableMap<String, Any?>) {
            val path = keyPath()
            skipSpaces()
            if (atEnd() || peek() != '=') fail("expected '=' after the key '${path.joinToString(".")}'")
            i++
            skipSpaces()
            var table = into
            for (key in path.dropLast(1)) {
                val existing = table[key]
                table = when (existing) {
                    null -> newTable().also { table[key] = it }
                    is MutableMap<*, *> -> {
                        if (sealed.containsKey(existing) || explicit.containsKey(existing)) {
                            fail("cannot extend the table '$key' with a dotted key")
                        }
                        @Suppress("UNCHECKED_CAST")
                        existing as MutableMap<String, Any?>
                    }
                    else -> fail("'$key' is already defined as a value")
                }
            }
            val last = path.last()
            if (table.containsKey(last)) fail("the key '${path.joinToString(".")}' is defined twice")
            table[last] = value(0)
        }

        // -- values -------------------------------------------------------------

        private fun value(depth: Int): Any? {
            if (depth > MAX_DEPTH) fail("nesting deeper than $MAX_DEPTH levels")
            if (atEnd()) fail("expected a value")
            return when (val c = peek()) {
                '"' -> if (s.startsWith("\"\"\"", i)) multilineBasic() else basicString()
                '\'' -> if (s.startsWith("'''", i)) multilineLiteral() else literalString()
                '[' -> array(depth)
                '{' -> inlineTable(depth)
                else -> scalar(c)
            }
        }

        private fun scalar(first: Char): Any {
            val start = i
            while (!atEnd()) {
                val c = peek()
                if (c == ',' || c == ']' || c == '}' || c == '#' || c == '\n' || c == '\r') break
                if ((c == ' ' || c == '\t') && !looksLikeDateTimeSpace(start)) break
                i++
            }
            val token = s.substring(start, i).trimEnd()
            if (token.isEmpty()) fail("expected a value, found '$first'")
            return when {
                token == "true" -> true
                token == "false" -> false
                DATE.matches(token) -> TomlDate(token)
                INT.matches(token) -> parseInt(token)
                FLOAT.matches(token) -> token.replace("_", "").toDouble()
                SPECIAL_FLOAT.matches(token) -> when {
                    token.endsWith("nan") -> Double.NaN
                    token.startsWith("-") -> Double.NEGATIVE_INFINITY
                    else -> Double.POSITIVE_INFINITY
                }
                else -> fail("invalid value '$token'")
            }
        }

        /** A date and a time may be separated by one space: `1979-05-27 07:32:00`. */
        private fun looksLikeDateTimeSpace(start: Int): Boolean {
            val soFar = s.substring(start, i)
            if (!DATE_ONLY.matches(soFar)) return false
            return i + 1 < s.length && s[i + 1].isDigit() && i + 3 < s.length && s[i + 3] == ':'
        }

        private fun parseInt(token: String): Long {
            val t = token.replace("_", "")
            return try {
                when {
                    t.startsWith("0x") -> t.substring(2).toLong(16)
                    t.startsWith("0o") -> t.substring(2).toLong(8)
                    t.startsWith("0b") -> t.substring(2).toLong(2)
                    else -> t.toLong()
                }
            } catch (_: NumberFormatException) {
                fail("integer out of range: $token")
            }
        }

        private fun array(depth: Int): List<Any?> {
            i++ // [
            val out = ArrayList<Any?>()
            while (true) {
                skipArrayFiller()
                if (atEnd()) fail("unterminated array")
                if (peek() == ']') {
                    i++
                    sealed[out] = true
                    return out
                }
                out.add(value(depth + 1))
                skipArrayFiller()
                if (atEnd()) fail("unterminated array")
                when (peek()) {
                    ',' -> i++
                    ']' -> {
                        i++
                        sealed[out] = true
                        return out
                    }
                    else -> fail("expected ',' or ']' in the array")
                }
            }
        }

        private fun skipArrayFiller() {
            while (!atEnd()) {
                val c = peek()
                when {
                    c == ' ' || c == '\t' || c == '\r' -> i++
                    c == '\n' -> {
                        i++
                        line++
                    }
                    c == '#' -> skipComment()
                    else -> return
                }
            }
        }

        private fun inlineTable(depth: Int): Map<String, Any?> {
            i++ // {
            val out = newTable()
            sealed[out] = true
            skipSpaces()
            if (!atEnd() && peek() == '}') {
                i++
                return out
            }
            while (true) {
                skipSpaces()
                keyValue(out)
                skipSpaces()
                if (atEnd()) fail("unterminated inline table")
                when (peek()) {
                    ',' -> {
                        i++
                        skipSpaces()
                        if (!atEnd() && peek() == '}') fail("a trailing comma is not allowed in an inline table")
                    }
                    '}' -> {
                        i++
                        return out
                    }
                    '\n' -> fail("an inline table must stay on one line")
                    else -> fail("expected ',' or '}' in the inline table")
                }
            }
        }

        // -- strings ------------------------------------------------------------

        private fun basicString(): String {
            i++ // "
            val sb = StringBuilder()
            while (true) {
                if (atEnd() || peek() == '\n') fail("unterminated string")
                val c = peek()
                when {
                    c == '"' -> {
                        i++
                        return sb.toString()
                    }
                    c == '\\' -> escape(sb)
                    c < ' ' && c != '\t' || c == '\u007F' -> fail("control character in a string; escape it")
                    else -> {
                        sb.append(c)
                        i++
                    }
                }
            }
        }

        private fun escape(sb: StringBuilder) {
            i++ // backslash
            if (atEnd()) fail("unterminated escape")
            when (val e = peek()) {
                'b' -> sb.append('\b')
                't' -> sb.append('\t')
                'n' -> sb.append('\n')
                'f' -> sb.append('\u000C')
                'r' -> sb.append('\r')
                'e' -> sb.append('\u001B')
                '"' -> sb.append('"')
                '\\' -> sb.append('\\')
                'u', 'U' -> {
                    val digits = if (e == 'u') 4 else 8
                    if (i + digits >= s.length) fail("truncated \\$e escape")
                    val hex = s.substring(i + 1, i + 1 + digits)
                    val code = hex.toLongOrNull(16)
                    if (code == null || hex.any { !(it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F') } ||
                        code > 0x10FFFF || code in 0xD800..0xDFFF
                    ) {
                        fail("invalid \\$e escape")
                    }
                    sb.appendCodePoint(code.toInt())
                    i += digits
                }
                else -> fail("invalid escape '\\$e'")
            }
            i++
        }

        private fun literalString(): String {
            i++ // '
            val start = i
            while (true) {
                if (atEnd() || peek() == '\n') fail("unterminated literal string")
                if (peek() == '\'') {
                    val out = s.substring(start, i)
                    i++
                    return out
                }
                i++
            }
        }

        private fun multilineBasic(): String {
            i += 3
            if (!atEnd() && peek() == '\r' && i + 1 < s.length && s[i + 1] == '\n') i++
            if (!atEnd() && peek() == '\n') {
                i++
                line++
            }
            val sb = StringBuilder()
            while (true) {
                if (atEnd()) fail("unterminated multi-line string")
                val c = peek()
                when {
                    s.startsWith("\"\"\"", i) -> {
                        i += 3
                        // up to two extra quotes belong to the content
                        var extra = 0
                        while (extra < 2 && !atEnd() && peek() == '"') {
                            sb.append('"')
                            i++
                            extra++
                        }
                        return sb.toString()
                    }
                    c == '\\' -> {
                        // a line-ending backslash trims the newline and following whitespace
                        var k = i + 1
                        while (k < s.length && (s[k] == ' ' || s[k] == '\t')) k++
                        if (k < s.length && (s[k] == '\n' || (s[k] == '\r' && k + 1 < s.length && s[k + 1] == '\n'))) {
                            i = k
                            while (!atEnd() && (peek() == ' ' || peek() == '\t' || peek() == '\r' || peek() == '\n')) {
                                if (peek() == '\n') line++
                                i++
                            }
                        } else {
                            escape(sb)
                        }
                    }
                    c == '\n' -> {
                        sb.append(c)
                        i++
                        line++
                    }
                    c < ' ' && c != '\t' && c != '\r' || c == '\u007F' -> fail("control character in a string; escape it")
                    else -> {
                        sb.append(c)
                        i++
                    }
                }
            }
        }

        private fun multilineLiteral(): String {
            i += 3
            if (!atEnd() && peek() == '\r' && i + 1 < s.length && s[i + 1] == '\n') i++
            if (!atEnd() && peek() == '\n') {
                i++
                line++
            }
            val sb = StringBuilder()
            while (true) {
                if (atEnd()) fail("unterminated multi-line literal string")
                if (s.startsWith("'''", i)) {
                    i += 3
                    var extra = 0
                    while (extra < 2 && !atEnd() && peek() == '\'') {
                        sb.append('\'')
                        i++
                        extra++
                    }
                    return sb.toString()
                }
                val c = peek()
                if (c == '\n') line++
                sb.append(c)
                i++
            }
        }
    }

    private val INT = Regex("""[+-]?(0|[1-9](_?[0-9])*)|0x[0-9a-fA-F](_?[0-9a-fA-F])*|0o[0-7](_?[0-7])*|0b[01](_?[01])*""")
    private val FLOAT = Regex("""[+-]?(0|[1-9](_?[0-9])*)(\.[0-9](_?[0-9])*)?([eE][+-]?[0-9](_?[0-9])*)?""")
    private val SPECIAL_FLOAT = Regex("""[+-]?(inf|nan)""")
    private val DATE_ONLY = Regex("""\d{4}-\d{2}-\d{2}""")
    private val DATE = Regex(
        """\d{4}-\d{2}-\d{2}([Tt ]\d{2}:\d{2}:\d{2}(\.\d+)?([Zz]|[+-]\d{2}:\d{2})?)?|\d{2}:\d{2}:\d{2}(\.\d+)?""",
    )
}

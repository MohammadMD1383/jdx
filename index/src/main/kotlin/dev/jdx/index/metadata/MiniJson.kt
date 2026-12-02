package dev.jdx.index.metadata

/**
 * A strict, dependency-free JSON reader for the metadata checker (issue #179).
 *
 * RFC 8259 only: no comments, no trailing commas, no NaN, exactly one value
 * and nothing after it. A UTF-8 byte-order mark is allowed. Objects become
 * [LinkedHashMap]s (a repeated key keeps the last value, as Gson does),
 * arrays [List]s, numbers [Long] or [Double], strings [String], plus
 * [Boolean] and `null`. Nesting is capped at [MAX_DEPTH] so a hostile file
 * cannot overflow the stack. Failures are [JsonError] with a line and column.
 */
internal object MiniJson {

    const val MAX_DEPTH: Int = 64

    class JsonError(message: String, val line: Int, val column: Int) :
        Exception("line $line, column $column: $message")

    /** Parses [text]; throws [JsonError] when it is not exactly one well-formed JSON value. */
    fun parse(text: String): Any? {
        val reader = Reader(text.removePrefix("\uFEFF"))
        reader.skipWhitespace()
        val value = reader.readValue(0)
        reader.skipWhitespace()
        if (!reader.atEnd()) reader.fail("unexpected content after the JSON value")
        return value
    }

    private class Reader(private val s: String) {
        private var i = 0

        fun atEnd(): Boolean = i >= s.length

        fun fail(message: String): Nothing {
            var line = 1
            var column = 1
            for (k in 0 until minOf(i, s.length)) {
                if (s[k] == '\n') {
                    line++
                    column = 1
                } else {
                    column++
                }
            }
            throw JsonError(message, line, column)
        }

        fun skipWhitespace() {
            while (i < s.length && (s[i] == ' ' || s[i] == '\t' || s[i] == '\n' || s[i] == '\r')) i++
        }

        fun readValue(depth: Int): Any? {
            if (depth > MAX_DEPTH) fail("nesting deeper than $MAX_DEPTH levels")
            if (atEnd()) fail("unexpected end of file, expected a value")
            return when (val c = s[i]) {
                '{' -> readObject(depth)
                '[' -> readArray(depth)
                '"' -> readString()
                't' -> literal("true", true)
                'f' -> literal("false", false)
                'n' -> literal("null", null)
                else -> if (c == '-' || c in '0'..'9') readNumber() else fail("unexpected character '$c'")
            }
        }

        private fun literal(word: String, value: Any?): Any? {
            if (!s.startsWith(word, i)) fail("invalid literal, expected '$word'")
            i += word.length
            return value
        }

        private fun readObject(depth: Int): Map<String, Any?> {
            i++ // {
            val out = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (!atEnd() && s[i] == '}') {
                i++
                return out
            }
            while (true) {
                skipWhitespace()
                if (atEnd() || s[i] != '"') fail("expected a string key")
                val key = readString()
                skipWhitespace()
                if (atEnd() || s[i] != ':') fail("expected ':' after the key \"$key\"")
                i++
                skipWhitespace()
                out[key] = readValue(depth + 1)
                skipWhitespace()
                if (atEnd()) fail("unexpected end of file inside an object")
                when (s[i]) {
                    ',' -> i++
                    '}' -> {
                        i++
                        return out
                    }
                    else -> fail("expected ',' or '}' after a value")
                }
            }
        }

        private fun readArray(depth: Int): List<Any?> {
            i++ // [
            val out = ArrayList<Any?>()
            skipWhitespace()
            if (!atEnd() && s[i] == ']') {
                i++
                return out
            }
            while (true) {
                skipWhitespace()
                out.add(readValue(depth + 1))
                skipWhitespace()
                if (atEnd()) fail("unexpected end of file inside an array")
                when (s[i]) {
                    ',' -> i++
                    ']' -> {
                        i++
                        return out
                    }
                    else -> fail("expected ',' or ']' after a value")
                }
            }
        }

        private fun readString(): String {
            i++ // opening quote
            val sb = StringBuilder()
            while (true) {
                if (atEnd()) fail("unterminated string")
                val c = s[i]
                when {
                    c == '"' -> {
                        i++
                        return sb.toString()
                    }
                    c == '\\' -> {
                        i++
                        if (atEnd()) fail("unterminated escape")
                        when (val e = s[i]) {
                            '"', '\\', '/' -> sb.append(e)
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (i + 4 >= s.length) fail("truncated \\u escape")
                                val hex = s.substring(i + 1, i + 5)
                                val code = hex.toIntOrNull(16)
                                if (code == null || hex.any { !it.isLetterOrDigit() }) fail("invalid \\u escape")
                                sb.append(code.toChar())
                                i += 4
                            }
                            else -> fail("invalid escape '\\$e'")
                        }
                        i++
                    }
                    c < ' ' -> fail("control character in a string; escape it")
                    else -> {
                        sb.append(c)
                        i++
                    }
                }
            }
        }

        private fun readNumber(): Any {
            val start = i
            if (s[i] == '-') i++
            if (atEnd()) fail("invalid number")
            if (s[i] == '0') {
                i++
            } else if (s[i] in '1'..'9') {
                while (!atEnd() && s[i] in '0'..'9') i++
            } else {
                fail("invalid number")
            }
            var integral = true
            if (!atEnd() && s[i] == '.') {
                integral = false
                i++
                if (atEnd() || s[i] !in '0'..'9') fail("digits expected after '.'")
                while (!atEnd() && s[i] in '0'..'9') i++
            }
            if (!atEnd() && (s[i] == 'e' || s[i] == 'E')) {
                integral = false
                i++
                if (!atEnd() && (s[i] == '+' || s[i] == '-')) i++
                if (atEnd() || s[i] !in '0'..'9') fail("digits expected in the exponent")
                while (!atEnd() && s[i] in '0'..'9') i++
            }
            val text = s.substring(start, i)
            return if (integral) text.toLongOrNull() ?: text.toDouble() else text.toDouble()
        }
    }
}

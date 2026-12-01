package dev.jdx.index.refs

import dev.jdx.index.artifact.ResourceEntries

/**
 * Extracts translation key/value pairs from Minecraft language files
 * (`assets/<namespace>/lang/<locale>.json`, issue #172) for `jdx literals`.
 *
 * A JSON lang file is one flat JSON object of string keys to string values,
 * so a small reader is enough: no JSON dependency, no nesting. Non-string
 * values are skipped. Anything that is not a well-formed flat object degrades
 * to an empty list, never a throw.
 *
 * Pre-1.13 `.lang` files (`assets/<namespace>/lang/<locale>.lang`, issue
 * #181) are `key=value` lines, read the way Minecraft 1.12 reads them: split
 * on the first `=`, no escapes, value kept as written; blank lines, `#`
 * comment lines and lines without `=` are skipped.
 *
 * Entries are first-wins deduplicated per key and sorted by key, then value.
 */
public object LangJsonLiteralExtractor {

    /** One translation entry found in a lang file. */
    public data class LangOccurrence(
        public val path: String,
        public val key: String,
        public val value: String,
    )

    /**
     * `true` for `assets/<namespace>/lang/<file>.json` or `<file>.lang`
     * (case-insensitive extension), at the jar root or under
     * `META-INF/versions/N/`.
     */
    public fun isLangPath(path: String): Boolean {
        val extensionLength = when {
            path.endsWith(".json", ignoreCase = true) -> ".json".length
            path.endsWith(".lang", ignoreCase = true) -> ".lang".length
            else -> return false
        }
        val segments = path.split('/')
        if (segments.size < 4) return false
        val n = segments.size
        return segments[n - 4] == "assets" && segments[n - 2] == "lang" &&
            segments[n - 3].isNotEmpty() && segments[n - 1].length > extensionLength
    }

    /** Parses [bytes] at [path]. Never throws; malformed text yields an empty list. */
    public fun extract(path: String, bytes: ByteArray): List<LangOccurrence> {
        if (!isLangPath(path)) return emptyList()
        val text = ResourceEntries.decodeText(bytes) ?: return emptyList()
        val pairs = if (path.endsWith(".lang", ignoreCase = true)) {
            readKeyValueLines(text)
        } else {
            try {
                FlatObjectReader(text).read()
            } catch (_: MalformedLang) {
                return emptyList()
            }
        }
        val hits = LinkedHashMap<String, LangOccurrence>()
        for ((key, value) in pairs) {
            if (key.isEmpty() || key in hits) continue
            hits[key] = LangOccurrence(path = path, key = key, value = value)
        }
        return hits.values.sortedWith(compareBy({ it.key }, { it.value }))
    }

    /** Reads pre-1.13 `key=value` lines (issue #181); never throws. */
    private fun readKeyValueLines(text: String): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        for (rawLine in text.removePrefix("\uFEFF").lineSequence()) {
            val line = rawLine.removeSuffix("\r")
            if (line.isBlank() || line.trimStart().startsWith("#")) continue
            val separator = line.indexOf('=')
            if (separator <= 0) continue
            out.add(line.substring(0, separator).trim() to line.substring(separator + 1))
        }
        return out
    }

    private class MalformedLang : Exception()

    /** Reads `{ "k": "v", ... }`; values that are not strings are skipped. */
    private class FlatObjectReader(private val text: String) {
        private var pos = 0

        fun read(): List<Pair<String, String>> {
            val out = mutableListOf<Pair<String, String>>()
            if (pos < text.length && text[pos] == '\uFEFF') pos++
            skipWs()
            expect('{')
            skipWs()
            if (peek() == '}') {
                pos++
                return out
            }
            while (true) {
                skipWs()
                val key = readString()
                skipWs()
                expect(':')
                skipWs()
                if (peek() == '"') {
                    out.add(key to readString())
                } else {
                    skipValue()
                }
                skipWs()
                when (next()) {
                    ',' -> continue
                    '}' -> return out
                    else -> throw MalformedLang()
                }
            }
        }

        private fun peek(): Char = if (pos < text.length) text[pos] else throw MalformedLang()

        private fun next(): Char = peek().also { pos++ }

        private fun expect(c: Char) {
            if (next() != c) throw MalformedLang()
        }

        private fun skipWs() {
            while (pos < text.length && text[pos].isWhitespace()) pos++
        }

        private fun readString(): String {
            expect('"')
            val sb = StringBuilder()
            while (true) {
                when (val c = next()) {
                    '"' -> return sb.toString()
                    '\\' -> when (val e = next()) {
                        '"', '\\', '/' -> sb.append(e)
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            if (pos + 4 > text.length) throw MalformedLang()
                            val hex = text.substring(pos, pos + 4)
                            val code = hex.toIntOrNull(16) ?: throw MalformedLang()
                            sb.append(code.toChar())
                            pos += 4
                        }
                        else -> throw MalformedLang()
                    }
                    else -> sb.append(c)
                }
            }
        }

        /** Skips a number, literal, array or object value (nesting-aware). */
        private fun skipValue() {
            var depth = 0
            while (true) {
                val c = peek()
                when {
                    c == '"' -> readString().also { if (depth == 0) return }
                    c == '{' || c == '[' -> { depth++; pos++ }
                    c == '}' || c == ']' -> {
                        if (depth == 0) return
                        depth--
                        pos++
                        if (depth == 0) return
                    }
                    c == ',' && depth == 0 -> return
                    else -> pos++
                }
            }
        }
    }
}

package dev.jdx.index.usages

/**
 * Textual source-dir scan for `usages` (T-031, D-010).
 *
 * Bytecode edges (T-029/T-030) know call vs read vs write; a source dir has no
 * edges, only text. This scanner reports whole-word mentions of one simple
 * name (`Lib`, `greet`) as `(relativePath, line)` pairs — the service renders
 * them as `ref` [dev.jdx.core.render.UsageHit] rows (`fromRef =
 * <relpath>:<line>`). Whole-word (not substring): `greet` matches
 * `greet(` and `x.greet`, never `greetings`.
 *
 * Pure over lines (test-first): [mentionsInLines] takes the file's lines and
 * the wanted simple name; directory walking lives in [scanSourceDir]. Neither
 * throws on agent-reachable input — unreadable files read as no mentions.
 */
public object SourceUsages {

    /** Source file kinds scanned: Java and Kotlin (T-039 owns `.kt` bodies; mentions are plain text). */
    public fun isSourceFile(name: String): Boolean = name.endsWith(".java") || name.endsWith(".kt")

    /**
     * Line numbers (1-based) in [lines] holding a whole-word mention of [simpleName].
     * Blank names match nothing; matching is case-sensitive (Java/Kotlin identifiers are).
     */
    public fun mentionsInLines(lines: List<String>, simpleName: String): List<Int> {
        if (simpleName.isEmpty()) return emptyList()
        if (simpleName.any { !it.isLetterOrDigit() && it != '_' && it != '$' }) return emptyList()
        val result = ArrayList<Int>()
        for ((index, line) in lines.withIndex()) {
            if (mentionsInLine(line, simpleName)) result.add(index + 1)
        }
        return result
    }

    /** One line's whole-word test: every match needs a non-identifier char (or edge) on both sides. */
    internal fun mentionsInLine(line: String, simpleName: String): Boolean {
        var from = 0
        while (true) {
            val at = line.indexOf(simpleName, from)
            if (at < 0) return false
            val before = if (at == 0) null else line[at - 1]
            val end = at + simpleName.length
            val after = if (end >= line.length) null else line[end]
            if (isWordChar(before).not() && isWordChar(after).not()) return true
            from = at + 1
        }
    }

    private fun isWordChar(char: Char?): Boolean =
        char != null && (char.isLetterOrDigit() || char == '_' || char == '$')

    /** One textual mention: the path relative to the scanned root plus the 1-based line. */
    public data class SourceMention(val relativePath: String, val line: Int, val kind: String = "ref")

    private val declarationLeaders = setOf(
        "void", "fun", "class", "interface", "enum", "record", "object",
        "int", "long", "short", "byte", "char", "boolean", "float", "double",
        "val", "var",
    )

    /**
     * Best-effort kind of the mentions of [simpleName] on one source line (issue #182).
     * Not a parse: comments and string literals are blanked, then each occurrence is read
     * from its neighbours. `new Name` is `new`; a member followed by `(` is `call` unless
     * it looks like a declaration (`void greet(`, `fun greet(`), in which case `ref`;
     * a member assigned (`=`, `+=`, `++`, `--`) is `write`; any other member mention is
     * `read`; a type mention is `ref`. When occurrences on one line disagree, the most
     * specific wins: new, call, write, read, ref.
     */
    public fun kindOfLine(line: String, simpleName: String, memberQuery: Boolean): String {
        val code = blankLiteralsAndComments(line)
        val kinds = LinkedHashSet<String>()
        var from = 0
        while (true) {
            val at = code.indexOf(simpleName, from)
            if (at < 0) break
            val before = if (at == 0) null else code[at - 1]
            val end = at + simpleName.length
            val after = if (end >= code.length) null else code[end]
            if (!isWordChar(before) && !isWordChar(after)) {
                kinds.add(classifyOccurrence(code, at, end, memberQuery))
            }
            from = at + 1
        }
        for (k in listOf("new", "call", "write", "read", "ref")) if (k in kinds) return k
        return "ref"
    }

    private fun classifyOccurrence(code: String, at: Int, end: Int, memberQuery: Boolean): String {
        var b = at - 1
        while (b >= 0 && code[b] == ' ') b--
        val prevChar = if (b >= 0) code[b] else null
        var wordEnd = b + 1
        while (b >= 0 && isWordChar(code[b])) b--
        val prevWord = code.substring(b + 1, wordEnd)
        var a = end
        while (a < code.length && code[a] == ' ') a++
        val nextChar = if (a < code.length) code[a] else null
        val next2 = if (a + 1 < code.length) code[a + 1] else null
        if (!memberQuery) {
            return if (prevWord == "new" && (b < 0 || !isWordChar(code[b]))) "new" else "ref"
        }
        if (prevChar == ':' && b >= 0 && code[b] == ':') return "ref"
        if (nextChar == '(') {
            val qualified = prevChar == '.'
            return if (!qualified && prevWord in declarationLeaders) "ref" else "call"
        }
        if (prevChar == '+' && b >= 0 && code[b] == '+') return "write"
        if (prevChar == '-' && b >= 0 && code[b] == '-') return "write"
        if (nextChar == '+' && next2 == '+') return "write"
        if (nextChar == '-' && next2 == '-') return "write"
        if (nextChar == '=' && next2 != '=') return "write"
        if (nextChar != null && nextChar in "+-*/%&|^" && next2 == '=') return "write"
        if ((nextChar == '<' || nextChar == '>') && a + 2 < code.length && code[a + 2] == '=' && code[a + 1] == nextChar) return "write"
        return "read"
    }

    /** Replaces string/char literal contents and `//` comments with spaces, keeping length and columns. */
    private fun blankLiteralsAndComments(line: String): String {
        val out = StringBuilder(line)
        var i = 0
        while (i < line.length) {
            val c = line[i]
            if (c == '/' && i + 1 < line.length && line[i + 1] == '/') {
                for (j in i until line.length) out.setCharAt(j, ' ')
                break
            }
            if (c == '"' || c == '\'') {
                val quote = c
                var j = i + 1
                while (j < line.length && line[j] != quote) {
                    if (line[j] == '\\') {
                        out.setCharAt(j, ' ')
                        j++
                    }
                    if (j < line.length) out.setCharAt(j, ' ')
                    j++
                }
                i = j + 1
                continue
            }
            i++
        }
        return out.toString()
    }

    /**
     * Scans [root] for [simpleName] mentions: walks regular `.java`/`.kt` files,
     * reads each as UTF-8 lines (unreadable/undecodable files read as no mentions),
     * returns sorted `(relativePath, line)` pairs. Never throws.
     */
    public fun scanSourceDir(
        root: java.nio.file.Path,
        simpleName: String,
        memberQuery: Boolean = false,
    ): List<SourceMention> {
        val out = ArrayList<SourceMention>()
        try {
            java.nio.file.Files.walk(root).use { stream ->
                stream.filter { java.nio.file.Files.isRegularFile(it) }.forEach { path ->
                    val name = path.fileName?.toString() ?: return@forEach
                    if (!isSourceFile(name)) return@forEach
                    val lines = runCatching {
                        java.nio.file.Files.readAllLines(path, Charsets.UTF_8)
                    }.getOrNull() ?: return@forEach
                    // Slash-joined, never toString: Windows renders `\`
                    // separators, while jdx paths read `/` everywhere else
                    // (zip entries, class names) — agents get one spelling.
                    val relative = runCatching { root.relativize(path).joinToString("/") }
                        .getOrNull() ?: name
                    for (line in mentionsInLines(lines, simpleName)) {
                        out.add(SourceMention(relative, line, kindOfLine(lines[line - 1], simpleName, memberQuery)))
                    }
                }
            }
        } catch (e: Exception) {
            return out.sortedWith(compareBy({ it.relativePath }, { it.line }))
        }
        return out.sortedWith(compareBy({ it.relativePath }, { it.line }))
    }
}

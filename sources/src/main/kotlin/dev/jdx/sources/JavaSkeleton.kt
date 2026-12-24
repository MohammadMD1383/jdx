package dev.jdx.sources

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.SimpleName

/**
 * Decompiled Java reduced to its declarations (issue #373), at unchanged length and line
 * breaks: member bodies and imports are blank, and names Java forbids are replaced. Finding a
 * member needs no more than this, so a place no parser accepts costs nothing when it is inside
 * a body.
 */
internal class JavaSkeleton(val text: String, private val replacedNames: Map<Position, String>) {

    /** 1-based, like JavaParser's. */
    internal data class Position(val line: Int, val column: Int)

    /** Gives the names in the parsed [unit] back their original spelling, so `Flow#catch` is found. */
    fun restoreNames(unit: CompilationUnit) {
        for (name in unit.findAll(SimpleName::class.java)) {
            val begin = name.range.orElse(null)?.begin ?: continue
            replacedNames[Position(begin.line, begin.column)]?.let { name.identifier = it }
        }
    }
}

/**
 * The skeleton of [text], or `null` when its quotes, comments or brackets do not pair up: then
 * nobody can tell where a member ends.
 */
internal fun javaSkeleton(text: String): JavaSkeleton? {
    val tokens = lexJava(text) ?: return null
    return SkeletonBuilder(text, tokens).build()
}

private enum class JavaTokenKind { WORD, NUMBER, LITERAL, SYMBOL }

/** One token; comments and white space are left out. */
private class JavaToken(val kind: JavaTokenKind, val text: String, val start: Int) {
    val end: Int get() = start + text.length
}

private fun lexJava(text: String): List<JavaToken>? {
    val tokens = mutableListOf<JavaToken>()
    var i = 0
    fun add(kind: JavaTokenKind, end: Int) {
        tokens.add(JavaToken(kind, text.substring(i, end), i))
        i = end
    }
    while (i < text.length) {
        val c = text[i]
        when {
            c.isWhitespace() -> i++
            text.startsWith("//", i) -> i = text.indexOf('\n', i).let { if (it < 0) text.length else it }
            text.startsWith("/*", i) -> i = text.indexOf("*/", i + 2).let { if (it < 0) return null else it + 2 }
            text.startsWith("\"\"\"", i) -> add(JavaTokenKind.LITERAL, literalEnd(text, i, "\"\"\"") ?: return null)
            c == '"' || c == '\'' -> add(JavaTokenKind.LITERAL, literalEnd(text, i, c.toString()) ?: return null)
            Character.isJavaIdentifierStart(c) -> add(JavaTokenKind.WORD, wordEnd(text, i))
            c.isDigit() -> {
                // `.1` after a name is an anonymous class (`Foo.1`), never a fraction.
                val inName = tokens.size >= 2 && tokens.last().text in NAME_DOTS &&
                    tokens[tokens.size - 2].let { it.kind == JavaTokenKind.WORD || it.kind == JavaTokenKind.NUMBER }
                val end = if (inName) digitsEnd(text, i) else numberEnd(text, i)
                add(JavaTokenKind.NUMBER, end)
            }
            text.startsWith("...", i) -> add(JavaTokenKind.SYMBOL, i + 3)
            text.startsWith("..", i) -> add(JavaTokenKind.SYMBOL, i + 2)
            else -> add(JavaTokenKind.SYMBOL, i + 1)
        }
    }
    return tokens
}

private val NAME_DOTS = setOf(".", "..")

private fun wordEnd(text: String, start: Int): Int {
    var end = start
    while (end < text.length && Character.isJavaIdentifierPart(text[end])) end++
    return end
}

private fun digitsEnd(text: String, start: Int): Int {
    var end = start
    while (end < text.length && text[end].isDigit()) end++
    return end
}

/** A number with its fraction, which would otherwise read as the class `0` in `2.0`. */
private fun numberEnd(text: String, start: Int): Int {
    val end = wordEnd(text, start)
    val hasFraction = text.getOrNull(end) == '.' && text.getOrNull(end + 1)?.isDigit() == true
    return if (hasFraction) wordEnd(text, end + 1) else end
}

private fun literalEnd(text: String, start: Int, quote: String): Int? {
    var i = start + quote.length
    while (i < text.length) {
        when {
            text[i] == '\\' -> i += 2
            text.startsWith(quote, i) -> return i + quote.length
            text[i] == '\n' && quote.length == 1 -> return null
            else -> i++
        }
    }
    return null
}

private class SkeletonBuilder(private val text: String, private val tokens: List<JavaToken>) {
    private val out = StringBuilder(text)
    private val replaced = mutableMapOf<Int, String>()

    fun build(): JavaSkeleton? {
        var typeDepth = 0
        var parens = 0
        // First token of the declaration being read.
        var headerStart = 0
        var i = 0
        while (i < tokens.size) {
            when (tokens[i].text) {
                "(" -> parens++
                ")" -> if (--parens < 0) return null
                ";" -> if (parens == 0) {
                    if (tokens[headerStart].text == "import") blank(tokens[headerStart].start, tokens[i].end)
                    headerStart = i + 1
                }
                "{" -> if (parens == 0 && declaresType(headerStart, i)) {
                    typeDepth++
                    headerStart = i + 1
                } else {
                    val close = closingBrace(i) ?: return null
                    blank(tokens[i].end, tokens[close].start)
                    i = close
                    if (parens == 0) headerStart = i + 1
                }
                "}" -> {
                    if (parens != 0 || --typeDepth < 0) return null
                    headerStart = i + 1
                }
                else -> replaceForbidden(i)
            }
            i++
        }
        if (parens != 0 || typeDepth != 0) return null
        return JavaSkeleton(out.toString(), positionsOf(replaced))
    }

    /** Whether the brace at [open] starts the body of a type rather than of a member. */
    private fun declaresType(headerStart: Int, open: Int): Boolean {
        for (k in headerStart until open - 1) {
            val isDeclared = tokens[k + 1].kind == JavaTokenKind.WORD || tokens[k + 1].kind == JavaTokenKind.NUMBER
            when (tokens[k].text) {
                // A field initialiser: whatever it opens is not a declared type.
                "=" -> if (parensBetween(headerStart, k) == 0) return false
                "class", "interface", "enum" -> if (isDeclared) return true
                "record" -> if (isDeclared && k + 2 < open && tokens[k + 2].text in RECORD_HEADER) return true
            }
        }
        return false
    }

    private fun parensBetween(from: Int, to: Int): Int =
        (from until to).count { tokens[it].text == "(" } - (from until to).count { tokens[it].text == ")" }

    private fun closingBrace(open: Int): Int? {
        var depth = 0
        for (k in open until tokens.size) {
            if (tokens[k].text == "{") depth++
            if (tokens[k].text == "}" && --depth == 0) return k
        }
        return null
    }

    private fun blank(from: Int, to: Int) {
        for (k in from until to) if (out[k] != '\n' && out[k] != '\r') out.setCharAt(k, ' ')
    }

    /**
     * Names the class file may hold and Java text may not: a keyword (Kotlin's `Flow.catch`),
     * the number of an anonymous class, and the empty segment in `asFlow..inlined`. Also
     * an array as one of several type bounds.
     */
    private fun replaceForbidden(i: Int) {
        val token = tokens[i]
        val before = tokens.getOrNull(i - 1)
        val after = tokens.getOrNull(i + 1)?.text ?: return
        when {
            token.text == ".." -> out.setCharAt(token.start + 1, '$')
            // `<C extends Object[] & R>`: Kotlin allows an array among several bounds.
            token.text == "[" && after == "]" && tokens.getOrNull(i + 2)?.text == "&" -> blank(token.start, tokens[i + 1].end)
            token.kind == JavaTokenKind.NUMBER && isClassNumber(i) -> replaceWord(token)
            token.text !in RESERVED -> Unit
            after == "(" -> if (before != null && endsType(before) && token.text !in PRIMITIVES) replaceWord(token)
            after in AFTER_NAME -> if (before != null && endsType(before)) replaceWord(token)
        }
    }

    private fun isClassNumber(i: Int): Boolean {
        val before = tokens.getOrNull(i - 1) ?: return false
        val after = tokens.getOrNull(i + 1) ?: return false
        return before.text in NAME_DOTS || before.text in TYPE_WORDS ||
            after.kind == JavaTokenKind.WORD ||
            after.text == "." && tokens.getOrNull(i + 2)?.text == "INSTANCE" ||
            after.text == "<" && tokens.getOrNull(i + 2)?.text == "?"
    }

    /** Whether [token] can be the end of the type written before a declared name. */
    private fun endsType(token: JavaToken): Boolean =
        token.text in TYPE_ENDS || token.text in PRIMITIVES ||
            token.kind == JavaTokenKind.NUMBER || token.kind == JavaTokenKind.WORD && token.text !in RESERVED

    private fun replaceWord(token: JavaToken) {
        replaced[token.start] = token.text
        for (k in token.start until token.end) out.setCharAt(k, '$')
    }

    private fun positionsOf(offsets: Map<Int, String>): Map<JavaSkeleton.Position, String> {
        val lineStarts = listOf(0) + text.indices.filter { text[it] == '\n' }.map { it + 1 }
        return offsets.entries.associate { (offset, name) ->
            val line = lineStarts.binarySearch(offset).let { if (it >= 0) it else -it - 2 }
            JavaSkeleton.Position(line + 1, offset - lineStarts[line] + 1) to name
        }
    }
}

private val RECORD_HEADER = setOf("(", "<")
private val AFTER_NAME = setOf(";", "=", ",", ")", "[")
private val TYPE_ENDS = setOf(">", "]", "...")
private val TYPE_WORDS = setOf("new", "class", "extends", "implements", "throws")
private val PRIMITIVES = setOf("boolean", "byte", "char", "short", "int", "long", "float", "double", "void")
private val RESERVED = PRIMITIVES + setOf(
    "_", "abstract", "assert", "break", "case", "catch", "class", "const", "continue", "default",
    "do", "else", "enum", "extends", "final", "finally", "for", "goto", "if", "implements",
    "import", "instanceof", "interface", "native", "new", "package", "private", "protected",
    "public", "return", "static", "strictfp", "switch", "synchronized", "throw", "throws",
    "transient", "try", "volatile", "while",
)

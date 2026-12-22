package dev.jdx.sources

import dev.jdx.core.model.ScalaNames

/** What a scanned Scala declaration is. */
public enum class ScalaDeclKind { CLASS, OBJECT, DEF, VAL, CLASS_PARAMETER }

/**
 * One declaration found in a `.scala` file by [scanScala]. [owner] and [names] use the
 * class-file spelling (`a/b/Outer$Inner`, `$plus`), so they compare with bytecode.
 */
public data class ScalaDecl(
    public val kind: ScalaDeclKind,
    /** Internal name of the class or object that holds it; a package path ending in `/` at top level. */
    public val owner: String,
    /** The declared names: one, except for `val a, b = …`. A constructor is `<init>`. */
    public val names: List<String>,
    /** Parameters over all lists, evidence parameters of context bounds included. */
    public val parameterCount: Int,
    public val startLine: Int,
    public val endLine: Int,
    /** The scaladoc right before it, without delimiters, and its lines. */
    public val doc: String?,
    public val docLines: IntRange?,
    /** Why this extent cannot be trusted, or `null` when it can. */
    public val doubt: String?,
)

/** The outcome of scanning one file: its declarations, or why nothing in it can be trusted. */
public sealed interface ScalaScan {
    public data class Scanned(val declarations: List<ScalaDecl>) : ScalaScan
    public data class Refused(val reason: String) : ScalaScan
}

/**
 * Finds declarations and their extents in Scala source, without parsing expressions
 * (issue #351). It lexes the file, applies Scala's own rule for when a line break ends a
 * statement, and reads only declaration headers. Never throws.
 *
 * Built to be sure or silent: unbalanced delimiters, XML literals and unterminated
 * strings refuse the whole file, and a declaration whose end depends on something not
 * modelled (Scala 3 indentation, a leading operator) carries a [ScalaDecl.doubt].
 */
public fun scanScala(text: String): ScalaScan = try {
    val tokens = ScalaLexer(text).tokens()
    ScalaScan.Scanned(ScalaDeclarations(text, tokens).read())
} catch (refusal: ScalaScanRefusal) {
    ScalaScan.Refused(refusal.message ?: "not readable")
}

private class ScalaScanRefusal(message: String) : RuntimeException(message)

private enum class ScalaTokenKind { ID, OPERATOR, LITERAL, OPEN, CLOSE, PUNCTUATION }

private class ScalaToken(
    val kind: ScalaTokenKind,
    val text: String,
    val start: Int,
    val end: Int,
    val line: Int,
    val endLine: Int,
    /** Line breaks since the previous token; comments in between do not count as blank lines. */
    val newlines: Int,
    /** Column of the first token on this token's line. */
    val indentation: Int,
    /** Start and end offsets of the scaladoc directly before, if any. */
    val doc: IntRange?,
    val isQuoted: Boolean = false,
) {
    fun isWord(word: String) = kind == ScalaTokenKind.ID && !isQuoted && text == word
    fun isPunctuation(sign: String) = kind != ScalaTokenKind.LITERAL && !isQuoted && text == sign
}

// -- lexer --------------------------------------------------------------------------

private class ScalaLexer(private val text: String) {
    private var at = 0
    private var line = 1
    private var newlines = 0
    private var indentation = 0
    private var lineHasToken = false
    private var lineStart = 0
    private var doc: IntRange? = null
    private val out = ArrayList<ScalaToken>()

    fun tokens(): List<ScalaToken> {
        run(untilBrace = false)
        return out
    }

    /** Lexes to the end, or for an interpolated `${ … }` to its closing brace. */
    private fun run(untilBrace: Boolean) {
        val nesting = ArrayDeque<Char>()
        while (at < text.length) {
            val char = text[at]
            when {
                char == '\n' -> newline()
                char.isWhitespace() -> at++
                text.startsWith("//", at) -> while (at < text.length && text[at] != '\n') at++
                text.startsWith("/*", at) -> blockComment()
                char == '"' -> literal { string(interpolated = false) }
                char == '\'' -> quote()
                char == '`' -> backquoted()
                char in "([{" -> {
                    nesting.addLast(char)
                    emit(ScalaTokenKind.OPEN, at, at + 1)
                }
                char in ")]}" -> {
                    if (char == '}' && untilBrace && nesting.isEmpty()) return
                    val open = nesting.removeLastOrNull() ?: refuse("unmatched '$char'")
                    if (CLOSERS.getValue(open) != char) refuse("'$open' closed by '$char'")
                    emit(ScalaTokenKind.CLOSE, at, at + 1)
                }
                char in ";,." && !(char == '.' && text.getOrNull(at + 1)?.isDigit() == true) -> emit(ScalaTokenKind.PUNCTUATION, at, at + 1)
                char.isDigit() || char == '.' -> number()
                isWordStart(char) -> word()
                isOperatorChar(char) -> operator()
                else -> refuse("unexpected character '$char'")
            }
        }
        if (untilBrace) refuse("unterminated interpolation")
        if (nesting.isNotEmpty()) refuse("unclosed '${nesting.last()}'")
    }

    private fun refuse(reason: String): Nothing = throw ScalaScanRefusal("$reason at line $line")

    private fun newline() {
        at++
        line++
        newlines++
        lineStart = at
        lineHasToken = false
    }

    private fun emit(kind: ScalaTokenKind, start: Int, end: Int, isQuoted: Boolean = false, startLine: Int = line, name: String = text.substring(start, end)) {
        if (!lineHasToken) indentation = start - lineStart
        out.add(ScalaToken(kind, name, start, end, startLine, line, newlines, indentation, doc, isQuoted))
        lineHasToken = true
        newlines = 0
        doc = null
        at = end
    }

    /** Runs [scan], which moves [at] over a literal, and emits it as one token. */
    private fun literal(from: Int = at, scan: () -> Unit) {
        val startLine = line
        val column = from - lineStart
        val isFirst = !lineHasToken
        scan()
        val indentationBefore = if (isFirst) column else indentation
        out.add(ScalaToken(ScalaTokenKind.LITERAL, "\"\"", from, at, startLine, line, newlines, indentationBefore, doc))
        indentation = indentationBefore
        lineHasToken = true
        newlines = 0
        doc = null
    }

    private fun blockComment() {
        val start = at
        var depth = 0
        do {
            when {
                at >= text.length -> refuse("unterminated comment")
                text.startsWith("/*", at) -> {
                    depth++
                    at += 2
                }
                text.startsWith("*/", at) -> {
                    depth--
                    at += 2
                }
                else -> {
                    if (text[at] == '\n') {
                        line++
                        lineStart = at + 1
                        lineHasToken = false
                        // A comment over several lines separates like one line break.
                        if (newlines == 0) newlines = 1
                    }
                    at++
                }
            }
        } while (depth > 0)
        if (text.startsWith("/**", start) && at - start > 4) doc = start until at
    }

    private fun string(interpolated: Boolean) {
        if (text.startsWith("\"\"\"", at)) {
            at += 3
            while (true) {
                if (at >= text.length) refuse("unterminated string")
                if (text.startsWith("\"\"\"", at)) {
                    at += 3
                    // `""""` ends with a quote that belongs to the string.
                    while (at < text.length && text[at] == '"') at++
                    return
                }
                stringChar(interpolated)
            }
        }
        at++
        while (true) {
            if (at >= text.length || text[at] == '\n') refuse("unterminated string")
            when (text[at]) {
                '"' -> {
                    at++
                    return
                }
                '\\' -> at += 2
                else -> stringChar(interpolated)
            }
        }
    }

    private fun stringChar(interpolated: Boolean) {
        if (text[at] == '\n') {
            line++
            lineStart = at + 1
        }
        if (interpolated && text.startsWith("\${", at)) {
            // The embedded code is lexed for its delimiters, then dropped: it declares nothing.
            val kept = out.size
            val saved = Triple(newlines, indentation, lineHasToken)
            at += 2
            run(untilBrace = true)
            while (out.size > kept) out.removeAt(out.size - 1)
            newlines = saved.first
            indentation = saved.second
            lineHasToken = saved.third
            at++
        } else if (interpolated && text.startsWith("$$", at)) {
            at += 2
        } else {
            at++
        }
    }

    /** `'a'`, `'\n'`, or a lone quote: a symbol (`'name`) or a Scala 3 quotation. */
    private fun quote() {
        when {
            text.getOrNull(at + 1) == '\\' -> literal {
                val close = text.indexOf('\'', at + 3)
                if (close == -1 || close - at > 8) refuse("unterminated character")
                at = close + 1
            }
            text.getOrNull(at + 2) == '\'' && text[at + 1] != '\n' -> literal { at += 3 }
            // A character outside the basic plane takes two.
            text.getOrNull(at + 1)?.isHighSurrogate() == true && text.getOrNull(at + 3) == '\'' -> literal { at += 4 }
            text.getOrNull(at + 1)?.let(::isWordStart) == true -> literal {
                at++
                while (at < text.length && isWordPart(text[at])) at++
            }
            else -> refuse("quotation '${text.substring(at, minOf(at + 4, text.length)).replace("\n", " ")}'")
        }
    }

    private fun backquoted() {
        val close = text.indexOf('`', at + 1)
        if (close == -1 || '\n' in text.substring(at, close)) refuse("unterminated backquote")
        emit(ScalaTokenKind.ID, at, close + 1, isQuoted = true, name = text.substring(at + 1, close))
    }

    private fun number() = literal {
        while (at < text.length && (text[at].isLetterOrDigit() || text[at] == '_' ||
                text[at] == '.' && text.getOrNull(at + 1)?.isDigit() == true ||
                text[at] in "+-" && text[at - 1] in "eE" && !text.startsWith("0x", out.lastOrNull()?.end ?: 0))
        ) {
            at++
        }
    }

    private fun word() {
        val start = at
        var end = at
        while (end < text.length && isWordPart(text[end])) end++
        // `foo_+`: an underscore lets operator characters join the name.
        if (text[end - 1] == '_') while (end < text.length && isOperatorChar(text[end])) end++
        if (text.getOrNull(end) == '"') {
            at = end
            literal(start) { string(interpolated = true) }
            return
        }
        emit(ScalaTokenKind.ID, start, end)
    }

    private fun operator() {
        val start = at
        // `<tag`: XML has its own lexical rules, and none of them are here.
        val next = text.getOrNull(start + 1)
        val before = text.getOrNull(start - 1)
        if (text[start] == '<' && next != null && (next.isLetter() || next == '_' || next == '!' || next == '?') &&
            (before == null || before.isWhitespace() || before in "({")
        ) {
            refuse("XML literal")
        }
        var end = at
        while (end < text.length && isOperatorChar(text[end]) && !(end > start && (text.startsWith("//", end) || text.startsWith("/*", end)))) end++
        emit(ScalaTokenKind.OPERATOR, start, end)
    }

    private fun isWordStart(char: Char) = char.isLetter() || char == '_' || char == '$'
    private fun isWordPart(char: Char) = char.isLetterOrDigit() || char == '_' || char == '$'
    private fun isOperatorChar(char: Char): Boolean =
        char in "!#%&*+-/:<=>?@\\^|~" || char.code > 127 && Character.getType(char).toByte() in SYMBOL_TYPES

    private companion object {
        val CLOSERS = mapOf('(' to ')', '[' to ']', '{' to '}')
        val SYMBOL_TYPES = setOf(Character.MATH_SYMBOL, Character.OTHER_SYMBOL)
    }
}

// -- declarations --------------------------------------------------------------------

private class ScalaDeclarations(private val text: String, private val tokens: List<ScalaToken>) {
    private val out = ArrayList<ScalaDecl>()

    /** For each opening bracket, the index of its closing one. */
    private val closing = IntArray(tokens.size) { -1 }.also { closing ->
        val open = ArrayDeque<Int>()
        for ((index, token) in tokens.withIndex()) {
            if (token.kind == ScalaTokenKind.OPEN) open.addLast(index)
            if (token.kind == ScalaTokenKind.CLOSE) closing[open.removeLast()] = index
        }
    }

    fun read(): List<ScalaDecl> {
        topLevel(0, tokens.size, "")
        return out
    }

    private fun topLevel(from: Int, to: Int, packagePath: String) {
        var path = packagePath
        for (statement in statements(from, to)) {
            val first = statement.first
            if (!tokens[first].isWord("package")) {
                declaration(statement, path)
                continue
            }
            if (tokens.getOrNull(first + 1)?.isWord("object") == true) {
                val name = tokens.getOrNull(first + 2) ?: continue
                val brace = (first + 3..statement.last).firstOrNull { tokens[it].isPunctuation("{") } ?: continue
                body(brace, "$path${ScalaNames.encode(name.text)}/package$")
                continue
            }
            var at = first + 1
            while (at <= statement.last && (tokens[at].kind == ScalaTokenKind.ID || tokens[at].isPunctuation("."))) {
                if (tokens[at].kind == ScalaTokenKind.ID) path += ScalaNames.encode(tokens[at].text) + "/"
                at++
            }
            if (at <= statement.last && tokens[at].isPunctuation("{")) {
                topLevel(at + 1, closing[at], path)
                path = packagePath
            }
        }
    }

    private class Statement(val first: Int, val last: Int, var doubt: String? = null)

    /** Splits the tokens between two braces by Scala's rule for line breaks that end a statement. */
    private fun statements(from: Int, to: Int): List<Statement> {
        val found = ArrayList<Statement>()
        var start = -1
        var at = from
        while (at < to) {
            val token = tokens[at]
            if (token.isPunctuation(";")) {
                if (start != -1) found.add(Statement(start, at - 1))
                start = -1
                at++
                continue
            }
            if (start != -1 && endsBefore(at) && prefixEnd(start, at) != at) {
                found.add(Statement(start, at - 1))
                start = -1
            }
            if (start == -1) start = at
            at = if (token.kind == ScalaTokenKind.OPEN) closing[at] + 1 else at + 1
        }
        if (start != -1) found.add(Statement(start, to - 1))
        doubtOddLayout(found)
        return found
    }

    /**
     * The index after the annotations and modifiers at [from], not past [limit]. A line
     * break after them never ends a statement: `@tailrec` or `private[a]` above a `def`
     * belongs to it.
     */
    private fun prefixEnd(from: Int, limit: Int): Int {
        var at = annotationsEnd(from, limit)
        while (at < limit && tokens[at].kind == ScalaTokenKind.ID && !tokens[at].isQuoted && tokens[at].text in MODIFIERS) {
            at++
            if (at < limit && tokens[at].isPunctuation("[")) at = closing[at] + 1
        }
        return at
    }

    private fun annotationsEnd(from: Int, limit: Int): Int {
        var at = from
        while (at < limit && tokens[at].isPunctuation("@")) {
            // `@(deprecated @companionClass)("…")` annotates the annotation.
            at = if (at + 1 < limit && tokens[at + 1].isPunctuation("(")) closing[at + 1] + 1 else at + 2
            while (at + 1 < limit && tokens[at].isPunctuation(".")) at += 2
            while (at < limit && (tokens[at].isPunctuation("[") || tokens[at].isPunctuation("(")) && tokens[at].newlines == 0) at = closing[at] + 1
        }
        return at
    }

    private fun endsBefore(at: Int): Boolean {
        val next = tokens[at]
        val previous = tokens[at - 1]
        if (next.newlines == 0) return false
        // One line break before `{` still opens a body or a block argument.
        if (next.isPunctuation("{") && next.newlines == 1) return false
        // `a +` or `a max` before a single line break waits for its right operand.
        if (next.newlines == 1 && isInfix(at - 1) && !beginsDeclaration(next)) return false
        return canEnd(previous) && canBegin(next)
    }

    /** Whether the name at [index] sits right after an operand on the same line. */
    private fun isInfix(index: Int): Boolean {
        val name = tokens[index]
        val operand = tokens.getOrNull(index - 1) ?: return false
        val isName = name.kind == ScalaTokenKind.OPERATOR && name.text !in RESERVED_OPERATORS ||
            name.kind == ScalaTokenKind.ID && (name.isQuoted || name.text !in CANNOT_END && name.text !in LITERAL_WORDS)
        return isName && name.newlines == 0 && canEnd(operand) && !(operand.kind == ScalaTokenKind.OPERATOR)
    }

    private fun beginsDeclaration(token: ScalaToken): Boolean =
        token.isPunctuation("@") || token.kind == ScalaTokenKind.ID && !token.isQuoted && token.text in STATEMENT_WORDS

    private fun canEnd(token: ScalaToken): Boolean = when (token.kind) {
        ScalaTokenKind.LITERAL, ScalaTokenKind.CLOSE -> true
        ScalaTokenKind.ID -> token.isQuoted || token.text !in CANNOT_END
        ScalaTokenKind.OPERATOR -> token.text !in RESERVED_OPERATORS
        else -> false
    }

    private fun canBegin(token: ScalaToken): Boolean = when (token.kind) {
        ScalaTokenKind.LITERAL -> true
        ScalaTokenKind.ID -> token.isQuoted || token.text !in CANNOT_BEGIN
        ScalaTokenKind.OPERATOR -> token.text == "@" || token.text !in RESERVED_OPERATORS
        ScalaTokenKind.OPEN -> token.text != "["
        else -> false
    }

    /**
     * A statement that starts deeper than its siblings, or with an infix operator, was
     * more likely meant to continue the one before: Scala 3 reads it that way.
     */
    private fun doubtOddLayout(found: List<Statement>) {
        val margin = found.firstOrNull()?.let { tokens[it.first].indentation } ?: return
        for ((index, statement) in found.withIndex()) {
            if (index == 0) continue
            val token = tokens[statement.first]
            if (token.newlines == 0) continue
            val isDeeper = token.indentation > margin
            val isInfix = token.kind == ScalaTokenKind.OPERATOR && token.text != "@" && tokens.getOrNull(statement.first + 1)?.let { it.start > token.end } == true
            if (isDeeper || isInfix) found[index - 1].doubt = "its end is not clear from the layout at line ${token.line}"
        }
    }

    private fun declaration(statement: Statement, owner: String, evidence: Int = 0) {
        val last = statement.last
        val at = prefixEnd(statement.first, last + 1)
        val start = statement.first // annotations are part of the declaration, as scalac counts them
        if (at >= last || tokens[at].kind != ScalaTokenKind.ID || tokens[at].isQuoted) return
        when (tokens[at].text) {
            "class", "trait" -> type(statement, start, at + 1, owner, isObject = false)
            "object" -> type(statement, start, at + 1, owner, isObject = true)
            "def" -> method(statement, start, at + 1, owner, evidence)
            "val", "var" -> values(statement, start, at + 1, owner)
        }
    }

    private fun add(kind: ScalaDeclKind, owner: String, names: List<String>, parameters: Int, start: Int, last: Int, statement: Statement) {
        val doc = tokens[statement.first].doc
        out.add(
            ScalaDecl(
                kind = kind,
                owner = owner,
                names = names,
                parameterCount = parameters,
                startLine = tokens[start].line,
                endLine = tokens[last].endLine,
                doc = doc?.let { text.substring(it.first + 3, it.last - 1) },
                docLines = doc?.let { lineOf(it.first)..lineOf(it.last) },
                doubt = statement.doubt,
            ),
        )
    }

    private fun lineOf(offset: Int): Int = lineStarts.binarySearch(offset).let { if (it >= 0) it + 1 else -it - 1 }

    private val lineStarts: List<Int> by lazy { listOf(0) + text.indices.filter { text[it] == '\n' }.map { it + 1 } }

    /** A class, trait or object, its constructor and parameters, then its members. */
    private fun type(statement: Statement, start: Int, nameAt: Int, owner: String, isObject: Boolean) {
        val name = ScalaNames.encode(tokens[nameAt].text)
        val prefix = if (owner.endsWith("/") || owner.isEmpty() || owner.endsWith("$")) owner else "$owner$"
        val internalName = prefix + name + if (isObject) "$" else ""
        add(if (isObject) ScalaDeclKind.OBJECT else ScalaDeclKind.CLASS, owner, listOf(internalName), 0, start, statement.last, statement)
        var at = nameAt + 1
        var headerEnd = nameAt
        var evidence = 0
        if (!isObject) {
            val lists = Lists(at, statement.last)
            headerEnd = lists.last
            evidence = lists.evidence
            at = lists.last + 1
            add(ScalaDeclKind.DEF, internalName, listOf("<init>"), lists.parameterCount, start, headerEnd, statement)
            for (parameter in lists.parameters) {
                val named = parameterName(parameter) ?: continue
                add(ScalaDeclKind.CLASS_PARAMETER, internalName, listOf(ScalaNames.encode(tokens[named].text)), 0, parameter.first, parameter.last, statement)
            }
        }
        val braces = ArrayList<Int>()
        while (at <= statement.last) {
            if (tokens[at].isPunctuation("{")) braces.add(at)
            at = if (tokens[at].kind == ScalaTokenKind.OPEN) closing[at] + 1 else at + 1
        }
        // `extends { val early = 1 } with Base { … }`: only a brace that ends the statement is the body.
        val body = braces.lastOrNull()?.takeIf { closing[it] == statement.last } ?: return
        body(body, internalName, evidence)
    }

    /** [evidence]: the class's context bounds, which every one of its constructors takes. */
    private fun body(brace: Int, owner: String, evidence: Int = 0) {
        for (statement in statements(afterSelfType(brace + 1, closing[brace]), closing[brace])) declaration(statement, owner, evidence)
    }

    /** `{ self: Other => …`: the self type is not a statement. */
    private fun afterSelfType(from: Int, to: Int): Int {
        var at = from
        while (at < to && at - from < MAX_SELF_TYPE_TOKENS) {
            val token = tokens[at]
            if (token.isPunctuation("=>")) return at + 1
            if (token.isPunctuation("=") || token.isPunctuation(";") || token.isPunctuation("{") && at > from) return from
            if (token.kind == ScalaTokenKind.ID && !token.isQuoted && token.text in STATEMENT_WORDS && !tokens[at - 1].isPunctuation(".")) return from
            at = if (token.kind == ScalaTokenKind.OPEN) closing[at] + 1 else at + 1
        }
        return from
    }

    private fun method(statement: Statement, start: Int, nameAt: Int, owner: String, classEvidence: Int) {
        val token = tokens[nameAt]
        if (token.kind != ScalaTokenKind.ID && token.kind != ScalaTokenKind.OPERATOR) return
        val name = if (token.isWord("this")) "<init>" else ScalaNames.encode(token.text)
        val lists = Lists(nameAt + 1, statement.last)
        val parameters = lists.parameterCount + if (token.isWord("this")) classEvidence else 0
        add(ScalaDeclKind.DEF, owner, listOf(name), parameters, start, statement.last, statement)
    }

    /** `val a = …`, `val a, b: Int`, `val (a, b) = …`. Other patterns name nothing here. */
    private fun values(statement: Statement, start: Int, from: Int, owner: String) {
        val names = ArrayList<String>()
        val isTuple = tokens[from].isPunctuation("(")
        var at = if (isTuple) from + 1 else from
        val end = if (isTuple) closing[from] else statement.last + 1
        while (at < end && (tokens[at].kind == ScalaTokenKind.ID || tokens[at].kind == ScalaTokenKind.OPERATOR)) {
            names.add(ScalaNames.encode(tokens[at].text))
            at++
            // `a: Int` inside a tuple pattern
            if (isTuple) while (at < end && !tokens[at].isPunctuation(",")) at = if (tokens[at].kind == ScalaTokenKind.OPEN) return else at + 1
            if (at >= end || !tokens[at].isPunctuation(",")) break
            at++
        }
        val follows = tokens.getOrNull(if (isTuple) closing[from] + 1 else at)
        if (names.isEmpty() || isTuple && at < end || !(follows == null || at > statement.last || follows.isPunctuation("=") || follows.isPunctuation(":"))) return
        add(ScalaDeclKind.VAL, owner, names, 0, start, statement.last, statement)
    }

    /** `val x: Int = 1` or `x: Int` in a parameter list: the index of the name. */
    private fun parameterName(parameter: IntRange): Int? {
        var at = parameter.first
        while (at <= parameter.last && tokens[at].isPunctuation("@")) {
            at += 2
            while (at <= parameter.last && tokens[at].kind == ScalaTokenKind.OPEN) at = closing[at] + 1
        }
        while (at <= parameter.last && tokens[at].kind == ScalaTokenKind.ID && !tokens[at].isQuoted && tokens[at].text in PARAMETER_MODIFIERS) {
            if (tokens.getOrNull(at + 1)?.isPunctuation(":") == true) break // a parameter called `using`
            at++
            if (at <= parameter.last && tokens[at].isPunctuation("[")) at = closing[at] + 1
        }
        return at.takeIf { it < parameter.last && tokens[it].kind == ScalaTokenKind.ID && tokens[it + 1].isPunctuation(":") }
    }

    /** Type and term parameter lists right after a name. */
    private inner class Lists(from: Int, limit: Int) {
        val parameters = ArrayList<IntRange>()
        /** Implicit parameters from context bounds. */
        var evidence = 0

        /** The last token of the lists, or the one before them when there are none. */
        var last = from - 1

        val parameterCount: Int get() = parameters.size + evidence

        init {
            var at = from
            if (at <= limit && tokens[at].isPunctuation("[")) {
                evidence = contextBounds(at)
                last = closing[at]
                at = last + 1
            }
            // A constructor's own modifiers and annotations: `class C @Inject() private (…)`.
            while (at <= limit && (tokens[at].isWord("private") || tokens[at].isWord("protected") || tokens[at].isPunctuation("@"))) {
                if (tokens[at].isPunctuation("@")) at++
                at++
                if (at <= limit && tokens[at].isPunctuation("[")) at = closing[at] + 1
                if (at <= limit && tokens[at - 1].kind == ScalaTokenKind.ID && tokens.getOrNull(at - 2)?.isPunctuation("@") == true &&
                    tokens[at].isPunctuation("(") && closing[at] < limit && tokens[closing[at] + 1].let { it.isPunctuation("(") || it.isWord("private") || it.isWord("protected") }
                ) {
                    at = closing[at] + 1
                }
            }
            while (at <= limit && tokens[at].isPunctuation("(")) {
                split(at)
                last = closing[at]
                at = last + 1
            }
        }

        private fun split(open: Int) {
            var start = open + 1
            var at = start
            while (at < closing[open]) {
                if (tokens[at].isPunctuation(",")) {
                    if (at > start) parameters.add(start until at)
                    start = at + 1
                }
                at = if (tokens[at].kind == ScalaTokenKind.OPEN) closing[at] + 1 else at + 1
            }
            if (at > start) parameters.add(start until at)
        }

        /** `[A: Show : Eq, B <% Int]` adds one implicit parameter per `:` and `<%`. */
        private fun contextBounds(open: Int): Int {
            var count = 0
            var at = open + 1
            while (at < closing[open]) {
                if (tokens[at].isPunctuation(":") || tokens[at].isPunctuation("<%")) count++
                at = if (tokens[at].kind == ScalaTokenKind.OPEN) closing[at] + 1 else at + 1
            }
            return count
        }
    }

    private companion object {
        const val MAX_SELF_TYPE_TOKENS = 60

        val MODIFIERS = setOf(
            "private", "protected", "override", "final", "sealed", "implicit", "lazy", "abstract", "case",
            "inline", "transparent", "open", "infix",
        )
        val PARAMETER_MODIFIERS = setOf("implicit", "using", "val", "var", "private", "protected", "override", "final", "inline")
        val STATEMENT_WORDS = MODIFIERS + setOf("def", "val", "var", "type", "class", "trait", "object", "import", "case", "if", "for", "while", "new")
        val CANNOT_END = setOf(
            "abstract", "case", "catch", "class", "def", "do", "else", "extends", "final", "finally", "for", "forSome", "if",
            "implicit", "import", "lazy", "match", "new", "object", "override", "package", "private", "protected", "sealed",
            "super", "throw", "trait", "try", "val", "var", "while", "with", "yield",
        )
        val LITERAL_WORDS = setOf("this", "null", "true", "false", "_")
        val CANNOT_BEGIN = setOf("catch", "else", "extends", "finally", "forSome", "match", "with", "yield")
        val RESERVED_OPERATORS = setOf(":", "=", "=>", "<-", "<:", "<%", ">:", "#", "@", "\u21D2", "\u2190")
    }
}

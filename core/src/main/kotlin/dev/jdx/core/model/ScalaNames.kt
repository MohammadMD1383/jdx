package dev.jdx.core.model

/**
 * Scala's name encoding (issue #30): a symbolic Scala name is spelled with
 * `$`-words in the class file (`::` is `$colon$colon`, `+` is `$plus`), and an
 * `object Foo` compiles to a class named `Foo$`.
 *
 * Both use `$` as an ordinary character where the JVM convention reads it as a
 * nesting separator, so the model needs to know exactly these two shapes. Every
 * other odd `$` keeps its old treatment (an empty segment is still unnameable).
 */
public object ScalaNames {

    /** Operator character to its `$`-word, as `scala.reflect.NameTransformer` spells them. */
    private val operatorWords: Map<Char, String> = linkedMapOf(
        '~' to "tilde",
        '=' to "eq",
        '<' to "less",
        '>' to "greater",
        '!' to "bang",
        '#' to "hash",
        '%' to "percent",
        '^' to "up",
        '&' to "amp",
        '|' to "bar",
        '*' to "times",
        '/' to "div",
        '+' to "plus",
        '-' to "minus",
        ':' to "colon",
        '\\' to "bslash",
        '?' to "qmark",
        '@' to "at",
    )

    private val wordToOperator: Map<String, Char> = operatorWords.entries.associate { (char, word) -> word to char }

    /** Whether [word] (without its `$`) is one of the operator words. */
    internal fun isOperatorWord(word: String): Boolean = word in wordToOperator

    /** Whether every character of a non-empty [name] is a Scala operator character. */
    public fun isSymbolic(name: String): Boolean = name.isNotEmpty() && name.all { it in operatorWords }

    /** Scala spelling to class-file spelling: `::` to `$colon$colon`, `a name` to `a$u0020name`. */
    public fun encode(name: String): String = buildString {
        for (char in name) {
            val word = operatorWords[char]
            when {
                word != null -> append('$').append(word)
                Character.isJavaIdentifierPart(char) -> append(char)
                else -> append("\$u").append(char.code.toString(16).uppercase().padStart(4, '0'))
            }
        }
    }

    /**
     * Class-file spelling to Scala spelling, the inverse of [encode]. A `$` that
     * starts no known word is kept as it is, so a compiler-generated name such as
     * `copy$default$1` survives unchanged.
     */
    public fun decode(name: String): String {
        if ('$' !in name) return name
        return buildString {
            var index = 0
            while (index < name.length) {
                val char = name[index]
                if (char != '$') {
                    append(char)
                    index++
                    continue
                }
                val unicode = unicodeEscapeAt(name, index)
                if (unicode != null) {
                    append(unicode)
                    index += UNICODE_ESCAPE_LENGTH
                    continue
                }
                val operator = wordToOperator.entries.firstOrNull { name.startsWith(it.key, index + 1) }
                if (operator == null) {
                    append(char)
                    index++
                } else {
                    append(operator.value)
                    index += 1 + operator.key.length
                }
            }
        }
    }

    private fun unicodeEscapeAt(name: String, index: Int): Char? {
        if (!name.startsWith("\$u", index) || index + UNICODE_ESCAPE_LENGTH > name.length) return null
        val digits = name.substring(index + 2, index + UNICODE_ESCAPE_LENGTH)
        if (!digits.all { it in '0'..'9' || it in 'A'..'F' }) return null
        return digits.toInt(16).toChar()
    }

    private const val UNICODE_ESCAPE_LENGTH: Int = 6
}

/**
 * Splits the package-free part of a binary name into nesting segments. `$`
 * separates nesting, with three Scala shapes kept whole because splitting them
 * would leave an empty segment (issues #30, #354):
 *
 *  - one trailing `$` belongs to the last segment (`Foo$`, `Outer$Inner$`);
 *  - a leading run of operator words is one segment (`$colon$colon`);
 *  - a `$$` before a name only scalac writes there ends the segment on its left:
 *    `Foo$$anon$1` is `Foo$`, `anon`, `1`, and `package$$colon$plus$` is `package$`,
 *    `colon`, `plus$`.
 *
 * Other `$$` names stay unnameable on purpose. Kotlin's `Host$go$$inlined$map$1` and
 * JFR's `Exception$JB$$Assertion` are not Scala, and their warning is pinned behaviour.
 *
 * Joining the result with `$` always gives the input back. Any other empty
 * segment is returned as an empty string for the caller to reject.
 */
internal fun splitNestingSegments(classPart: String): List<String> {
    val pieces = classPart.split('$').toMutableList()
    if (pieces.size > 1 && pieces.first().isEmpty() && ScalaNames.isOperatorWord(pieces[1])) {
        var run = 1
        while (run < pieces.size && ScalaNames.isOperatorWord(pieces[run])) run++
        val symbolic = pieces.subList(1, run).joinToString("") { "$$it" }
        pieces.subList(0, run).clear()
        pieces.add(0, symbolic)
    }
    var at = 1
    while (at < pieces.size - 1) {
        if (pieces[at].isEmpty() && pieces[at - 1].isNotEmpty() && isScalaNestedName(pieces[at + 1])) {
            pieces.removeAt(at)
            pieces[at - 1] = pieces[at - 1] + "$"
        }
        at++
    }
    if (pieces.size > 1 && pieces.last().isEmpty() && pieces[pieces.size - 2].isNotEmpty()) {
        pieces.removeAt(pieces.size - 1)
        pieces[pieces.size - 1] = pieces.last() + "$"
    }
    return pieces
}

/** A name scalac puts straight after an object's own `$`: an anonymous class or a symbolic one. */
private fun isScalaNestedName(piece: String): Boolean =
    piece == "anon" || piece == "anonfun" || ScalaNames.isOperatorWord(piece)

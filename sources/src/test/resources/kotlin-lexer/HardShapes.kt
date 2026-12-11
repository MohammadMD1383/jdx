@file:Suppress("unused")
@file:[JvmName("HardShapes") JvmMultifileClass]

package hard.shapes

import kotlin.collections.List

/** Templates whose expressions hold braces, lambdas and nested strings. */
fun nestedTemplates(items: List<String>): String {
    val a = "count: ${items.count { it.isNotEmpty() }} done"
    val b = "nested: ${items.joinToString { "[${it.map { c -> "{$c}" }.joinToString("")}]" }}"
    val c = "map: ${mapOf(1 to "}").getValue(1)}"
    return a + b + c // END nestedTemplates
}

fun afterNestedTemplates(): Int = 0

/** Raw strings over several lines, with templates and lone braces. */
fun rawStrings(name: String): String {
    val json = """
        {
          "name": "$name",
          "open": "{",
          "closed": "${name.let { "}" }}"
        }
    """.trimIndent()
    val quoted = """she said "hi" }"""
    val trailingQuotes = """ends with quotes"""" + """""""
    val dollar = """costs ${'$'}5 and $ alone { """
    return json + quoted + trailingQuotes + dollar // END rawStrings
}

fun afterRawStrings(): Int = 0

/** Trailing lambdas: chained, labelled, nested, returning lambdas. */
fun trailingLambdas(xs: List<Int>): List<Int> {
    val ys = xs.filter { it > 0 }.map { x ->
        run {
            x * 2
        }
    }
    xs.forEach label@{
        if (it == 0) return@label
    }
    val f: (Int) -> (Int) -> Int = { a -> { b -> a + b } }
    with(StringBuilder()) { append('{') ; append('}') }
    return ys.sortedBy { -it } // END trailingLambdas
}

fun afterTrailingLambdas(): Int = 0

/** An expression body that is a trailing-lambda call on the next line. */
fun lambdaExpressionBody(xs: List<Int>) = xs
    .map { it + 1 }
    .filter {
        it % 2 == 0 // END lambdaExpressionBody
    }

fun afterLambdaExpressionBody(): Int = 0

/** Expression body built with a builder lambda. */
fun builderBody(): String = buildString {
    append("{")
    appendLine("}") // END builderBody
}

fun afterBuilderBody(): Int = 0

/** Char literals that look like delimiters, and escapes. */
fun chars(): String {
    val open = '{'
    val close = '}'
    val quote = '"'
    val tick = '\''
    val uni = '\u007D'
    val backslash = '\\'
    return "$open$close$quote$tick$uni$backslash\"}\"" // END chars
}

fun afterChars(): Int = 0

/** when with braces in branches and string keys. */
fun whenBranches(s: String): Int = when (s) {
    "{" -> 1
    "}" -> { 2 }
    else -> {
        val m = mapOf("a" to { 3 })
        m.getValue("a")() // END whenBranches
    }
}

fun afterWhenBranches(): Int = 0

class Holder {
    /** A property whose getter is a template with braces. */
    val label: String
        get() = "holder ${listOf(1).map { "{$it}" }} END label"

    /** Lambda-typed property initializer. */
    val handler: (String) -> Unit = { s ->
        println("got {$s}") // END handler
    }

    fun member(): String = "${"$"}{not a template} END member"

    fun afterMember(): Int = 0
}

/** Multi-dollar raw string (Kotlin 2.1): a single dollar brace is literal text. */
fun multiDollar(): String {
    val schema = $$"""{ "$schema": "x", "lone": "${" }"""
    return schema // END multiDollar
}

fun afterMultiDollar(): Int = 0

/** Expression bodies continued by operators that Kotlin joins across lines. */
fun elvisChain(a: String?, b: String?): String = a
    ?: b
    ?: "none" // END elvisChain

fun afterElvisChain(): Int = 0

fun booleanChain(x: Int): Boolean = x > 0 &&
    x < 10
    || x == 42 // END booleanChain

fun afterBooleanChain(): Int = 0

fun bodyOnNextLine(): Int =
    listOf(1, 2).sumOf { it * 2 } // END bodyOnNextLine

fun afterBodyOnNextLine(): Int = 0

fun <T : Comparable<T>> generic(xs: List<T>): Map<String, List<T>> where T : Any =
    mapOf("sorted" to xs.sorted()) // END generic

fun afterGeneric(): Int = 0

val topLevelLambda: () -> String = {
    "${listOf("{").first()} END topLevelLambda"
}

val afterTopLevelLambda: Int = 0

class `Odd Name` {
    fun `with spaces`(): String = "}" + " END with spaces"

    fun afterWith(): Int = 0
}

fun braceTrailing(): Int { return 1 } // a trailing comment

fun afterBraceTrailing(): Int = 0 /* block */

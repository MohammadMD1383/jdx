package dev.jdx.index.scala

import dev.jdx.core.model.ScalaNames

/**
 * The Scala declarations of one compiled file, read from a Scala 2 pickle
 * ([PickleUnit]) or a Scala 3 `.tasty` file ([TastyUnit]) (issue #30).
 *
 * The two formats share nothing on disk but describe the same things, so both
 * readers produce this one model and [ScalaMembers] / [ScalaTypeText] know
 * neither format.
 */
internal interface ScalaUnit {
    /**
     * The class or object compiled to [internalName] (`a/b/Foo`, `a/b/Foo$`), or
     * `null` when the file declares no such class (a local or anonymous class).
     * Throws [ScalaFormatException] on corrupt input; [ScalaViews] turns that into a value.
     */
    fun declaration(internalName: String): ScalaDeclaration?
}

/** The bytes are not a readable signature. Never leaves this package. */
internal class ScalaFormatException(message: String) : RuntimeException(message)

/** One declaration uses a shape this reader does not model: that member keeps its JVM view. */
internal class ScalaUnsupportedException(message: String) : RuntimeException(message)

/**
 * Work limit for one signature file. The input is untrusted and its entries may
 * share or even contain themselves, so depth and length checks alone do not bound
 * the time: a short chain of doubling types is enough to blow up.
 */
internal class ScalaBudget(private var remaining: Int = MAX_NODES) {
    fun spend() {
        if (--remaining < 0) throw ScalaFormatException("signature is too complex")
    }

    fun checkDepth(depth: Int) {
        if (depth > MAX_DEPTH) throw ScalaFormatException("signature nests deeper than $MAX_DEPTH levels")
    }

    internal companion object {
        const val MAX_NODES: Int = 2_000_000
        const val MAX_DEPTH: Int = 200
    }
}

/** A class, trait or object: its declaration line and its members in file order. */
internal data class ScalaDeclaration(
    /** `sealed abstract class Shape(val label: java.lang.String)`; `null` when it uses a shape not modelled. */
    val text: String?,
    val members: List<ScalaMember>,
    /** The names of its own type parameters, in order. */
    val typeParameters: List<String> = emptyList(),
    /** Every parent with its type arguments, the implied ones included. */
    val parents: List<ScalaType> = emptyList(),
)

/** `+A <: Shape` or `F[_]`: a type parameter and its bounds. */
internal data class ScalaTypeParameter(
    val name: String,
    /** `+`, `-` or empty. */
    val variance: String,
    /** A [ScalaType.Wildcard], or a [ScalaType.Lambda] for a higher-kinded parameter. */
    val bounds: ScalaType?,
)

/** What a member is. The accessor kinds fold their JVM getter, setter and field into one row. */
internal enum class ScalaMemberKind { CONSTRUCTOR, DEF, VAL, VAR }

/** One member as declared in Scala. [jvmName] is the encoded name the class file uses. */
internal data class ScalaMember(
    val name: String,
    val jvmName: String,
    val kind: ScalaMemberKind,
    /** Everything before the name: `override final def`, `lazy val`. */
    val prefix: String,
    val clauses: List<ScalaClause>,
    val result: ScalaType,
    /** How many leading [clauses] belong to a Scala 3 `extension (…)` header; 0 for others. */
    val extensionClauses: Int = 0,
    /** Where a `.tasty` file defines it, for its source position; -1 when unknown. */
    val address: Int = -1,
) {
    val parameters: List<ScalaParameter>
        get() = clauses.filterIsInstance<ScalaClause.Terms>().flatMap { it.parameters }
}

/** One bracketed list after a member name. */
internal sealed interface ScalaClause {
    /** `[A, B >: A]`. */
    data class Types(val parameters: List<ScalaTypeParameter>) : ScalaClause

    /** `(a: Int, b: Int = ...)`; [keyword] is `implicit`, `using` or empty. */
    data class Terms(val parameters: List<ScalaParameter>, val keyword: String = "") : ScalaClause
}

internal data class ScalaParameter(
    val name: String,
    val type: ScalaType,
    val hasDefault: Boolean = false,
    /** `inline`, `val`, `private val`, or empty. */
    val modifier: String = "",
    /** A class parameter that is also a member, whether or not the source had to say `val`. */
    val isMember: Boolean = false,
    /** As [ScalaMember.address]. */
    val address: Int = -1,
)

/** A Scala type, enough of it to print and to compare with an erased JVM type. */
internal sealed interface ScalaType {
    /**
     * A named type. [path] is dotted and decoded. For a type parameter, abstract
     * type or alias, [resolves] gives what it erases through (its upper bound or
     * the aliased type); `null` means a class, or a name this file cannot see into.
     */
    class Ref(
        val path: String,
        val arguments: List<ScalaType> = emptyList(),
        val resolves: (() -> ScalaType?)? = null,
    ) : ScalaType

    data class ByName(val type: ScalaType) : ScalaType
    data class Repeated(val type: ScalaType) : ScalaType

    /** `x.type`. */
    data class Singleton(val path: String) : ScalaType

    /** A constant type, `42`; [widened] is its class. */
    data class Literal(val text: String, val widened: ScalaType) : ScalaType

    /** `_ >: low <: high`; `null` bounds are the trivial ones. */
    data class Wildcard(val low: ScalaType?, val high: ScalaType?) : ScalaType

    /** `A with B { … }`; the refinement's own members are elided, and marked as elided. */
    data class Refined(val parents: List<ScalaType>, val hasMembers: Boolean) : ScalaType

    /** `A | B`, `A & B`. */
    data class Infix(val operator: String, val left: ScalaType, val right: ScalaType) : ScalaType

    /** `[X] =>> F[X]`. */
    data class Lambda(val parameters: List<ScalaTypeParameter>, val body: ScalaType) : ScalaType

    /** `A match { ... }`. */
    data class Match(val scrutinee: ScalaType) : ScalaType

    /** `T forSome { type T <: Shape }`. */
    data class Existential(val type: ScalaType, val clause: String) : ScalaType
}

/** Joins path segments, dropping the ones a Scala programmer never writes. */
internal fun joinScalaPath(prefix: String, name: String): String = when {
    name == "package" || name == "<root>" || name == "_root_" || name == "<empty>" -> prefix
    prefix.isEmpty() -> name
    else -> "$prefix.$name"
}

/** Backquotes a decoded name that is not a plain Scala identifier. */
internal fun quoteScalaName(name: String): String =
    if (ScalaNames.isSymbolic(name) || (PLAIN_NAME.matches(name) && name !in SCALA_KEYWORDS)) name else "`$name`"

private val PLAIN_NAME = Regex("""[\p{L}_$][\p{L}\p{N}_$]*(_[^\p{L}\p{N}\s_$`.;\[\]/()]+)?""")

private val SCALA_KEYWORDS = setOf(
    "abstract", "case", "catch", "class", "def", "do", "else", "extends", "false", "final", "finally",
    "for", "forSome", "if", "implicit", "import", "lazy", "match", "new", "null", "object", "override",
    "package", "private", "protected", "return", "sealed", "super", "this", "throw", "trait", "true",
    "try", "type", "val", "var", "while", "with", "yield",
)

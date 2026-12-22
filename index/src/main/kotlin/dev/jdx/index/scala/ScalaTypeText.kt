package dev.jdx.index.scala

/**
 * Prints [ScalaType]s and [ScalaMember]s as Scala source text (issue #30).
 *
 * Names stay fully qualified like everywhere else in `jdx`, so an agent can paste
 * a type back into a command. The exceptions are the types that have no class to
 * look up (`Int`, `Any`, `Unit`, …), which print bare, and the handful of
 * `Predef`/`scala` aliases every signature uses, which print as the class they
 * name (`java.lang.String`, `scala.collection.immutable.List`).
 */
internal object ScalaTypeText {

    /** Longest text rendered for one declaration; past it the member keeps its JVM view. */
    private const val MAX_TEXT: Int = 20_000

    fun member(member: ScalaMember, static: Boolean): String {
        val out = Out()
        if (static) out.add("static ")
        val header = member.clauses.take(member.extensionClauses)
        if (header.isNotEmpty()) {
            out.add("extension ")
            clauses(header, out)
            out.add(" ")
        }
        // `this` is the constructor's name here, not the keyword a member would have to quote.
        val name = if (member.kind == ScalaMemberKind.CONSTRUCTOR) member.name else quoteScalaName(member.name)
        out.add(member.prefix).add(" ").add(name)
        clauses(member.clauses.drop(member.extensionClauses), out)
        // Constructors and objects have no result type to state.
        if (member.kind != ScalaMemberKind.CONSTRUCTOR && !member.prefix.endsWith("object")) {
            // `name_: T` would read as part of an operator name, so symbolic endings get a space.
            out.add(if (member.clauses.size == member.extensionClauses && !member.name.last().isLetterOrDigit()) " : " else ": ")
            type(member.result, out)
        }
        return out.toString()
    }

    fun clauses(clauses: List<ScalaClause>): String = Out().also { clauses(clauses, it) }.toString()

    fun type(type: ScalaType): String = Out().also { type(type, it) }.toString()

    /** `A <: Shape`, `F[_]`: a type parameter with its bounds. */
    fun typeParameter(parameter: ScalaTypeParameter): String {
        val (name, variance, bounds) = parameter
        val out = Out()
        out.add(variance).add(if (name.startsWith("_$")) "_" else quoteScalaName(name))
        val high = (bounds as? ScalaType.Wildcard)?.high
        when {
            bounds is ScalaType.Lambda -> {
                out.add(bounds.parameters.joinToString(", ", "[", "]", transform = ::typeParameter))
                bounds(bounds.body as? ScalaType.Wildcard, out)
            }
            high is ScalaType.Lambda -> {
                out.add(high.parameters.joinToString(", ", "[", "]", transform = ::typeParameter))
                if (!isTop(high.body)) {
                    out.add(" <: ")
                    type(high.body, out)
                }
            }
            else -> bounds(bounds as? ScalaType.Wildcard, out)
        }
        return out.toString()
    }

    private fun isTop(type: ScalaType): Boolean =
        type is ScalaType.Ref && type.path == "scala.Any" || type is ScalaType.Wildcard && type.high == null

    private fun bounds(bounds: ScalaType.Wildcard?, out: Out) {
        bounds?.low?.let {
            out.add(" >: ")
            type(it, out)
        }
        bounds?.high?.let {
            out.add(" <: ")
            type(it, out)
        }
    }

    private fun clauses(clauses: List<ScalaClause>, out: Out) {
        for (clause in clauses) {
            when (clause) {
                is ScalaClause.Types -> out.add(clause.parameters.joinToString(", ", "[", "]", transform = ::typeParameter))
                is ScalaClause.Terms -> {
                    out.add("(")
                    if (clause.keyword.isNotEmpty()) out.add(clause.keyword).add(" ")
                    clause.parameters.forEachIndexed { index, parameter ->
                        if (index > 0) out.add(", ")
                        if (parameter.modifier.isNotEmpty()) out.add(parameter.modifier).add(" ")
                        out.add(quoteScalaName(parameter.name)).add(": ")
                        type(parameter.type, out)
                        if (parameter.hasDefault) out.add(" = ...")
                    }
                    out.add(")")
                }
            }
        }
    }

    /** How tightly a printed type binds: the reason a function argument needs parentheses. */
    private const val LOOSE = 0
    private const val INFIX = 1
    private const val SIMPLE = 2

    private fun type(type: ScalaType, out: Out, need: Int = LOOSE) {
        out.enter()
        val binds = when (type) {
            is ScalaType.Ref -> if (functionArrow(type) != null) LOOSE else SIMPLE
            is ScalaType.ByName, is ScalaType.Lambda, is ScalaType.Match, is ScalaType.Existential -> LOOSE
            is ScalaType.Refined -> if (type.parents.size > 1 || type.hasMembers) INFIX else SIMPLE
            is ScalaType.Infix -> INFIX
            else -> SIMPLE
        }
        // Equal infix strength still parenthesises: `A | (B & C)` is clearer than precedence rules.
        val wrap = binds < need || binds == INFIX && need == INFIX
        if (wrap) out.add("(")
        when (type) {
            is ScalaType.Ref -> ref(type, out)
            is ScalaType.ByName -> {
                out.add("=> ")
                type(type.type, out)
            }
            is ScalaType.Repeated -> {
                type(type.type, out, SIMPLE)
                out.add("*")
            }
            is ScalaType.Singleton -> out.add(type.path).add(".type")
            is ScalaType.Literal -> out.add(type.text)
            is ScalaType.Wildcard -> {
                out.add("_")
                bounds(type, out)
            }
            is ScalaType.Refined -> {
                type.parents.forEachIndexed { index, parent ->
                    if (index > 0) out.add(" with ")
                    type(parent, out, if (type.parents.size > 1 || type.hasMembers) INFIX else LOOSE)
                }
                if (type.hasMembers) out.add(if (type.parents.isEmpty()) "{ ... }" else " { ... }")
            }
            is ScalaType.Infix -> {
                type(type.left, out, INFIX)
                out.add(" ").add(type.operator).add(" ")
                type(type.right, out, INFIX)
            }
            is ScalaType.Lambda -> {
                out.add(type.parameters.joinToString(", ", "[", "] =>> ", transform = ::typeParameter))
                type(type.body, out)
            }
            is ScalaType.Match -> {
                type(type.scrutinee, out, INFIX)
                out.add(" match { ... }")
            }
            is ScalaType.Existential -> {
                type(type.type, out, INFIX)
                out.add(" forSome { ").add(type.clause).add(" }")
            }
        }
        if (wrap) out.add(")")
        out.leave()
    }

    private fun functionArrow(type: ScalaType.Ref): String? {
        val (stem, arrow) = when {
            type.path.startsWith(FUNCTION) -> FUNCTION to " => "
            type.path.startsWith(CONTEXT_FUNCTION) -> CONTEXT_FUNCTION to " ?=> "
            else -> return null
        }
        val arity = type.path.removePrefix(stem).toIntOrNull() ?: return null
        return if (type.arguments.size == arity + 1) arrow else null
    }

    private fun ref(type: ScalaType.Ref, out: Out) {
        val arrow = functionArrow(type)
        if (arrow != null) {
            val inputs = type.arguments.dropLast(1)
            // A lone tuple or function input needs its own parentheses to stay one parameter.
            if (inputs.size == 1 && !isTuple(inputs.single())) type(inputs.single(), out, INFIX) else types(inputs, "(", ")", out)
            out.add(arrow)
            type(type.arguments.last(), out)
            return
        }
        if (isTuple(type)) {
            types(type.arguments, "(", ")", out)
            return
        }
        out.add(ScalaWellKnown.displayPath(type.path))
        if (type.arguments.isNotEmpty()) types(type.arguments, "[", "]", out)
    }

    private fun isTuple(type: ScalaType): Boolean =
        type is ScalaType.Ref && type.path.startsWith(TUPLE) && type.arguments.size > 1 &&
            type.path.removePrefix(TUPLE).toIntOrNull() == type.arguments.size

    private fun types(types: List<ScalaType>, open: String, close: String, out: Out) {
        out.add(open)
        types.forEachIndexed { index, argument ->
            if (index > 0) out.add(", ")
            type(argument, out)
        }
        out.add(close)
    }

    private const val FUNCTION = "scala.Function"
    private const val CONTEXT_FUNCTION = "scala.ContextFunction"
    private const val TUPLE = "scala.Tuple"

    /** Bounded output: shared subtypes can make a small signature print without end. */
    private class Out {
        private val text = StringBuilder()
        private var depth = 0

        fun add(piece: String): Out {
            text.append(piece)
            if (text.length > MAX_TEXT) throw ScalaUnsupportedException("signature text is too long")
            return this
        }

        fun enter() {
            if (++depth > ScalaBudget.MAX_DEPTH) throw ScalaUnsupportedException("signature text nests too deeply")
        }

        fun leave() {
            depth--
        }

        override fun toString(): String = text.toString()
    }
}

/** Names whose meaning never depends on what is on the classpath. */
internal object ScalaWellKnown {

    /** Types with no class of their own to look up, printed bare. */
    private val bare = listOf(
        "Any", "AnyRef", "AnyVal", "Nothing", "Null", "Unit", "Boolean", "Byte", "Short", "Char",
        "Int", "Long", "Float", "Double", "Array", "Singleton", "Matchable",
    ).associateBy { "scala.$it" } + mapOf("java.lang.Object" to "AnyRef")

    /**
     * Aliases from `scala` and `Predef` that mean one class in every supported
     * version. `Seq` and `IndexedSeq` are missing on purpose: 2.12 and 2.13 disagree.
     */
    private val aliases = mapOf(
        "scala.Predef.String" to "java.lang.String",
        "scala.Predef.Class" to "java.lang.Class",
        "scala.Predef.Function" to "scala.Function1",
        "scala.Predef.Map" to "scala.collection.immutable.Map",
        "scala.Predef.Set" to "scala.collection.immutable.Set",
        "scala.List" to "scala.collection.immutable.List",
        "scala.Vector" to "scala.collection.immutable.Vector",
        "scala.Throwable" to "java.lang.Throwable",
        "scala.Exception" to "java.lang.Exception",
        "scala.Error" to "java.lang.Error",
        "scala.RuntimeException" to "java.lang.RuntimeException",
        "scala.IllegalArgumentException" to "java.lang.IllegalArgumentException",
        "scala.Cloneable" to "java.lang.Cloneable",
        "scala.Ordering" to "scala.math.Ordering",
        "scala.Numeric" to "scala.math.Numeric",
        "scala.BigInt" to "scala.math.BigInt",
        "scala.BigDecimal" to "scala.math.BigDecimal",
        "scala.StringBuilder" to "scala.collection.mutable.StringBuilder",
    )

    fun dealias(path: String): String = aliases[path] ?: path

    fun displayPath(path: String): String {
        if ('#' in path) return path // a type projection, `T#Id`, already printed by its reader
        val target = dealias(path)
        return bare[target] ?: target.split('.').joinToString(".") { quoteScalaName(it) }
    }
}

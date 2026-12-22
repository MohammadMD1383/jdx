package dev.jdx.index.scala

/**
 * Replaces type parameters in Scala types (issue #352), so a member of `Repo[A]` reads
 * in terms of the `Repo[String]` that inherits it.
 *
 * Capture-free: when a method's own type parameter has the name of something being
 * substituted in, the method's is renamed (`B` to `B1`). A shape that cannot be
 * rewritten exactly throws [ScalaUnsupportedException], and the member keeps its
 * original text, which is still true of the declaring type.
 */
internal class ScalaSubstitution(
    private val replacements: Map<String, ScalaType>,
    private val budget: ScalaBudget,
) {
    private val incomingNames: Set<String> by lazy {
        HashSet<String>().also { names -> replacements.values.forEach { collectNames(it, names, 0) } }
    }

    fun member(member: ScalaMember): ScalaMember {
        if (replacements.isEmpty()) return member
        val binders = member.clauses.filterIsInstance<ScalaClause.Types>().flatMap { it.parameters }.map { it.name }
        return under(binders) { inner, renamed ->
            member.copy(
                clauses = member.clauses.map { clause ->
                    when (clause) {
                        is ScalaClause.Types -> ScalaClause.Types(clause.parameters.map { inner.parameter(it, renamed, 0) })
                        is ScalaClause.Terms -> clause.copy(parameters = clause.parameters.map { it.copy(type = inner.type(it.type)) })
                    }
                },
                result = inner.type(member.result),
            )
        }
    }

    fun type(type: ScalaType, depth: Int = 0): ScalaType {
        if (replacements.isEmpty()) return type
        budget.spend()
        budget.checkDepth(depth)
        val next = depth + 1
        return when (type) {
            is ScalaType.Ref -> ref(type, next)
            is ScalaType.ByName -> ScalaType.ByName(type(type.type, next))
            is ScalaType.Repeated -> ScalaType.Repeated(type(type.type, next))
            is ScalaType.Singleton, is ScalaType.Literal -> type
            is ScalaType.Wildcard -> ScalaType.Wildcard(type.low?.let { type(it, next) }, type.high?.let { type(it, next) })
            is ScalaType.Refined -> {
                // The hidden members of `{ ... }` may use the parameter, but they are not shown.
                type.copy(parents = type.parents.map { type(it, next) })
            }
            is ScalaType.Infix -> type.copy(left = type(type.left, next), right = type(type.right, next))
            is ScalaType.Match -> ScalaType.Match(type(type.scrutinee, next))
            is ScalaType.Lambda -> under(type.parameters.map { it.name }) { inner, renamed ->
                ScalaType.Lambda(type.parameters.map { inner.parameter(it, renamed, next) }, inner.type(type.body, next))
            }
            is ScalaType.Existential -> {
                val words = WORD.findAll(type.clause).mapTo(HashSet()) { it.value }
                if (words.any { it in replacements || it in incomingNames }) throw ScalaUnsupportedException("existential over a replaced parameter")
                type.copy(type = type(type.type, next))
            }
        }
    }

    private fun parameter(parameter: ScalaTypeParameter, renamed: Map<String, String>, depth: Int) = parameter.copy(
        name = renamed[parameter.name] ?: parameter.name,
        bounds = parameter.bounds?.let { type(it, depth) },
    )

    private fun ref(type: ScalaType.Ref, depth: Int): ScalaType {
        // `A#Inner` was rendered to text when it was read; its parts can no longer be told apart.
        if ('#' in type.path) throw ScalaUnsupportedException("type projection")
        val arguments = type.arguments.map { type(it, depth) }
        val replacement = if (type.resolves != null) replacements[type.path] else null
        return when {
            replacement == null -> ScalaType.Ref(type.path, arguments, type.resolves)
            arguments.isEmpty() -> replacement
            // `F[A]` with `F := List`
            replacement is ScalaType.Ref && replacement.arguments.isEmpty() ->
                ScalaType.Ref(replacement.path, arguments, replacement.resolves)
            // `F[A]` with `F := [X] =>> Either[String, X]`
            replacement is ScalaType.Lambda && replacement.parameters.size == arguments.size ->
                ScalaSubstitution(replacement.parameters.map { it.name }.zip(arguments).toMap(), budget).type(replacement.body, depth)
            else -> throw ScalaUnsupportedException("applied parameter with no constructor to apply")
        }
    }

    /** Runs [body] inside a scope that binds [binders], which hide and must not capture. */
    private fun <T> under(binders: List<String>, body: (ScalaSubstitution, Map<String, String>) -> T): T {
        if (binders.isEmpty()) return body(this, emptyMap())
        val renamed = LinkedHashMap<String, String>()
        // `_` parameters are anonymous: nothing refers to them by the name they print with.
        for (name in binders.filter { it in incomingNames && !it.startsWith("_$") }) {
            renamed[name] = generateSequence(1) { it + 1 }.map { "$name$it" }
                .first { it !in incomingNames && it !in binders && it !in renamed.values }
        }
        val inner = replacements - binders.toSet() + renamed.mapValues { (_, name) -> ScalaType.Ref(name, resolves = { null }) }
        return body(ScalaSubstitution(inner, budget), renamed)
    }

    private fun collectNames(type: ScalaType, into: MutableSet<String>, depth: Int) {
        budget.spend()
        budget.checkDepth(depth)
        val next = depth + 1
        when (type) {
            is ScalaType.Ref -> {
                if (type.resolves != null) into.add(type.path)
                type.arguments.forEach { collectNames(it, into, next) }
            }
            is ScalaType.ByName -> collectNames(type.type, into, next)
            is ScalaType.Repeated -> collectNames(type.type, into, next)
            is ScalaType.Singleton, is ScalaType.Literal -> Unit
            is ScalaType.Wildcard -> listOfNotNull(type.low, type.high).forEach { collectNames(it, into, next) }
            is ScalaType.Refined -> type.parents.forEach { collectNames(it, into, next) }
            is ScalaType.Infix -> {
                collectNames(type.left, into, next)
                collectNames(type.right, into, next)
            }
            is ScalaType.Match -> collectNames(type.scrutinee, into, next)
            is ScalaType.Lambda -> collectNames(type.body, into, next)
            is ScalaType.Existential -> {
                collectNames(type.type, into, next)
                WORD.findAll(type.clause).mapTo(into) { it.value }
            }
        }
    }

    private companion object {
        val WORD = Regex("""[\p{L}_$][\p{L}\p{N}_$]*""")
    }
}

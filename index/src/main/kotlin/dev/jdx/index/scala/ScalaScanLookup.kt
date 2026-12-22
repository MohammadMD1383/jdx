package dev.jdx.index.scala

import dev.jdx.sources.ScalaDecl
import dev.jdx.sources.ScalaDeclKind

/** A definition as the class file names it, for a lookup in scanned source (issue #351). */
internal data class ScalaTarget(
    /** Internal name of the class or object that declares it, or of the type itself. */
    val owner: String,
    /** The JVM method name, or `null` for the type [owner]. */
    val method: String?,
    val parameterCount: Int,
    /**
     * The line scalac recorded for the start of the method's code; `null` when it has none
     * or it proves nothing. Only the start: inlined code further on brings its own lines.
     */
    val recordedLine: Int?,
)

/** Exactly one trustworthy declaration, or why there is none. */
internal sealed interface ScalaScanMatch {
    data class Found(val declaration: ScalaDecl) : ScalaScanMatch
    data class Failed(val reason: String) : ScalaScanMatch
}

/**
 * Picks the scanned declaration behind a class-file member. It never chooses: two
 * declarations with the same name, parameter count and enclosing class are ambiguous,
 * whatever else might tell them apart.
 */
internal object ScalaScanLookup {

    fun find(declarations: List<ScalaDecl>, target: ScalaTarget): ScalaScanMatch {
        val candidates = if (target.method == null) types(declarations, target.owner) else members(declarations, target, target.method)
        val what = if (target.method == null) target.owner.substringAfterLast('/') else "${target.method} with ${target.parameterCount} parameters"
        val only = when (candidates.size) {
            0 -> return ScalaScanMatch.Failed("no declaration of $what")
            1 -> candidates.single()
            else -> return ScalaScanMatch.Failed("ambiguous: ${candidates.size} declarations of $what")
        }
        only.doubt?.let { return ScalaScanMatch.Failed(it) }
        val recorded = target.recordedLine
        if (recorded != null && recorded !in only.startLine..only.endLine) {
            return ScalaScanMatch.Failed("its code starts at line $recorded, but the declaration is at ${only.startLine}-${only.endLine}")
        }
        return ScalaScanMatch.Found(only)
    }

    private fun types(declarations: List<ScalaDecl>, internalName: String): List<ScalaDecl> =
        declarations.filter { (it.kind == ScalaDeclKind.CLASS || it.kind == ScalaDeclKind.OBJECT) && internalName in it.names }

    private fun members(declarations: List<ScalaDecl>, target: ScalaTarget, method: String): List<ScalaDecl> {
        val own = declarations.filter { it.owner == target.owner }
        // `x_=` of a `var x` is written as the var, unless somebody wrote the setter out.
        val valueName = if (method.endsWith(SETTER) && target.parameterCount == 1) method.removeSuffix(SETTER) else method.takeIf { target.parameterCount == 0 }
        val declared = own.filter {
            it.kind == ScalaDeclKind.DEF && method in it.names && it.parameterCount == target.parameterCount ||
                it.kind == ScalaDeclKind.VAL && valueName in it.names
        }
        return declared.ifEmpty { own.filter { it.kind == ScalaDeclKind.CLASS_PARAMETER && valueName in it.names } }
    }

    private const val SETTER = "_\$eq"
}

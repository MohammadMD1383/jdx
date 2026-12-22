package dev.jdx.index.scala

import dev.jdx.core.model.AccessFlag
import dev.jdx.core.model.ClassInfo
import dev.jdx.core.model.MethodInfo

/**
 * Where a Scala 3 definition sits in its source file, and its scaladoc (issue #351).
 * scalac records both in the `.tasty` file, so no `.scala` parser is involved.
 */
internal data class ScalaSourceSpan(
    /** The path scalac was given, or only the file name when that path was absolute. */
    val sourceFile: String,
    /** 1-based inclusive lines of the definition, or `null` when the compiler made it up. */
    val lines: IntRange?,
    val doc: ScalaDoc?,
    private val lineSizes: List<Int>,
) {
    val fileName: String get() = sourceFile.substringAfterLast('/')

    /**
     * Whether [text] is the file that was compiled. TASTy keeps the length of every
     * line, which no edit of any size is likely to leave alone.
     */
    fun matches(text: String): Boolean {
        val sizes = text.split('\n').map { it.length }
        // Compilers differ on whether a final newline opens one more, empty line.
        return sizes == lineSizes || sizes.dropLast(1) == lineSizes && sizes.last() == 0 || sizes == lineSizes.dropLast(1) && lineSizes.last() == 0
    }
}

/** A scaladoc comment: its text without the delimiters, and its own lines. */
internal data class ScalaDoc(val text: String, val lines: IntRange)

/** The outcome of looking up a definition's place in its source. */
internal sealed interface ScalaSourceResult {
    data class Located(val span: ScalaSourceSpan) : ScalaSourceResult

    /** Scala 2: the class file keeps neither positions nor docs, only enough to look [target] up. */
    data class NotRecorded(val target: ScalaTarget) : ScalaSourceResult

    /** No readable signature, or no declaration behind this method. */
    data object Unknown : ScalaSourceResult
}

/** Finds definitions in source through the positions in a `.tasty` file. Never throws. */
internal object ScalaSources {

    /** The place of [method] in [info], or of [info] itself when [method] is `null`. */
    fun locate(info: ClassInfo, method: MethodInfo?, siblings: ScalaSiblings): ScalaSourceResult = try {
        val internalName = info.name.binaryName.replace('.', '/')
        when (val unit = ScalaViews.unitOf(internalName, siblings)) {
            null -> ScalaSourceResult.Unknown
            !is TastyUnit -> ScalaSourceResult.NotRecorded(scanTarget(unit, internalName, info, method, siblings))
            else -> {
                val span = if (method == null) unit.typeSpan(internalName) else memberSpan(unit, internalName, info, method)
                span?.let(ScalaSourceResult::Located) ?: ScalaSourceResult.Unknown
            }
        }
    } catch (_: Exception) {
        ScalaSourceResult.Unknown
    }

    private fun memberSpan(unit: TastyUnit, internalName: String, info: ClassInfo, method: MethodInfo): ScalaSourceSpan? {
        val owner = ownerOf(internalName, method)
        return unit.memberSpan(owner, memberOf(unit, owner, info, method) ?: return null)
    }

    /** A static method of `Foo` is a forwarder to the object `Foo$`, which is where it is written. */
    private fun ownerOf(internalName: String, method: MethodInfo): String =
        if (method.access.has(AccessFlag.STATIC)) "$internalName$" else internalName

    private fun memberOf(unit: ScalaUnit, owner: String, info: ClassInfo, method: MethodInfo): ScalaMember? {
        val isStatic = method.access.has(AccessFlag.STATIC)
        val declaration = unit.declaration(owner) ?: return null
        val candidates = info.methods.filter {
            it.access.has(AccessFlag.STATIC) == isStatic && !it.access.has(AccessFlag.SYNTHETIC) && !it.access.has(AccessFlag.BRIDGE)
        }
        return ScalaMembers.pair(declaration.members, candidates, info.outerClass).firstOrNull { it.second == method }?.first
    }

    private fun scanTarget(unit: ScalaUnit, internalName: String, info: ClassInfo, method: MethodInfo?, siblings: ScalaSiblings): ScalaTarget {
        if (method == null) return ScalaTarget(internalName, null, 0, null)
        val owner = ownerOf(internalName, method)
        val isConstructor = method.name == "<init>"
        val compiled = method.descriptor.parameters
        // Without a matched member, the descriptor still counts, less an inner class's outer instance.
        val count = memberOf(unit, owner, info, method)?.parameters?.size
            ?: (compiled.size - if (isConstructor && info.outerClass != null && compiled.firstOrNull() == info.outerClass) 1 else 0)
        // A constructor's code runs through the whole class body, so its line says nothing about its header.
        val line = if (isConstructor) null else siblings.methodStartLine(owner, method.name, method.descriptor.descriptor)
        return ScalaTarget(owner, method.name, count, line)
    }
}

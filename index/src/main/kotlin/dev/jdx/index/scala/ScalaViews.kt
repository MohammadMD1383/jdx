package dev.jdx.index.scala

import dev.jdx.core.model.AccessFlag
import dev.jdx.core.model.ClassInfo
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.AnnotationNode
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.LineNumberNode

/**
 * Fetches the files beside a class that hold its Scala signature (issue #30).
 *
 * Scala stores one signature per *top-level* class: `Foo$`, `Foo$Inner` and the
 * rest find theirs in `Foo.class` (Scala 2) or `Foo.tasty` (Scala 3). Both
 * lookups take a slash path and return `null` when there is no such entry.
 *
 * One instance serves one artifact and remembers the signatures it has read, so a
 * query over a class and its many siblings decodes each file once.
 */
public class ScalaSiblings(
    private val classBytes: (internalName: String) -> ByteArray?,
    private val resourceBytes: (path: String) -> ByteArray?,
) {
    private val signatures = HashMap<String, ScalaSignature?>()

    internal fun signatureOf(topLevel: String): ScalaSignature? = signatures.getOrPut(topLevel) {
        val bytes = quietly { classBytes(topLevel) } ?: return@getOrPut null
        val node = ClassNode()
        val readable = quietly {
            ClassReader(bytes).accept(node, ClassReader.SKIP_CODE or ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES)
            true
        }
        if (readable == null) null else ScalaViews.readSignature(node, this)
    }

    internal fun remember(topLevel: String, read: () -> ScalaSignature?): ScalaSignature? =
        signatures.getOrPut(topLevel, read)

    /** First and last source line of a method's code, from its line table; `null` without one. */
    internal fun methodLines(internalName: String, name: String, descriptor: String): IntRange? = quietly {
        val bytes = classBytes(internalName) ?: return@quietly null
        val node = ClassNode()
        ClassReader(bytes).accept(node, ClassReader.SKIP_FRAMES)
        val lines = node.methods.firstOrNull { it.name == name && it.desc == descriptor }?.instructions
            ?.filterIsInstance<LineNumberNode>()?.map { it.line }.orEmpty()
        if (lines.isEmpty()) null else lines.min()..lines.max()
    }

    internal fun tasty(topLevel: String): ByteArray? = quietly { resourceBytes("$topLevel.tasty") }

    /** A lookup or parse failure here only means "no signature": the class itself still reads. */
    private fun <T> quietly(read: () -> T?): T? = try {
        read()
    } catch (_: Exception) {
        null
    }
}

/** A signature file that was found: decoded, or the reason it could not be. */
internal sealed interface ScalaSignature {
    class Readable(val unit: ScalaUnit) : ScalaSignature
    class Unreadable(val reason: String) : ScalaSignature
}

/** The outcome for one class: its views, or why there are none. */
internal sealed interface ScalaViewResult {
    class Views(val views: ScalaClassViews) : ScalaViewResult

    /** No signature covers this class (a local or anonymous one, say): plain JVM view, nothing to report. */
    data object None : ScalaViewResult

    /** There is a signature and it is broken, unsupported or missing its file. */
    class Unreadable(val reason: String) : ScalaViewResult
}

/**
 * Entry point of the Scala view: from an ASM node to Scala declarations, never
 * throwing (issue #30). Nothing is loaded; the class file and the `.tasty` file
 * are only read as bytes.
 */
internal object ScalaViews {

    private const val SHORT_SIGNATURE = "Lscala/reflect/ScalaSignature;"
    private const val LONG_SIGNATURE = "Lscala/reflect/ScalaLongSignature;"
    private const val TASTY_ATTRIBUTE = "TASTY"

    /** `ScalaSig` marks a class that carries a signature, `Scala` one whose signature is elsewhere. */
    private val SCALA_ATTRIBUTES = setOf("ScalaSig", "Scala", TASTY_ATTRIBUTE)

    /** How many enclosing names to try for a nested class; deeper nesting keeps the JVM view. */
    private const val MAX_OUTER_NAMES = 16

    /** Whether scalac wrote this class file; needs no signature, only the marker attribute. */
    fun isScala(node: ClassNode): Boolean = node.attrs?.any { it.type in SCALA_ATTRIBUTES } == true

    /** Whether this is the class of an `object`: it holds its own single instance. */
    fun isObject(node: ClassNode): Boolean =
        node.fields?.any { it.name == "MODULE$" && it.desc == "L${node.name};" } == true

    fun read(node: ClassNode, info: ClassInfo, siblings: ScalaSiblings): ScalaViewResult = try {
        when (val signature = signatureFor(node, siblings)) {
            null -> ScalaViewResult.None
            is ScalaSignature.Unreadable -> ScalaViewResult.Unreadable(signature.reason)
            is ScalaSignature.Readable -> {
                val own = signature.unit.declaration(node.name)
                val hasForwarders = !node.name.endsWith("$") && info.methods.any { it.access.has(AccessFlag.STATIC) }
                val companion = if (hasForwarders || own == null) signature.unit.declaration(node.name + "$") else null
                if (own == null && companion == null) {
                    ScalaViewResult.None
                } else {
                    ScalaViewResult.Views(ScalaMembers.viewsFor(info, own, companion))
                }
            }
        }
    } catch (failure: ScalaFormatException) {
        ScalaViewResult.Unreadable(failure.message ?: "malformed signature")
    } catch (_: Exception) {
        ScalaViewResult.Unreadable("malformed signature")
    }

    private fun signatureFor(node: ClassNode, siblings: ScalaSiblings): ScalaSignature? {
        val own = siblings.remember(node.name) { readSignature(node, siblings) }
        if (own != null) return own
        return enclosingSignature(node.name, siblings)
    }

    /** The declarations covering [internalName], when its signature is there and readable. */
    fun unitOf(internalName: String, siblings: ScalaSiblings): ScalaUnit? {
        val signature = siblings.signatureOf(internalName) ?: enclosingSignature(internalName, siblings)
        return (signature as? ScalaSignature.Readable)?.unit
    }

    private fun enclosingSignature(name: String, siblings: ScalaSiblings): ScalaSignature? {
        var dollar = name.indexOf('$', startIndex = name.lastIndexOf('/') + 2)
        repeat(MAX_OUTER_NAMES) {
            if (dollar == -1) return null
            siblings.signatureOf(name.substring(0, dollar))?.let { return it }
            dollar = name.indexOf('$', startIndex = dollar + 1)
        }
        return null
    }

    /** The signature [node] itself carries, or `null` when it carries none. */
    fun readSignature(node: ClassNode, siblings: ScalaSiblings): ScalaSignature? {
        val annotation = node.visibleAnnotations.orEmpty().firstOrNull { it.desc == SHORT_SIGNATURE || it.desc == LONG_SIGNATURE }
        val hasTasty = node.attrs?.any { it.type == TASTY_ATTRIBUTE } == true
        if (annotation == null && !hasTasty) return null
        return try {
            ScalaSignature.Readable(
                if (hasTasty) {
                    TastyUnit.read(
                        siblings.tasty(node.name)
                            ?: return ScalaSignature.Unreadable("${node.name.substringAfterLast('/')}.tasty is missing"),
                    )
                } else {
                    PickleUnit.read(PickleUnit.decodeAnnotation(signatureText(requireNotNull(annotation))))
                },
            )
        } catch (failure: ScalaFormatException) {
            ScalaSignature.Unreadable(failure.message ?: "malformed signature")
        } catch (_: Exception) {
            ScalaSignature.Unreadable("malformed signature")
        }
    }

    private fun signatureText(annotation: AnnotationNode): List<String> {
        val values = annotation.values.orEmpty()
        val bytes = values.indexOf("bytes").takeIf { it >= 0 && it % 2 == 0 }?.let { values.getOrNull(it + 1) }
        return when (bytes) {
            is String -> listOf(bytes)
            is List<*> -> bytes.map { it as? String ?: throw ScalaFormatException("signature holds a non-string part") }
            else -> throw ScalaFormatException("signature annotation has no bytes")
        }
    }
}

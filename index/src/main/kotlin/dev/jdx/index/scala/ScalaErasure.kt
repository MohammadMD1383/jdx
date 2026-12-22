package dev.jdx.index.scala

import dev.jdx.core.model.JvmPrimitive
import dev.jdx.core.model.ScalaNames
import dev.jdx.core.model.TypeName
import dev.jdx.core.model.arrayTypeName

/** How well a Scala type agrees with the erased JVM type in a descriptor. */
internal enum class ErasureFit {
    /** The type erases to exactly this. */
    MATCH,

    /** Nothing contradicts it, but it depends on something outside this file (an alias, a value class). */
    POSSIBLE,

    /** It cannot erase to this. */
    CONFLICT,
}

/**
 * Compares Scala types with descriptor types (issue #30). Neither signature
 * format records JVM descriptors, so this is what ties a Scala declaration to a
 * method. It never decides on a maybe: an unknown name is [ErasureFit.POSSIBLE],
 * and [ScalaMembers] pairs those only when nothing else is left.
 */
internal object ScalaErasure {

    fun fit(type: ScalaType, jvm: TypeName, depth: Int = 0): ErasureFit {
        // A type bounded by itself (`A <: Comparable[A]`) ends at Comparable; this stops hostile loops.
        if (depth > MAX_STEPS) return ErasureFit.POSSIBLE
        return when (type) {
            is ScalaType.Ref -> ref(type, jvm, depth)
            is ScalaType.ByName -> named("scala.Function0", jvm)
            is ScalaType.Repeated -> when {
                jvm is TypeName.ArrayType -> ErasureFit.POSSIBLE // @varargs forwarder
                jvm.binaryName in SEQ_CLASSES -> ErasureFit.MATCH
                else -> ErasureFit.CONFLICT
            }
            is ScalaType.Literal -> fit(type.widened, jvm, depth + 1)
            is ScalaType.Wildcard -> type.high?.let { fit(it, jvm, depth + 1) } ?: top(jvm)
            is ScalaType.Refined -> {
                val first = type.parents.firstOrNull() ?: return top(jvm)
                if (fit(first, jvm, depth + 1) == ErasureFit.MATCH) ErasureFit.MATCH else ErasureFit.POSSIBLE
            }
            is ScalaType.Existential -> fit(type.type, jvm, depth + 1)
            is ScalaType.Singleton, is ScalaType.Infix, is ScalaType.Lambda, is ScalaType.Match -> ErasureFit.POSSIBLE
        }
    }

    private fun ref(type: ScalaType.Ref, jvm: TypeName, depth: Int): ErasureFit {
        type.resolves?.let { resolve ->
            return resolve()?.let { fit(it, jvm, depth + 1) } ?: ErasureFit.POSSIBLE
        }
        val path = ScalaWellKnown.dealias(type.path)
        PRIMITIVES[path]?.let { primitive ->
            return if ((jvm as? TypeName.PrimitiveType)?.primitive == primitive) ErasureFit.MATCH else ErasureFit.CONFLICT
        }
        return when (path) {
            "scala.Unit" -> agree(jvm.binaryName == "void" || jvm.binaryName == "scala.runtime.BoxedUnit")
            "scala.Any", "scala.AnyRef", "scala.AnyVal", "scala.Matchable", "scala.Singleton", "java.lang.Object" -> top(jvm)
            "scala.Nothing" -> if (jvm.binaryName == "scala.runtime.Nothing$") ErasureFit.MATCH else ErasureFit.POSSIBLE
            "scala.Null" -> if (jvm.binaryName == "scala.runtime.Null$") ErasureFit.MATCH else ErasureFit.POSSIBLE
            "scala.Array" -> array(type, jvm, depth)
            else -> named(if (path.startsWith("scala.ContextFunction")) path.replace("ContextFunction", "Function") else path, jvm)
        }
    }

    private fun array(type: ScalaType.Ref, jvm: TypeName, depth: Int): ErasureFit {
        val element = type.arguments.singleOrNull() ?: return ErasureFit.POSSIBLE
        if (jvm !is TypeName.ArrayType) {
            // `Array[T]` with an unbounded `T` erases to Object, because it may hold primitives.
            return if (jvm.binaryName == "java.lang.Object" && element is ScalaType.Ref && element.resolves != null) {
                ErasureFit.MATCH
            } else if (jvm.binaryName == "java.lang.Object") {
                ErasureFit.POSSIBLE
            } else {
                ErasureFit.CONFLICT
            }
        }
        val inner = if (jvm.dimensions == 1) jvm.elementType else arrayTypeName(jvm.elementType, jvm.dimensions - 1)
        return fit(element, inner, depth + 1)
    }

    private fun top(jvm: TypeName): ErasureFit = agree(jvm.binaryName == "java.lang.Object")

    private fun agree(same: Boolean): ErasureFit = if (same) ErasureFit.MATCH else ErasureFit.CONFLICT

    /**
     * A class by name. Paths are dotted all the way (`a.Outer.Inner`), so nesting is
     * compared the same way. A different name is not a conflict: the path may be an
     * alias, or a value class that erases to what it wraps.
     */
    private fun named(path: String, jvm: TypeName): ErasureFit {
        if (jvm !is TypeName.ClassType) return ErasureFit.POSSIBLE
        val encoded = path.split('.').joinToString(".") { ScalaNames.encode(it) }
        val same = jvm.binaryName == encoded || jvm.fqn == encoded || jvm.fqn.replace("package$.", "") == encoded
        return if (same) ErasureFit.MATCH else ErasureFit.POSSIBLE
    }

    private const val MAX_STEPS = 32

    private val SEQ_CLASSES = setOf("scala.collection.immutable.Seq", "scala.collection.Seq")

    private val PRIMITIVES = mapOf(
        "scala.Boolean" to JvmPrimitive.BOOLEAN,
        "scala.Byte" to JvmPrimitive.BYTE,
        "scala.Short" to JvmPrimitive.SHORT,
        "scala.Char" to JvmPrimitive.CHAR,
        "scala.Int" to JvmPrimitive.INT,
        "scala.Long" to JvmPrimitive.LONG,
        "scala.Float" to JvmPrimitive.FLOAT,
        "scala.Double" to JvmPrimitive.DOUBLE,
    )
}

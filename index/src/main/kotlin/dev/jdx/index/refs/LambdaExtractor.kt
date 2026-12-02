package dev.jdx.index.refs

import org.objectweb.asm.ClassReader
import org.objectweb.asm.Handle
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.InvokeDynamicInsnNode

/**
 * Finds lambdas and method references in class-file bytes (issue #178).
 *
 * javac and kotlinc compile both to `invokedynamic` whose bootstrap is
 * `java.lang.invoke.LambdaMetafactory.metafactory` (or `altMetafactory`). The
 * call-site descriptor returns the functional interface the callback is typed
 * as; the bootstrap's second static argument is the implementation handle. A
 * handle to a synthetic method of the same class is a **lambda** body; any
 * other handle is a **method reference** to that method.
 *
 * Like the other extractors this never loads the class and never throws:
 * unparseable bytes yield an empty list.
 */
public object LambdaExtractor {

    public const val KIND_LAMBDA: String = "lambda"
    public const val KIND_METHOD_REFERENCE: String = "method-reference"

    private const val METAFACTORY_OWNER = "java/lang/invoke/LambdaMetafactory"
    private val MARKER: ByteArray = METAFACTORY_OWNER.toByteArray(Charsets.US_ASCII)

    /**
     * One callback creation. [hostMember]/[hostDescriptor] name the method
     * that contains the `invokedynamic`; [interfaceBinary] is the functional
     * interface (binary name); [implOwner]/[implName]/[implDescriptor] is the
     * implementation handle.
     */
    public data class LambdaSite(
        public val hostMember: String,
        public val hostDescriptor: String,
        public val interfaceBinary: String,
        public val kind: String,
        public val implOwner: String,
        public val implName: String,
        public val implDescriptor: String,
    )

    /** Cheap pre-check: the constant pool names the lambda bootstrap owner. */
    public fun mayContainLambdas(classBytes: ByteArray): Boolean {
        val limit = classBytes.size - MARKER.size
        var i = 0
        outer@ while (i <= limit) {
            for (j in MARKER.indices) {
                if (classBytes[i + j] != MARKER[j]) {
                    i++
                    continue@outer
                }
            }
            return true
        }
        return false
    }

    /** Every lambda or method reference in [classBytes], first-wins deduplicated, in class order. */
    public fun extract(classBytes: ByteArray): List<LambdaSite> {
        if (!mayContainLambdas(classBytes)) return emptyList()
        val node = try {
            ClassNode().also { ClassReader(classBytes).accept(it, ClassReader.SKIP_FRAMES or ClassReader.SKIP_DEBUG) }
        } catch (_: Exception) {
            return emptyList()
        }
        val synthetic = node.methods.orEmpty()
            .filter { (it.access and Opcodes.ACC_SYNTHETIC) != 0 }
            .map { it.name to it.desc }
            .toSet()
        val sites = LinkedHashMap<LambdaSite, LambdaSite>()
        for (method in node.methods.orEmpty()) {
            for (instruction in method.instructions?.toArray().orEmpty()) {
                if (instruction !is InvokeDynamicInsnNode) continue
                val bsm = instruction.bsm ?: continue
                if (bsm.owner != METAFACTORY_OWNER) continue
                val impl = instruction.bsmArgs?.getOrNull(1) as? Handle ?: continue
                val iface = try {
                    Type.getReturnType(instruction.desc)
                } catch (_: Exception) {
                    continue
                }
                if (iface.sort != Type.OBJECT) continue
                val ownBody = impl.owner == node.name && (impl.name to impl.desc) in synthetic
                val site = LambdaSite(
                    hostMember = method.name,
                    hostDescriptor = method.desc,
                    interfaceBinary = iface.className,
                    kind = if (ownBody) KIND_LAMBDA else KIND_METHOD_REFERENCE,
                    implOwner = impl.owner.replace('/', '.'),
                    implName = impl.name,
                    implDescriptor = impl.desc,
                )
                sites.putIfAbsent(site, site)
            }
        }
        return sites.values.toList()
    }
}

package dev.jdx.index.flow

import dev.jdx.core.render.FlowExit
import dev.jdx.core.render.FlowHandler
import dev.jdx.core.render.FlowValue
import dev.jdx.core.render.JsonEscape
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ConstantDynamic
import org.objectweb.asm.Handle
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.AbstractInsnNode
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FieldInsnNode
import org.objectweb.asm.tree.IincInsnNode
import org.objectweb.asm.tree.InsnNode
import org.objectweb.asm.tree.IntInsnNode
import org.objectweb.asm.tree.InvokeDynamicInsnNode
import org.objectweb.asm.tree.LabelNode
import org.objectweb.asm.tree.LdcInsnNode
import org.objectweb.asm.tree.LineNumberNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.MethodNode
import org.objectweb.asm.tree.MultiANewArrayInsnNode
import org.objectweb.asm.tree.TryCatchBlockNode
import org.objectweb.asm.tree.TypeInsnNode
import org.objectweb.asm.tree.VarInsnNode
import org.objectweb.asm.tree.analysis.Analyzer
import org.objectweb.asm.tree.analysis.AnalyzerException
import org.objectweb.asm.tree.analysis.Frame
import org.objectweb.asm.tree.analysis.SourceInterpreter
import org.objectweb.asm.tree.analysis.SourceValue
import org.objectweb.asm.util.Printer

/**
 * Dataflow-lite for one method (issue #288, slice of #28): which values reach
 * each `throw` and value `return`, read with ASM's [Analyzer] over a
 * [SourceInterpreter] — the class is parsed, never loaded.
 *
 * "Lite" means: one method, no inter-procedural reasoning, no aliasing or heap
 * tracking, no branch feasibility. A value is traced back through locals,
 * `dup` and `checkcast` until it reaches a producer (a constant, `new`, a
 * parameter, a field read, a call, a caught exception, …). Anything deeper
 * than [MAX_DEPTH] hops, or a cycle, reads as `unknown` — never a guess.
 *
 * Pure function of the class bytes: deterministic, bytecode-ordered output.
 */
public object FlowAnalyzer {

    /** Trace hops before a value reads as `unknown` (loops, long store chains). */
    private const val MAX_DEPTH: Int = 12

    /** Producer visits per method before the rest read as `unknown` (bounds huge methods). */
    private const val MAX_STEPS: Int = 100_000

    /** The facts for one method; [failure] is set when ASM's analysis gave up. */
    public data class Result(
        public val file: String?,
        public val hasCode: Boolean,
        public val declaredThrows: List<String>,
        public val exits: List<FlowExit>,
        public val handlers: List<FlowHandler>,
        public val failure: String? = null,
    )

    /**
     * Analyses method [name]/[descriptor] of [classBytes]; `null` when the class
     * declares no such method. Malformed bytecode never throws: the analysis
     * failure is reported in [Result.failure] and exits fall back to `unknown`.
     */
    public fun analyze(classBytes: ByteArray, name: String, descriptor: String): Result? {
        val node = ClassNode()
        ClassReader(classBytes).accept(node, ClassReader.SKIP_FRAMES)
        val method = node.methods.firstOrNull { it.name == name && it.desc == descriptor } ?: return null
        val throws = method.exceptions.orEmpty().map(::binaryOf)
        if (method.instructions.size() == 0) {
            return Result(node.sourceFile, hasCode = false, declaredThrows = throws, exits = emptyList(), handlers = emptyList())
        }
        return MethodFlow(node, method).run()
    }

    /** The `throw` exits of one method, for `usages --kind throw --sites` (issue #313). */
    public data class MethodThrows(
        public val name: String,
        public val descriptor: String,
        public val file: String?,
        public val throws: List<FlowExit>,
    )

    /**
     * Every method of [classBytes] that contains an `athrow`, with its `throw`
     * exits traced like [analyze] (issue #313). Methods without an `athrow`
     * are skipped before the analyzer runs, so the cost is paid only where a
     * throw site exists. A malformed class yields an empty list.
     */
    public fun throwSites(classBytes: ByteArray): List<MethodThrows> {
        val node = ClassNode()
        try {
            ClassReader(classBytes).accept(node, ClassReader.SKIP_FRAMES)
        } catch (e: RuntimeException) {
            return emptyList()
        }
        val out = mutableListOf<MethodThrows>()
        for (method in node.methods) {
            if (method.instructions.none { it.opcode == Opcodes.ATHROW }) continue
            val result = MethodFlow(node, method).run()
            val throws = result.exits.filter { it.kind == "throw" }
            if (throws.isNotEmpty()) out.add(MethodThrows(method.name, method.desc, result.file, throws))
        }
        return out
    }

    /** Synthetic producers ASM's initial/handler frames carry (they have no instruction). */
    private class ParamMarker(val local: Int, val type: Type?) : LabelNode()

    private class CaughtMarker(val type: String?) : LabelNode()

    /**
     * [SourceInterpreter] whose parameter/exception values remember where they
     * came from. One marker per parameter slot and per handler, reused on every
     * visit: a fresh marker per visit would grow the merged sets forever and the
     * analysis would never reach its fixpoint.
     */
    private class MarkingInterpreter : SourceInterpreter(Opcodes.ASM9) {
        private val params = HashMap<Int, ParamMarker>()
        private val caught = java.util.IdentityHashMap<TryCatchBlockNode, CaughtMarker>()

        override fun newParameterValue(isInstanceMethod: Boolean, local: Int, type: Type?): SourceValue =
            SourceValue(type?.size ?: 1, params.getOrPut(local) { ParamMarker(local, type) })

        override fun newExceptionValue(
            tryCatchBlockNode: TryCatchBlockNode,
            handlerFrame: Frame<SourceValue>,
            exceptionType: Type?,
        ): SourceValue = SourceValue(1, caught.getOrPut(tryCatchBlockNode) { CaughtMarker(tryCatchBlockNode.type) })
    }

    private class MethodFlow(private val owner: ClassNode, private val method: MethodNode) {
        private val insns = method.instructions
        private val lines = IntArray(insns.size()) { -1 }
        private val isStatic = method.access and Opcodes.ACC_STATIC != 0
        private val returnType = Type.getReturnType(method.desc)
        private var frames: Array<Frame<SourceValue>?> = arrayOfNulls(0)
        private val memo = java.util.IdentityHashMap<AbstractInsnNode, List<FlowValue>>()
        private var steps = 0

        init {
            var current = -1
            for (i in 0 until insns.size()) {
                val insn = insns.get(i)
                if (insn is LineNumberNode) current = insn.line
                lines[i] = current
            }
        }

        fun run(): Result {
            val failure = try {
                frames = Analyzer(MarkingInterpreter()).analyze(owner.name, method)
                null
            } catch (e: AnalyzerException) {
                "flow analysis failed for ${binaryOf(owner.name)}#${method.name}: ${e.message}"
            } catch (e: RuntimeException) {
                "flow analysis failed for ${binaryOf(owner.name)}#${method.name}: ${e.javaClass.simpleName}"
            }
            val exits = mutableListOf<FlowExit>()
            for (i in 0 until insns.size()) {
                val insn = insns.get(i)
                val op = insn.opcode
                val isThrow = op == Opcodes.ATHROW
                val isValueReturn = op in Opcodes.IRETURN..Opcodes.ARETURN
                if (!isThrow && !isValueReturn) continue
                val frame = frames.getOrNull(i)
                // Unreachable code (no frame) never runs: skip it rather than invent rows.
                if (frame == null && failure == null) continue
                val values = if (frame == null) {
                    listOf(FlowValue("unknown"))
                } else {
                    resolve(frame.getStack(frame.stackSize - 1), i, 0, mutableSetOf())
                }
                val type = if (isThrow) {
                    values.mapNotNull { it.type }.distinct().takeIf { it.isNotEmpty() }?.joinToString(" | ")
                } else {
                    returnType.className
                }
                exits.add(FlowExit(if (isThrow) "throw" else "return", values, type, lineAt(i)))
            }
            return Result(
                file = owner.sourceFile,
                hasCode = true,
                declaredThrows = method.exceptions.orEmpty().map(::binaryOf),
                exits = exits,
                handlers = handlers(),
                failure = failure,
            )
        }

        private fun lineAt(index: Int): Int? = lines.getOrNull(index)?.takeIf { it > 0 }

        /** Line of the first real instruction at/after [label]. */
        private fun lineAfter(label: LabelNode): Int? {
            var node: AbstractInsnNode? = label
            while (node != null && node.opcode < 0) node = node.next
            return node?.let { lineAt(insns.indexOf(it)) } ?: lineAt(insns.indexOf(label))
        }

        /** Line of the last real instruction before [label] (a try range's end is exclusive). */
        private fun lineBefore(label: LabelNode): Int? {
            var node: AbstractInsnNode? = label.previous
            while (node != null && node.opcode < 0) node = node.previous
            return node?.let { lineAt(insns.indexOf(it)) }
        }

        private fun handlers(): List<FlowHandler> = method.tryCatchBlocks.orEmpty()
            .map { block ->
                FlowHandler(
                    type = block.type?.let(::binaryOf) ?: "any",
                    startLine = lineAfter(block.start),
                    endLine = lineBefore(block.end),
                    handlerLine = lineAfter(block.handler),
                )
            }
            .distinct()

        /** The producers behind [value] read at instruction [at], in bytecode order, deduplicated. */
        private fun resolve(value: SourceValue, at: Int, depth: Int, seen: MutableSet<AbstractInsnNode>): List<FlowValue> {
            val sources = value.insns.sortedBy { order(it) }
            if (sources.isEmpty()) return listOf(FlowValue("unknown"))
            return sources.flatMap { producer(it, depth, seen) }.distinct()
        }

        private fun order(insn: AbstractInsnNode): Int = when (insn) {
            is ParamMarker -> -1_000_000 + insn.local
            is CaughtMarker -> -500_000
            else -> insns.indexOf(insn)
        }

        /** Top of the operand stack just before [insn] runs. */
        private fun operandOf(insn: AbstractInsnNode, depth: Int, seen: MutableSet<AbstractInsnNode>): List<FlowValue> {
            val index = insns.indexOf(insn)
            val frame = frames.getOrNull(index) ?: return listOf(FlowValue("unknown"))
            if (frame.stackSize == 0) return listOf(FlowValue("unknown"))
            return resolve(frame.getStack(frame.stackSize - 1), index, depth + 1, seen)
        }

        private fun producer(insn: AbstractInsnNode, depth: Int, seen: MutableSet<AbstractInsnNode>): List<FlowValue> {
            if (depth > MAX_DEPTH) return listOf(FlowValue("unknown"))
            when (insn) {
                is ParamMarker -> return listOf(paramValue(insn))
                is CaughtMarker -> {
                    val caught = insn.type?.let(::binaryOf)
                    return listOf(FlowValue("caught", caught ?: "any", caught ?: "java.lang.Throwable"))
                }
                else -> Unit
            }
            memo[insn]?.let { return it }
            if (!seen.add(insn) || ++steps > MAX_STEPS) return listOf(FlowValue("unknown"))
            try {
                // Memoised per producer: merges that fan out and back in (diamonds of
                // stores) would otherwise be walked once per path. A value cut short by
                // a cycle stays `unknown` for later reads too — conservative, never a guess.
                return classify(insn, depth, seen).also { memo[insn] = it }
            } finally {
                seen.remove(insn)
            }
        }

        private fun classify(insn: AbstractInsnNode, depth: Int, seen: MutableSet<AbstractInsnNode>): List<FlowValue> {
            val op = insn.opcode
            return when {
                op == Opcodes.ACONST_NULL -> listOf(FlowValue("null"))
                op in Opcodes.ICONST_M1..Opcodes.ICONST_5 -> listOf(FlowValue("const", (op - Opcodes.ICONST_0).toString(), "int"))
                op == Opcodes.LCONST_0 || op == Opcodes.LCONST_1 -> listOf(FlowValue("const", "${op - Opcodes.LCONST_0}L", "long"))
                op in Opcodes.FCONST_0..Opcodes.FCONST_2 -> listOf(FlowValue("const", "${op - Opcodes.FCONST_0}.0f", "float"))
                op == Opcodes.DCONST_0 || op == Opcodes.DCONST_1 -> listOf(FlowValue("const", "${op - Opcodes.DCONST_0}.0", "double"))
                insn is IntInsnNode && (op == Opcodes.BIPUSH || op == Opcodes.SIPUSH) ->
                    listOf(FlowValue("const", insn.operand.toString(), "int"))
                insn is LdcInsnNode -> listOf(ldcValue(insn.cst))
                insn is TypeInsnNode && op == Opcodes.NEW -> listOf(binaryOf(insn.desc).let { FlowValue("new", it, it) })
                insn is TypeInsnNode && op == Opcodes.ANEWARRAY -> {
                    val element = Type.getObjectType(insn.desc).className
                    listOf(FlowValue("new", "$element[]", "$element[]"))
                }
                insn is IntInsnNode && op == Opcodes.NEWARRAY -> {
                    val element = primitiveArrayElement(insn.operand)
                    listOf(FlowValue("new", "$element[]", "$element[]"))
                }
                insn is TypeInsnNode && op == Opcodes.CHECKCAST -> {
                    val cast = Type.getObjectType(insn.desc).className
                    operandOf(insn, depth, seen).map { it.copy(type = cast) }
                }
                // `dup`, and the `dup_x1`/`dup_x2` of `return this.f = v`: the surviving
                // copy is the operand on top before the dup. The `dup2` family only
                // copies one value when that value is a long/double.
                op == Opcodes.DUP || op == Opcodes.DUP_X1 || op == Opcodes.DUP_X2 -> operandOf(insn, depth, seen)
                op == Opcodes.DUP2 || op == Opcodes.DUP2_X1 || op == Opcodes.DUP2_X2 ->
                    if (topSize(insn) == 2) operandOf(insn, depth, seen) else listOf(FlowValue("unknown"))
                op == Opcodes.SWAP -> listOf(FlowValue("unknown"))
                insn is MultiANewArrayInsnNode -> Type.getType(insn.desc).className.let { listOf(FlowValue("new", it, it)) }
                insn is VarInsnNode && op in Opcodes.ILOAD..Opcodes.ALOAD -> loadValue(insn, depth, seen)
                insn is FieldInsnNode -> listOf(
                    FlowValue("field", "${binaryOf(insn.owner)}#${insn.name}", Type.getType(insn.desc).className),
                )
                insn is MethodInsnNode -> listOf(
                    FlowValue("call", callRef(insn.owner, insn.name, insn.desc), Type.getReturnType(insn.desc).className),
                )
                insn is InvokeDynamicInsnNode -> listOf(indyValue(insn))
                op in Opcodes.IALOAD..Opcodes.SALOAD -> listOf(FlowValue("array", "element"))
                insn is IincInsnNode -> listOf(FlowValue("computed", "iinc"))
                insn is InsnNode || insn is TypeInsnNode || insn is IntInsnNode -> listOf(FlowValue("computed", opcodeName(op)))
                else -> listOf(FlowValue("unknown"))
            }
        }

        private fun topSize(insn: AbstractInsnNode): Int {
            val frame = frames.getOrNull(insns.indexOf(insn)) ?: return 0
            return if (frame.stackSize == 0) 0 else frame.getStack(frame.stackSize - 1).size
        }

        /** A local read: the stores reaching it, or the parameter it still holds. */
        private fun loadValue(insn: VarInsnNode, depth: Int, seen: MutableSet<AbstractInsnNode>): List<FlowValue> {
            val index = insns.indexOf(insn)
            val frame = frames.getOrNull(index) ?: return listOf(FlowValue("unknown"))
            val local = frame.getLocal(insn.`var`)
            val sources = local.insns.sortedBy { order(it) }
            if (sources.isEmpty()) return listOf(FlowValue("unknown"))
            return sources.flatMap { source ->
                when {
                    source is ParamMarker || source is CaughtMarker -> producer(source, depth + 1, seen)
                    source is VarInsnNode && source.opcode in Opcodes.ISTORE..Opcodes.ASTORE ->
                        if (depth + 1 > MAX_DEPTH || !seen.add(source)) {
                            listOf(FlowValue("unknown"))
                        } else {
                            try {
                                operandOf(source, depth + 1, seen)
                            } finally {
                                seen.remove(source)
                            }
                        }
                    source is IincInsnNode -> listOf(FlowValue("computed", "iinc"))
                    else -> listOf(FlowValue("unknown"))
                }
            }.distinct()
        }

        private fun paramValue(marker: ParamMarker): FlowValue {
            if (!isStatic && marker.local == 0) return FlowValue("this", null, binaryOf(owner.name))
            val name = parameterName(marker.local)
            return FlowValue("param", name, marker.type?.className)
        }

        /** LocalVariableTable name, then MethodParameters, else `argN` (N = declared position). */
        private fun parameterName(local: Int): String {
            method.localVariables.orEmpty()
                .firstOrNull { it.index == local && insns.indexOf(it.start) <= firstRealIndex() }
                ?.let { return it.name }
            val position = parameterPosition(local)
            method.parameters?.getOrNull(position)?.name?.let { return it }
            return "arg$position"
        }

        private fun firstRealIndex(): Int {
            for (i in 0 until insns.size()) if (insns.get(i).opcode >= 0) return i
            return 0
        }

        private fun parameterPosition(local: Int): Int {
            var slot = if (isStatic) 0 else 1
            Type.getArgumentTypes(method.desc).forEachIndexed { position, type ->
                if (slot == local) return position
                slot += type.size
            }
            return local
        }
    }

    private fun ldcValue(constant: Any?): FlowValue = when (constant) {
        is String -> FlowValue("const", JsonEscape.quote(constant), "java.lang.String")
        is Int -> FlowValue("const", constant.toString(), "int")
        is Long -> FlowValue("const", "${constant}L", "long")
        is Float -> FlowValue("const", "${constant}f", "float")
        is Double -> FlowValue("const", constant.toString(), "double")
        is Type -> when (constant.sort) {
            Type.METHOD -> FlowValue("const", "methodType ${constant.descriptor}", "java.lang.invoke.MethodType")
            else -> FlowValue("const", "${constant.className}.class", "java.lang.Class")
        }
        is Handle -> FlowValue("const", "methodHandle ${callRef(constant.owner, constant.name, constant.desc)}", "java.lang.invoke.MethodHandle")
        is ConstantDynamic -> FlowValue("const", "condy ${constant.name}", Type.getType(constant.descriptor).className)
        else -> FlowValue("unknown")
    }

    private fun indyValue(insn: InvokeDynamicInsnNode): FlowValue {
        val produced = Type.getReturnType(insn.desc).className
        return when (insn.bsm.owner) {
            "java/lang/invoke/LambdaMetafactory" -> FlowValue("lambda", produced, produced)
            "java/lang/invoke/StringConcatFactory" -> FlowValue("concat", null, produced)
            else -> FlowValue("indy", insn.name, produced)
        }
    }

    private fun callRef(owner: String, name: String, descriptor: String): String {
        val ownerText = if (owner.startsWith("[")) Type.getObjectType(owner).className else binaryOf(owner)
        if (!descriptor.startsWith("(")) return "$ownerText#$name"
        val params = runCatching { Type.getArgumentTypes(descriptor).joinToString(", ") { it.className } }
            .getOrElse { return "$ownerText#$name" }
        return "$ownerText#$name($params)"
    }

    private fun primitiveArrayElement(operand: Int): String = when (operand) {
        Opcodes.T_BOOLEAN -> "boolean"
        Opcodes.T_CHAR -> "char"
        Opcodes.T_FLOAT -> "float"
        Opcodes.T_DOUBLE -> "double"
        Opcodes.T_BYTE -> "byte"
        Opcodes.T_SHORT -> "short"
        Opcodes.T_INT -> "int"
        Opcodes.T_LONG -> "long"
        else -> "?"
    }

    private fun opcodeName(op: Int): String =
        Printer.OPCODES.getOrNull(op)?.lowercase() ?: "op$op"

    private fun binaryOf(internal: String): String = internal.replace('/', '.')
}

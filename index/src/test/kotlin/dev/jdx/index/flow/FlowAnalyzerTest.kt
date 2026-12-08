package dev.jdx.index.flow

import dev.jdx.core.render.FlowValue
import dev.jdx.index.flow.FlowFixtures.lineOf
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes

/** Issue #288 (slice of #28): [FlowAnalyzer] over javac output and a few hand-made edge cases. */
class FlowAnalyzerTest {

    private fun analyze(dir: Path, name: String, desc: String, vararg flags: String): FlowAnalyzer.Result =
        FlowAnalyzer.analyze(FlowFixtures.bytes(FlowFixtures.compile(dir, *flags)), name, desc).shouldNotBeNull()

    @Test
    fun `every return and throw of pick names its producer and line`(@TempDir dir: Path) {
        val result = analyze(dir, "pick", "(Ljava/lang/String;I)Ljava/lang/String;", "-g")
        result.failure.shouldBeNull()
        result.file shouldBe "Flows.java"
        result.hasCode shouldBe true
        result.declaredThrows shouldContainExactly listOf("java.io.IOException")
        result.exits.map { Triple(it.kind, it.values.map(FlowValue::text), it.line) } shouldContainExactly listOf(
            Triple("throw", listOf("new java.lang.IllegalArgumentException"), lineOf("L-npe")),
            Triple("return", listOf("null"), lineOf("L-null")),
            Triple("return", listOf("const \"zero\""), lineOf("L-const")),
            Triple("return", listOf("param s"), lineOf("L-param")),
            Triple("return", listOf("field fl.Flows#name"), lineOf("L-field")),
            Triple("return", listOf("call java.lang.String#trim()"), lineOf("L-call")),
            Triple("return", listOf("const \"big\"", "param s"), lineOf("L-merge")),
        )
        result.exits.first().type shouldBe "java.lang.IllegalArgumentException"
        result.exits.drop(1).map { it.type }.distinct() shouldContainExactly listOf("java.lang.String")
        result.handlers.shouldBeEmpty()
    }

    @Test
    fun `without LocalVariableTable parameters read as argN`(@TempDir dir: Path) {
        val result = analyze(dir, "pick", "(Ljava/lang/String;I)Ljava/lang/String;")
        result.exits.flatMap { it.values }.map { it.text() } shouldContain "param arg0"
    }

    @Test
    fun `MethodParameters names are used when present`(@TempDir dir: Path) {
        val result = analyze(dir, "pick", "(Ljava/lang/String;I)Ljava/lang/String;", "-parameters")
        result.exits.flatMap { it.values }.map { it.text() } shouldContain "param s"
    }

    @Test
    fun `catch and wrap - caught exception, handler region, call result`(@TempDir dir: Path) {
        val result = analyze(dir, "parse", "(I)I", "-g")
        result.exits.map { it.kind to it.values.map(FlowValue::text) } shouldContainExactly listOf(
            "return" to listOf("call java.lang.Integer#parseInt(java.lang.String)"),
            "throw" to listOf("new java.lang.IllegalStateException"),
        )
        result.exits[1].line shouldBe lineOf("L-wrap")
        result.handlers.single().type shouldBe "java.lang.NumberFormatException"
        result.handlers.single().startLine shouldBe lineOf("L-try")
        result.handlers.single().handlerLine shouldBe lineOf("L-try") + 1
    }

    @Test
    fun `rethrow of a caught exception is attributed to the catch type`(@TempDir dir: Path) {
        val result = analyze(dir, "rethrow", "(Ljava/lang/Runnable;)V", "-g")
        val exit = result.exits.single()
        exit.kind shouldBe "throw"
        exit.type shouldBe "java.lang.RuntimeException"
        exit.values.map(FlowValue::text) shouldContainExactly listOf("caught java.lang.RuntimeException")
        exit.line shouldBe lineOf("L-rethrow")
    }

    @Test
    fun `lambda concat cast wide array computed and dup_x1 producers`(@TempDir dir: Path) {
        val classes = FlowFixtures.compile(dir, "-g")
        val bytes = FlowFixtures.bytes(classes)
        fun single(name: String, desc: String): FlowValue =
            FlowAnalyzer.analyze(bytes, name, desc)!!.exits.single().values.single()
        single("supplier", "()Ljava/util/function/Supplier;") shouldBe
            FlowValue("lambda", "java.util.function.Supplier", "java.util.function.Supplier")
        single("concat", "(I)Ljava/lang/String;") shouldBe FlowValue("concat", null, "java.lang.String")
        single("cast", "(Ljava/lang/Object;)Ljava/lang/Object;") shouldBe FlowValue("param", "o", "java.lang.CharSequence")
        single("wide", "()J") shouldBe FlowValue("const", "5L", "long")
        single("array", "(I)[I") shouldBe FlowValue("new", "int[]", "int[]")
        single("sum", "(II)I") shouldBe FlowValue("computed", "iadd")
        single("assign", "(I)I") shouldBe FlowValue("param", "v", "int")
        single("throwParam", "(Ljava/lang/RuntimeException;)V") shouldBe
            FlowValue("param", "e", "java.lang.RuntimeException")
    }

    @Test
    fun `synchronized block yields an any handler and the field return`(@TempDir dir: Path) {
        val result = analyze(dir, "guarded", "(Ljava/lang/Object;)Ljava/lang/String;", "-g")
        result.exits.filter { it.kind == "return" }.map { it.values.map(FlowValue::text) } shouldContainExactly
            listOf(listOf("field fl.Flows#name"))
        // javac's monitor-exit cleanup rethrows whatever it caught.
        result.exits.filter { it.kind == "throw" }.flatMap { it.values }.map { it.text() }.distinct() shouldContainExactly
            listOf("caught any")
        result.handlers.map { it.type }.distinct() shouldContainExactly listOf("any")
    }

    @Test
    fun `void method without throws has no exits`(@TempDir dir: Path) {
        val result = analyze(dir, "nothing", "()V", "-g")
        result.exits.shouldBeEmpty()
        result.handlers.shouldBeEmpty()
    }

    @Test
    fun `constructor parameters and this`(@TempDir dir: Path) {
        val result = analyze(dir, "<init>", "(Ljava/lang/String;)V", "-g")
        result.exits.shouldBeEmpty()
    }

    @Test
    fun `unknown method is null`(@TempDir dir: Path) {
        val bytes = FlowFixtures.bytes(FlowFixtures.compile(dir))
        FlowAnalyzer.analyze(bytes, "nope", "()V").shouldBeNull()
    }

    @Test
    fun `abstract method has no code`() {
        val writer = ClassWriter(0)
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC or Opcodes.ACC_ABSTRACT, "a/A", null, "java/lang/Object", null)
        writer.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_ABSTRACT, "m", "()I", null, arrayOf("java/io/IOException")).visitEnd()
        writer.visitEnd()
        val result = FlowAnalyzer.analyze(writer.toByteArray(), "m", "()I").shouldNotBeNull()
        result.hasCode shouldBe false
        result.exits.shouldBeEmpty()
        result.declaredThrows shouldContainExactly listOf("java.io.IOException")
    }

    @Test
    fun `this, null throw, ldc class and unverifiable code degrade instead of failing`() {
        val writer = ClassWriter(ClassWriter.COMPUTE_MAXS)
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, "a/B", null, "java/lang/Object", null)
        writer.visitMethod(Opcodes.ACC_PUBLIC, "self", "()Ljava/lang/Object;", null, null).apply {
            visitCode()
            visitVarInsn(Opcodes.ALOAD, 0)
            visitInsn(Opcodes.ARETURN)
            visitMaxs(0, 0)
            visitEnd()
        }
        writer.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "boom", "()V", null, null).apply {
            visitCode()
            visitInsn(Opcodes.ACONST_NULL)
            visitInsn(Opcodes.ATHROW)
            visitMaxs(0, 0)
            visitEnd()
        }
        writer.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "klass", "()Ljava/lang/Class;", null, null).apply {
            visitCode()
            visitLdcInsn(org.objectweb.asm.Type.getObjectType("a/B"))
            visitInsn(Opcodes.ARETURN)
            visitMaxs(0, 0)
            visitEnd()
        }
        // Stack underflow: ASM's Analyzer rejects it; the analyzer reports, never throws.
        writer.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "broken", "()I", null, null).apply {
            visitCode()
            visitInsn(Opcodes.IRETURN)
            visitMaxs(1, 0)
            visitEnd()
        }
        writer.visitEnd()
        val bytes = writer.toByteArray()
        FlowAnalyzer.analyze(bytes, "self", "()Ljava/lang/Object;")!!.exits.single().values.single() shouldBe
            FlowValue("this", null, "a.B")
        val boom = FlowAnalyzer.analyze(bytes, "boom", "()V")!!.exits.single()
        boom.values.single() shouldBe FlowValue("null")
        boom.type.shouldBeNull()
        boom.line.shouldBeNull()
        FlowAnalyzer.analyze(bytes, "klass", "()Ljava/lang/Class;")!!.exits.single().values.single() shouldBe
            FlowValue("const", "a.B.class", "java.lang.Class")
        val broken = FlowAnalyzer.analyze(bytes, "broken", "()I")!!
        broken.failure.shouldNotBeNull()
        broken.exits.single().values.single() shouldBe FlowValue("unknown")
    }
}

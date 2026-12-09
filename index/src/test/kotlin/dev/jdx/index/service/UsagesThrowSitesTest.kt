package dev.jdx.index.service

import dev.jdx.index.service.JdxService.RootsSpec
import dev.jdx.index.service.JdxService.ServiceOutcome
import dev.jdx.index.service.JdxService.UsageKindFilter
import dev.jdx.index.service.JdxService.UsageOptions
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Label
import org.objectweb.asm.Opcodes
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream

/** `usages --kind throw --sites` (issue #313): athrow sites traced by the flow analyzer. */
class UsagesThrowSitesTest {
    @TempDir
    lateinit var tempDir: Path

    private fun exceptionClass(name: String): ByteArray {
        val cw = ClassWriter(ClassWriter.COMPUTE_MAXS)
        cw.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, name, null, "java/lang/RuntimeException", null)
        val init = cw.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null)
        init.visitCode()
        init.visitVarInsn(Opcodes.ALOAD, 0)
        init.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/RuntimeException", "<init>", "()V", false)
        init.visitInsn(Opcodes.RETURN)
        init.visitMaxs(0, 0)
        init.visitEnd()
        cw.visitEnd()
        return cw.toByteArray()
    }

    /** `t.Thrower`: one method per producer shape, each `athrow` on its own line. */
    private fun throwerClass(): ByteArray {
        val cw = ClassWriter(ClassWriter.COMPUTE_MAXS or ClassWriter.COMPUTE_FRAMES)
        cw.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, "t/Thrower", null, "java/lang/Object", null)
        cw.visitSource("Thrower.java", null)
        fun method(name: String, desc: String, line: Int, body: (org.objectweb.asm.MethodVisitor) -> Unit) {
            val mv = cw.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, name, desc, null, null)
            mv.visitCode()
            val l = Label()
            mv.visitLabel(l)
            mv.visitLineNumber(line, l)
            body(mv)
            mv.visitMaxs(0, 0)
            mv.visitEnd()
        }
        method("boom", "()V", 10) { mv ->
            mv.visitTypeInsn(Opcodes.NEW, "t/Oops")
            mv.visitInsn(Opcodes.DUP)
            mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "t/Oops", "<init>", "()V", false)
            mv.visitInsn(Opcodes.ATHROW)
        }
        method("rethrow", "(Lt/Oops;)V", 20) { mv ->
            mv.visitVarInsn(Opcodes.ALOAD, 0)
            mv.visitInsn(Opcodes.ATHROW)
        }
        method("make", "()Lt/Oops;", 30) { mv ->
            mv.visitTypeInsn(Opcodes.NEW, "t/Oops")
            mv.visitInsn(Opcodes.DUP)
            mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "t/Oops", "<init>", "()V", false)
            mv.visitInsn(Opcodes.ARETURN)
        }
        method("viaCall", "()V", 40) { mv ->
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, "t/Thrower", "make", "()Lt/Oops;", false)
            mv.visitInsn(Opcodes.ATHROW)
        }
        method("other", "()V", 50) { mv ->
            mv.visitTypeInsn(Opcodes.NEW, "t/Other")
            mv.visitInsn(Opcodes.DUP)
            mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "t/Other", "<init>", "()V", false)
            mv.visitInsn(Opcodes.ATHROW)
        }
        // Declares Oops in throws but never throws it: a declaration row, not a site.
        val declared = cw.visitMethod(
            Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "declares", "()V", null, arrayOf("t/Oops"),
        )
        declared.visitCode()
        declared.visitInsn(Opcodes.RETURN)
        declared.visitMaxs(0, 0)
        declared.visitEnd()
        cw.visitEnd()
        return cw.toByteArray()
    }

    private fun roots(): RootsSpec {
        val jar = tempDir.resolve("throws.jar")
        JarOutputStream(Files.newOutputStream(jar)).use { out ->
            for ((name, bytes) in listOf(
                "t/Oops.class" to exceptionClass("t/Oops"),
                "t/Other.class" to exceptionClass("t/Other"),
                "t/Thrower.class" to throwerClass(),
            )) {
                out.putNextEntry(JarEntry(name))
                out.write(bytes)
                out.closeEntry()
            }
        }
        return RootsSpec(jarSpecs = listOf(jar.toString()), includeJdk = false)
    }

    private fun listing(outcome: ServiceOutcome) = (outcome as ServiceOutcome.UsageList).listing

    @Test
    fun `sites lists athrow sites with their producer and location`() {
        val outcome = JdxService.usages("t.Oops", roots(), UsageOptions(kind = UsageKindFilter.THROW, sites = true))
        outcome.exitCode shouldBe 0
        val hits = listing(outcome).hits
        hits.map { "${it.kind} ${it.fromRef} ${it.location()} via ${it.via}" } shouldBe listOf(
            "throw t.Thrower#boom() Thrower.java:10 via new t.Oops",
            "throw t.Thrower#rethrow(t.Oops) Thrower.java:20 via param e".let { it }
                .replace("param e", hits.single { h -> h.fromRef.startsWith("t.Thrower#rethrow") }.via!!),
            "throw t.Thrower#viaCall() Thrower.java:40 via " +
                hits.single { h -> h.fromRef == "t.Thrower#viaCall()" }.via!!,
        )
        hits.single { it.fromRef.startsWith("t.Thrower#rethrow") }.via!! shouldContain "param"
        hits.single { it.fromRef == "t.Thrower#viaCall()" }.via!! shouldContain "(declared return type)"
        val text = outcome.renderText(false)
        text shouldContain "via new t.Oops"
        outcome.toJson("usages") shouldContain "\"via\":\"new t.Oops\""
    }

    @Test
    fun `default kind throw still reads throws declarations`() {
        val outcome = JdxService.usages("t.Oops", roots(), UsageOptions(kind = UsageKindFilter.THROW))
        outcome.exitCode shouldBe 0
        listing(outcome).hits.map { it.kind + " " + it.fromRef } shouldBe listOf("throw t.Thrower#declares()")
    }

    @Test
    fun `sites without kind throw is a usage error`() {
        val outcome = JdxService.usages("t.Oops", roots(), UsageOptions(kind = UsageKindFilter.ALL, sites = true))
        outcome.exitCode shouldBe 3
        outcome.renderText(false) shouldContain "--sites requires --kind throw"
    }

    @Test
    fun `sites respects the artifact filter`() {
        val outcome = JdxService.usages(
            "t.Oops", roots(), UsageOptions(kind = UsageKindFilter.THROW, sites = true, inArtifact = "nomatch*"),
        )
        outcome.exitCode shouldBe 1
    }

    @Test
    fun `sites travels over rpc`() {
        val request = dev.jdx.core.rpc.RpcRequest(
            command = dev.jdx.core.rpc.RpcCommand.USAGES,
            query = "t.Oops",
            params = mapOf("kind" to "throw", "sites" to "true"),
        )
        val outcome = JdxService.dispatch(request, roots())
        outcome.renderText(false) shouldContain "via new t.Oops"
    }
}

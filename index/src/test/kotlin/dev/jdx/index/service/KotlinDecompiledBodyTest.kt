package dev.jdx.index.service

import dev.jdx.core.model.Reconstruction
import dev.jdx.decompile.DecompileCache
import dev.jdx.decompile.DecompileResult
import dev.jdx.decompile.DecompilerEngine
import dev.jdx.decompile.DecompilerId
import dev.jdx.decompile.VineflowerDecompiler
import dev.jdx.index.artifact.ArtifactTestJars
import dev.jdx.index.service.JdxService.BodyOptions
import dev.jdx.index.service.JdxService.RootsSpec
import dev.jdx.index.service.JdxService.ServiceOutcome
import dev.jdx.index.service.JdxService.SourceOptions
import dev.jdx.testsupport.fixtures.FixtureJars
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.nio.file.Path
import java.util.zip.ZipFile
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.ClassReader
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode

/** `body` and `source --around` on a Kotlin class without sources (issue #358). */
@Tag("tier2")
class KotlinDecompiledBodyTest {

    @TempDir
    private lateinit var tempDir: Path

    private val name = "dev.jdx.fixtures.KotlinMembers"

    private fun roots(): RootsSpec {
        val entry = name.replace('.', '/') + ".class"
        val bytes = ZipFile(FixtureJars.binaryJar()).use { zip -> zip.getInputStream(zip.getEntry(entry)).readBytes() }
        return RootsSpec(listOf(ArtifactTestJars.craftJar(tempDir.resolve("bare.jar"), mapOf(entry to bytes)).toString()), includeJdk = false)
    }

    /** Fixed texts, counting how often each is asked for. */
    private class Scripted(val kotlin: String, val java: String) : DecompilerEngine {
        override val id = DecompilerId.VINEFLOWER
        var kotlinCalls = 0
        var javaCalls = 0
        override fun decompileClass(classBytes: ByteArray, binaryName: String, classpath: List<Path>): DecompileResult {
            kotlinCalls++
            return DecompileResult.Decompiled(kotlin, "test")
        }
        override fun decompileClassAsJava(classBytes: ByteArray, binaryName: String, classpath: List<Path>): DecompileResult {
            javaCalls++
            return DecompileResult.Decompiled(java, "test")
        }
    }

    private val kotlinText = "package dev.jdx.fixtures\n\npublic class KotlinMembers {\n" +
        "   public final fun originalName(value: Int): Int {\n      return 1 // kotlin\n   }\n}\n"
    private val javaText = "package dev.jdx.fixtures;\n\npublic class KotlinMembers {\n" +
        "   public final int renamedForJvm(int value) {\n      return 1; // java\n   }\n}\n"

    private fun body(engine: DecompilerEngine, ref: String = "$name#renamedForJvm(int)") =
        JdxService.body(ref, roots(), BodyOptions(decompiler = engine))

    @Test
    fun `kotlin text answers without a second decompilation`() {
        val engine = Scripted(kotlinText, javaText)
        val text = body(engine).renderText(false)
        text shouldContain "// kotlin"
        text shouldContain "decompiled by vineflower as Kotlin from bare.jar · dev/jdx/fixtures/KotlinMembers.kt:4-6"
        text shouldContain "⚠ reconstructed, brace-matched"
        text shouldNotContain "DECOMPILER_FALLBACK"
        (engine.kotlinCalls to engine.javaCalls) shouldBe (1 to 0)

        val around = JdxService.source(name, roots(), SourceOptions(aroundRef = "$name#renamedForJvm(int)", decompiler = engine))
        around.renderText(false) shouldContain "KotlinMembers.kt:4-6"
        engine.javaCalls shouldBe 0
    }

    @Test
    fun `java text answers when the kotlin text cannot`() {
        val gaveUp = kotlinText.replace("return 1 // kotlin", "// \$VF: Couldn't be decompiled")
        for (kotlin in listOf(gaveUp, kotlinText.replace("Int)", "Long)"), kotlinText.dropLast(2), kotlinText.replace("originalName", "other"))) {
            val engine = Scripted(kotlin, javaText)
            val text = body(engine).renderText(false)
            text shouldContain "// java"
            text shouldContain "decompiled by vineflower as Java from bare.jar · dev/jdx/fixtures/KotlinMembers.java:4-6"
            (engine.kotlinCalls to engine.javaCalls) shouldBe (1 to 1)
        }
    }

    @Test
    fun `javap still answers when neither text does`() {
        val text = body(Scripted("package a\n{", "package a;\n{{{")).renderText(false)
        text shouldContain "disassembled by javap"
        text shouldContain "DECOMPILER_FALLBACK"
    }

    @Test
    fun `the whole file is labelled kotlin`() {
        val text = JdxService.source(name, roots(), SourceOptions(decompiler = Scripted(kotlinText, javaText))).renderText(false)
        text shouldContain "decompiled by vineflower as Kotlin from bare.jar · dev/jdx/fixtures/KotlinMembers.kt:1-"
    }

    /** With the real engine, over a sample of the real standard library. */
    @Test
    fun `every reconstructed body of the kotlin standard library declares the member asked for`() {
        val library = Path.of(Regex::class.java.protectionDomain.codeSource.location.toURI())
        val roots = RootsSpec(listOf(library.toString()), includeJdk = false)
        val options = BodyOptions(decompiler = VineflowerDecompiler(DecompileCache(tempDir.resolve("cache"))))
        val forms = HashMap<Reconstruction?, Int>()
        for (type in listOf("kotlin.text.Regex", "kotlin.text.RegexKt", "kotlin.time.Duration", "kotlin.collections.ArrayDeque", "kotlin.UByteArray", "kotlin.text.MatchGroup")) {
            val node = ClassNode()
            ZipFile(library.toFile()).use { ClassReader(it.getInputStream(it.getEntry(type.replace('.', '/') + ".class"))).accept(node, 0) }
            for (method in node.methods) {
                if (method.name.startsWith("<") || method.access and Opcodes.ACC_SYNTHETIC != 0) continue
                withClue("$type#${method.name}${method.desc}") {
                    val outcome = JdxService.body("$type#${method.name}${method.desc}", roots, options)
                    outcome.exitCode shouldBe 0
                    val block = (outcome as ServiceOutcome.Body).block
                    val form = block.provenance.single().reconstruction
                    forms.merge(form, 1, Int::plus)
                    val text = block.lines.joinToString("\n")
                    // The value class writes its static `-impl` body under this name (see UByteArray).
                    if (method.name == "containsAll" && method.access and Opcodes.ACC_STATIC == 0) {
                        text shouldNotContain "iterator()"
                    }
                    when (form) {
                        Reconstruction.KOTLIN_BRACE_MATCHED -> {
                            val kotlinName = method.name.substringBefore('-').substringBefore('$')
                            val property = kotlinName.removePrefix("get").replaceFirstChar { it.lowercaseChar() }
                            (Regex("fun [^\n]*(\\b$kotlinName|`${Regex.escape(method.name)}`)\\(").containsMatchIn(text) ||
                                Regex("va[lr] ($property|$kotlinName)\\b").containsMatchIn(text)) shouldBe true
                        }
                        // `getSize-impl` is written `getSize_impl`, with its real name in a comment.
                        Reconstruction.JAVA -> text shouldContain method.name
                        else -> Unit
                    }
                }
            }
        }
        // Both rungs are exercised, and a readable body is the rule.
        val readable = (forms[Reconstruction.KOTLIN_BRACE_MATCHED] ?: 0) + (forms[Reconstruction.JAVA] ?: 0)
        withClue(forms) {
            (forms.getValue(Reconstruction.KOTLIN_BRACE_MATCHED) > 10) shouldBe true
            (readable * 10 > forms.values.sum() * 9) shouldBe true
        }
    }

    @Test
    fun `a member is served though the text of another one does not parse (issue 373)`() {
        val java = javaText.replace(
            "}\n}\n",
            "}\n   public static final Object catch(Object a) {\n" + "      1 x = 1.INSTANCE; new Foo;\n".repeat(12) + "   }\n}\n",
        )
        val outcome = body(Scripted(kotlin = "package dev.jdx.fixtures\n", java = java))
        val text = outcome.renderText(false)
        text shouldContain "// java"
        text shouldNotContain "DECOMPILER_FALLBACK"
    }
}

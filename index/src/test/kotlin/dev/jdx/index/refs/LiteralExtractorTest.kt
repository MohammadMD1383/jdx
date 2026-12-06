package dev.jdx.index.refs

import dev.jdx.index.asm.buildClass
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.objectweb.asm.Handle
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type

/**
 * Tier-1 coverage for [LiteralExtractor] (issue #86): LDC strings, field
 * ConstantValue, empty/hostile degradation, Type-LDC ignored, first-wins line.
 */
class LiteralExtractorTest {

    @Test
    fun `extracts LDC strings and String ConstantValue fields`() {
        val bytes = buildClass("lit/Keys") {
            source("Keys.java")
            field(
                Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC or Opcodes.ACC_FINAL,
                "TITLE",
                "Ljava/lang/String;",
                null,
                "notification.missing.title",
            )
            method(Opcodes.ACC_PUBLIC, "notify", "()V", null, null) {
                line(10)
                ldc("notification.missing.title")
                code(Opcodes.POP to null, Opcodes.RETURN to null)
            }
        }
        val hits = LiteralExtractor.extract(bytes)
        hits.map { Triple(it.kind, it.fromMember, it.value) }.shouldContainExactly(
            Triple("const", "TITLE", "notification.missing.title"),
            Triple("ldc", "notify", "notification.missing.title"),
        )
        val ldc = hits.single { it.kind == "ldc" }
        ldc.line shouldBe 10
        ldc.sourceFile shouldBe "Keys.java"
    }

    @Test
    fun `ignores Type LDC empty strings and non-String ConstantValue`() {
        val bytes = buildClass("lit/Skip") {
            field(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC or Opcodes.ACC_FINAL, "N", "I", null, 42)
            method(Opcodes.ACC_PUBLIC, "run", "()V", null, null) {
                ldc(Type.getType("Llit/Skip;"))
                ldc("")
                code(Opcodes.POP to null, Opcodes.POP to null, Opcodes.RETURN to null)
            }
        }
        LiteralExtractor.extract(bytes).shouldBeEmpty()
    }

    @Test
    fun `dedups repeated LDC of the same string keeping the first line`() {
        val bytes = buildClass("lit/Loop") {
            source("Loop.java")
            method(Opcodes.ACC_PUBLIC, "run", "()V", null, null) {
                line(3)
                ldc("same")
                line(7)
                ldc("same")
                code(Opcodes.POP to null, Opcodes.POP to null, Opcodes.RETURN to null)
            }
        }
        val hits = LiteralExtractor.extract(bytes)
        hits.size shouldBe 1
        hits.single().line shouldBe 3
    }

    @Test
    fun `hostile bytes degrade to empty never throw`() {
        LiteralExtractor.extract(byteArrayOf(1, 2, 3)).shouldBeEmpty()
        LiteralExtractor.extract(ByteArray(0)).shouldBeEmpty()
    }

    private val concatBootstrap = Handle(
        Opcodes.H_INVOKESTATIC,
        "java/lang/invoke/StringConcatFactory",
        "makeConcatWithConstants",
        "(Ljava/lang/invoke/MethodHandles\$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;" +
            "Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/invoke/CallSite;",
        false,
    )

    @Test
    fun `extracts makeConcatWithConstants recipes as concat hits (issue 217)`() {
        val bytes = buildClass("lit/Telemetry") {
            source("Telemetry.java")
            method(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "ping", "(Ljava/lang/String;)V", null, null) {
                line(8)
                code(Opcodes.ALOAD to 0)
                invokeDynamic(
                    "makeConcatWithConstants",
                    "(Ljava/lang/String;)Ljava/lang/String;",
                    concatBootstrap,
                    "http://\u0001/p",
                )
                line(9)
                code(Opcodes.ALOAD to 0)
                invokeDynamic(
                    "makeConcatWithConstants",
                    "(Ljava/lang/String;)Ljava/lang/String;",
                    concatBootstrap,
                    "tag \u0002 n=\u0002 \u0001",
                    "has\u0001tag",
                    7,
                )
                code(Opcodes.POP to null, Opcodes.POP to null, Opcodes.RETURN to null)
            }
        }
        val hits = LiteralExtractor.extract(bytes)
        hits.map { it.kind to it.value }.shouldContainExactly(
            "concat" to "has\u0001tag",
            "concat" to "http://\u0001/p",
            "concat" to "tag \u0002 n=7 \u0001",
        )
        val recipe = hits.single { it.value == "http://\u0001/p" }
        recipe.fromMember shouldBe "ping"
        recipe.line shouldBe 8
        recipe.sourceFile shouldBe "Telemetry.java"
        hits.single { it.value.startsWith("tag") }.line shouldBe 9
    }

    @Test
    fun `skips argument-only recipes and other invokedynamic sites`() {
        val lambdaBootstrap = Handle(
            Opcodes.H_INVOKESTATIC,
            "java/lang/invoke/LambdaMetafactory",
            "metafactory",
            "()V",
            false,
        )
        val bytes = buildClass("lit/NoText") {
            method(Opcodes.ACC_PUBLIC, "run", "()V", null, null) {
                invokeDynamic("makeConcatWithConstants", "(II)Ljava/lang/String;", concatBootstrap, "\u0001\u0001")
                invokeDynamic("run", "()Ljava/lang/Runnable;", lambdaBootstrap, "not a recipe")
                code(Opcodes.RETURN to null)
            }
        }
        LiteralExtractor.extract(bytes).shouldBeEmpty()
    }
}

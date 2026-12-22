package dev.jdx.sources

import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/**
 * [NativeKotlinParser] (issue #31): it can never parse, and it must know when that cost
 * the answer something. Commands turn [KotlinSourceParser.skippedKotlinSource] into a warning.
 */
class NativeKotlinParserTest {

    @TempDir
    lateinit var dir: Path

    private fun rootWith(name: String, text: String): SourceRoot {
        Files.writeString(Files.createDirectories(dir.resolve("p")).resolve(name), text)
        return openSourceRoot(dir)
    }

    @Test
    fun `a kt file that declares the class is reported as skipped`() {
        val parser = NativeKotlinParser()
        parser.skippedKotlinSource shouldBe false

        rootWith("Shapes.kt", "package p\nclass Circle { fun area() = 1 }\n").use { root ->
            listKotlinMembers(root, "p.Circle", parser).shouldBeInstanceOf<JavaMemberList.ParserUnavailable>()
        }

        parser.skippedKotlinSource shouldBe true
    }

    @Test
    fun `a root without a matching kt file skips nothing`() {
        val parser = NativeKotlinParser()

        rootWith("Other.kt", "package p\nclass Other\n").use { root ->
            listKotlinMembers(root, "p.Circle", parser).shouldBeInstanceOf<JavaMemberList.NoSource>()
        }

        parser.skippedKotlinSource shouldBe false
    }

    @Test
    fun `it is unavailable and names the way out`() {
        NativeKotlinParser().use { parser ->
            parser.available shouldBe false
            parser.detail shouldBe NATIVE_KOTLIN_LIMIT
            parser.parseKotlin("class A", "A.kt") shouldBe KotlinParse.Unavailable(NATIVE_KOTLIN_LIMIT)
        }
    }
}

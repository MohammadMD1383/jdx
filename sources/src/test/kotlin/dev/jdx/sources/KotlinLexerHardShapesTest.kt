package dev.jdx.sources

import dev.jdx.core.paths.JdxOs
import dev.jdx.testsupport.fixtures.SidecarJars
import dev.jdx.testsupport.paths.symlinkOrCopy
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * The shapes issue #180 names as risky for the brace-matching lexer: string
 * templates whose expressions hold braces, lambdas and nested strings; raw strings
 * over several lines (with extra closing quotes, lone `$` and `{`); trailing
 * lambdas (chained, labelled, nested, as an expression body); delimiter-like char
 * literals; multi-dollar raw strings. Every declaration in `HardShapes.kt` ends
 * with a `// END name` marker and is followed by `afterName`: the slice must reach
 * the marker and must not run into the next declaration.
 */
class KotlinLexerHardShapesTest {

    private val text: String =
        javaClass.getResourceAsStream("/kotlin-lexer/HardShapes.kt")!!.use { it.readBytes().decodeToString() }
            // A Windows checkout has CRLF; PSI offsets are over LF text, so compare on LF.
            .replace("\r\n", "\n")

    private val parsed: KotlinParse.Parsed by lazy {
        lexKotlinFile(text, "HardShapes.kt").shouldBeInstanceOf<KotlinParse.Parsed>()
    }

    private fun find(decls: List<KotlinDecl>, name: String): KotlinDecl? {
        for (d in decls) {
            if (d.name == name) return d
            find(d.children, name)?.let { return it }
        }
        return null
    }

    private fun slice(name: String): String {
        val decl = find(parsed.file.declarations, name) ?: error("lexer did not recover $name")
        return text.substring(decl.startOffset, decl.endOffset)
    }

    private fun checkSlice(name: String) {
        val s = slice(name)
        s shouldContain name
        s shouldContain "END $name"
        s shouldNotContain "after${name.replaceFirstChar { it.uppercase() }}"
    }

    @Test
    fun `the hard shapes file is brace-matched confidently`() {
        parsed.confident shouldBe true
        parsed.file.packageName shouldBe "hard.shapes"
    }

    @Test
    fun `templates with braces lambdas and nested strings`() = checkSlice("nestedTemplates")

    @Test
    fun `raw strings over several lines with extra closing quotes`() = checkSlice("rawStrings")

    @Test
    fun `trailing lambdas chained labelled and nested`() = checkSlice("trailingLambdas")

    @Test
    fun `an expression body continued by trailing lambdas on later lines`() = checkSlice("lambdaExpressionBody")

    @Test
    fun `an expression body that is a builder lambda`() = checkSlice("builderBody")

    @Test
    fun `delimiter-like char literals and escapes`() = checkSlice("chars")

    @Test
    fun `when branches with braces and string keys`() = checkSlice("whenBranches")

    @Test
    fun `member shapes - getter template, lambda property, escaped dollar`() {
        checkSlice("label")
        checkSlice("handler")
        checkSlice("member")
    }

    @Test
    fun `multi-dollar raw strings keep a single dollar brace literal`() = checkSlice("multiDollar")

    @Test
    fun `expression bodies continued by elvis and boolean operators`() {
        checkSlice("elvisChain")
        checkSlice("booleanChain")
        checkSlice("bodyOnNextLine")
        checkSlice("generic")
    }

    @Test
    fun `lambda-valued top-level property and backticked names`() {
        checkSlice("topLevelLambda")
        val s = slice("with spaces")
        s shouldContain "END with spaces"
        s shouldNotContain "afterWith"
    }

    @Test
    fun `every top-level function is recovered`() {
        val names = parsed.file.declarations.map { it.name }
        for (n in listOf("nestedTemplates", "rawStrings", "trailingLambdas", "lambdaExpressionBody", "builderBody", "chars", "whenBranches", "multiDollar", "afterMultiDollar", "Holder")) {
            (n in names) shouldBe true
        }
    }

    /** Every declaration's end offset agrees with the compiler's PSI (tier 2: needs the sidecar jars in the Gradle cache). */
    @Tag("tier2")
    @Test
    fun `slices end where PSI ends them`(@TempDir home: Path) {
        val jars = SidecarJars.cachedRuntimeJars()
        assumeTrue(jars.containsKey(SidecarJars.COMPILER_JAR), "kotlin-compiler-embeddable not in the Gradle cache")
        val dir = kotlinSidecarDir(home, JdxOs.LINUX, emptyMap())
        Files.createDirectories(dir)
        for ((jarName, cached) in jars) symlinkOrCopy(dir.resolve(jarName), cached)
        fun ends(decls: List<KotlinDecl>, out: MutableMap<String, Int> = linkedMapOf()): Map<String, Int> {
            for (d in decls) {
                if (d.kind == KotlinDeclKind.FUNCTION || d.kind == KotlinDeclKind.PROPERTY) out[d.name] = d.endOffset
                ends(d.children, out)
            }
            return out
        }
        openKotlinParser(home, JdxOs.LINUX, emptyMap(), KotlinMode.PSI).use { psi ->
            val viaPsi = psi.parseKotlin(text, "HardShapes.kt").shouldBeInstanceOf<KotlinParse.Parsed>()
            val lexed = ends(parsed.file.declarations)
            val compiled = ends(viaPsi.file.declarations)
            val mismatches = compiled.filter { (name, end) -> name in lexed && lexed.getValue(name) != end }
                .map { (name, end) -> "$name: lexer ${text.substring(lexed.getValue(name) - 12, lexed.getValue(name))}| psi ${text.substring(end - 12, end)}|" }
            mismatches shouldBe emptyList()
            lexed.keys shouldBe compiled.keys
        }
    }
}

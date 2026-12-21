package dev.jdx.sources

import dev.jdx.core.model.MemberSymbolRef
import dev.jdx.core.model.typeNameFromBinaryName
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.property.Arb
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.of
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test

/**
 * Lenient decompiled slicing: a single Vineflower token JavaParser rejects
 * (`import foo.1;`, `return this.1;`) must not hide members `jdx source`
 * serves fine unparsed. Strict stays honest for paired sources; only the
 * reconstruction path uses the lenient seam.
 */
@Tag("integration")
class JavaBodiesLenientTest {

    private fun ref(
        type: String,
        name: String,
        params: List<String>? = null,
    ): MemberSymbolRef = MemberSymbolRef(
        declaringType = typeNameFromBinaryName(type),
        name = name,
        parameterTypes = params?.map { typeNameFromBinaryName(it) },
        returnType = null,
    )

    private val cleanText: String = """
        package com.example;
        import java.util.List;
        public class Foo {
            public int other() {
                return 1;
            }
            public int getVisibilityPercent() {
                return 42;
            }
        }
        """.trimIndent()

    private val badImportText: String = """
        package com.example;
        import foo.1;
        public class Foo {
            public int other() {
                return 1;
            }
            public int getVisibilityPercent() {
                return 42;
            }
        }
        """.trimIndent()

    private val badBodyText: String = """
        package com.example;
        public class Foo {
            public int get() {
                return this.1;
            }
            public int other() {
                return 1;
            }
        }
        """.trimIndent()

    @Test
    fun `strict fails on bad import but lenient finds a distant member`() {
        val root = MemorySourceRoot(mapOf("com/example/Foo.java" to badImportText))
        findJavaBodies(root, ref("com.example.Foo", "other", emptyList()))
            .shouldBeInstanceOf<JavaBodyResult.ParseError>()
        val found = findJavaBodiesLenient(root, ref("com.example.Foo", "other", emptyList()))
            .shouldBeInstanceOf<JavaBodyResult.Found>()
        found.bodies shouldHaveSize 1
        found.bodies.single().text shouldContain "return 1;"
    }

    @Test
    fun `lenient slice is verbatim original with original line numbers`() {
        val cleanRoot = MemorySourceRoot(mapOf("com/example/Foo.java" to cleanText))
        val clean = findJavaBodies(cleanRoot, ref("com.example.Foo", "getVisibilityPercent", emptyList()))
            .shouldBeInstanceOf<JavaBodyResult.Found>().bodies.single()
        val badRoot = MemorySourceRoot(mapOf("com/example/Foo.java" to badImportText))
        val repaired = findJavaBodiesLenient(badRoot, ref("com.example.Foo", "getVisibilityPercent", emptyList()))
            .shouldBeInstanceOf<JavaBodyResult.Found>().bodies.single()
        // Same member, same lines (the bad import blanks to spaces, preserving breaks).
        repaired.startLine shouldBe clean.startLine
        repaired.endLine shouldBe clean.endLine
        repaired.text shouldBe clean.text
        repaired.text shouldContain "return 42;"
    }

    @Test
    fun `lenient finds a member whose own body holds the bad token showing original`() {
        val root = MemorySourceRoot(mapOf("com/example/Foo.java" to badBodyText))
        findJavaBodies(root, ref("com.example.Foo", "get", emptyList()))
            .shouldBeInstanceOf<JavaBodyResult.ParseError>()
        val found = findJavaBodiesLenient(root, ref("com.example.Foo", "get", emptyList()))
            .shouldBeInstanceOf<JavaBodyResult.Found>()
        found.bodies shouldHaveSize 1
        // Ground-truth bytes, not the blanked repair copy.
        found.bodies.single().text shouldContain "this.1"
    }

    @Test
    fun `lenient finds a healthy member beside a broken one`() {
        val root = MemorySourceRoot(mapOf("com/example/Foo.java" to badBodyText))
        val found = findJavaBodiesLenient(root, ref("com.example.Foo", "other", emptyList()))
            .shouldBeInstanceOf<JavaBodyResult.Found>()
        found.bodies shouldHaveSize 1
        found.bodies.single().text shouldContain "return 1;"
    }

    @Test
    fun `lenient never invents a member from a truncated file`() {
        val truncated = "package com.example; public class Cut { public int half("
        val root = MemorySourceRoot(mapOf("com/example/Cut.java" to truncated))
        findJavaBodies(root, ref("com.example.Cut", "half", listOf("int")))
            .shouldBeInstanceOf<JavaBodyResult.ParseError>()
        val lenient = findJavaBodiesLenient(root, ref("com.example.Cut", "half", listOf("int")))
        // Honest either way — ParseError or MemberNotFound — but never Found.
        (lenient is JavaBodyResult.ParseError || lenient is JavaBodyResult.MemberNotFound) shouldBe true
    }

    @Test
    fun `lenient stays a ParseError on binary garbage`() {
        val root = MemorySourceRoot(mapOf("com/example/Foo.java" to "\u0000\u0001\u0002 binary garbage"))
        findJavaBodiesLenient(root, ref("com.example.Foo", "other", emptyList()))
            .shouldBeInstanceOf<JavaBodyResult.ParseError>()
    }

    @Test
    fun `lenient is deterministic`() {
        val root = MemorySourceRoot(mapOf("com/example/Foo.java" to badImportText))
        val first = findJavaBodiesLenient(root, ref("com.example.Foo", "other", emptyList()))
        first shouldBe findJavaBodiesLenient(root, ref("com.example.Foo", "other", emptyList()))
    }

    @Test
    fun `injected bad imports still slice via lenient over generated members`() = runBlocking<Unit> {
        val names = listOf("alpha", "beta", "gamma", "getVisibilityPercent")
        checkAll(100, Arb.of(names)) { name ->
            val text = "package com.example;\nimport foo.1;\npublic class Foo {\n" +
                " public int $name() { return 1; }\n public int other() { return 2; }\n}\n"
            val root = MemorySourceRoot(mapOf("com/example/Foo.java" to text))
            val found = findJavaBodiesLenient(root, ref("com.example.Foo", name, emptyList()))
                .shouldBeInstanceOf<JavaBodyResult.Found>()
            found.bodies shouldHaveSize 1
            found.bodies.single().text shouldContain "return 1;"
        }
    }

    // Issue #335: Vineflower's `Player` has `import ...Player.1;` *and*
    // `return new 1(this);`. Blanking `new 1(this)` token by token only moves
    // the error along the line until the repair budget runs out.
    private val playerShapedText: String = """
        package com.example;
        import com.example.Player.1;
        import com.example.Player.2;
        public class Player {
            public Object menu() {
                return new 1(this);
            }
            public Object other() {
                return new 2(this, Player.1.class);
            }
            public void giveExperiencePoints(int points) {
                this.points += points;
            }
        }
        """.trimIndent()

    @Test
    fun `lenient slices a member in a file with synthetic imports and new N(this)`() {
        val root = MemorySourceRoot(mapOf("com/example/Player.java" to playerShapedText))
        findJavaBodies(root, ref("com.example.Player", "giveExperiencePoints", listOf("int")))
            .shouldBeInstanceOf<JavaBodyResult.ParseError>()
        val found = findJavaBodiesLenient(root, ref("com.example.Player", "giveExperiencePoints", listOf("int")))
            .shouldBeInstanceOf<JavaBodyResult.Found>()
        found.bodies.single().text shouldContain "this.points += points;"
        // The member holding the synthetic name shows original bytes.
        findJavaBodiesLenient(root, ref("com.example.Player", "menu", emptyList()))
            .shouldBeInstanceOf<JavaBodyResult.Found>().bodies.single().text shouldContain "new 1(this)"
    }

    @Test
    fun `lenient survives more synthetic names than the per-token repair budget`() = runBlocking<Unit> {
        checkAll(30, Arb.int(MAX_PARSE_REPAIRS + 1..MAX_PARSE_REPAIRS * 4)) { count ->
            val text = buildString {
                append("package com.example;\n")
                for (i in 1..count) append("import com.example.Foo.$i;\n")
                append("public class Foo {\n")
                for (i in 1..count) append(" public Object m$i() { return new $i(this); }\n")
                append(" public int target() { return 7; }\n}\n")
            }
            val root = MemorySourceRoot(mapOf("com/example/Foo.java" to text))
            findJavaBodiesLenient(root, ref("com.example.Foo", "target", emptyList()))
                .shouldBeInstanceOf<JavaBodyResult.Found>().bodies.single().text shouldContain "return 7;"
        }
    }

    @Test
    fun `synthetic rename preserves length and line structure and never touches real numbers`() {
        val text = "double d = 1.5 + 0x1F + 2e3 + .5f + v2 + a[1];\nFoo.1 x = new 12(this);\nthis.3;\n"
        val renamed = renameSyntheticClassNames(text)
        renamed.length shouldBe text.length
        renamed.split('\n').map { it.length } shouldBe text.split('\n').map { it.length }
        renamed shouldContain "1.5 + 0x1F + 2e3 + .5f + v2 + a[1]"
        renamed shouldContain "Foo.\$ x = new \$\$(this);"
        renamed shouldContain "this.\$;"
        renamed shouldNotContain "Foo.1"
    }

    @Test
    fun `a failed repair reports the error that remained, not the first`() {
        // The synthetic import repairs fine; the run of stray `%` tokens
        // outlasts the per-token budget and is what stays broken.
        val text = "package com.example;\nimport foo.1;\npublic class Cut { " +
            "% ".repeat(MAX_PARSE_REPAIRS * 2) + "}\n"
        val error = parseJavaUnitLenient("com/example/Cut.java", text)
            .shouldBeInstanceOf<JavaUnit.ParseError>()
        error.message shouldNotContain "\".1\""
        error.message shouldContain "\"%\""
        error.message shouldContain "(after $MAX_PARSE_REPAIRS token repairs)"
    }
}

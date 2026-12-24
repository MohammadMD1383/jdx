package dev.jdx.sources

import dev.jdx.core.model.MemberSymbolRef
import dev.jdx.core.model.typeNameFromBinaryName
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.property.Arb
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.of
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test

/**
 * Members of decompiled Java that does not parse as a whole (issue #373). The broken lines are
 * what Vineflower writes for kotlinx-coroutines 1.10.2 and kotlin-stdlib 2.0.0.
 */
class JavaSkeletonTest {

    /** Statements the Java parser rejects. */
    private val brokenStatements = listOf(
        "var10000 = new JobCancellationException;",
        "var10000./* \$VF: Unable to resugar constructor */<init>(var10002, this);",
        "1 var10003 = 1.INSTANCE;",
        "if (completion instanceof 1) { continuation = (1)completion; }",
        "x = new pkg.FlowKt.asFlow..inlined.unsafeFlow.1(result);",
        "Object default = var4;",
        "int int = var10000;",
        "_ = var13;",
    )

    private fun find(text: String, name: String, vararg params: String): String {
        val ref = MemberSymbolRef(typeNameFromBinaryName("p.Foo"), name, params.map { typeNameFromBinaryName(it) }, null)
        return findJavaBodiesLenient(MemorySourceRoot(mapOf("p/Foo.java" to text)), ref)
            .shouldBeInstanceOf<JavaBodyResult.Found>().bodies.single().text
    }

    private fun membersOf(unit: JavaUnit.Unit) = unit.compilationUnit.types.flatMap { type ->
        type.members.map { it.javaClass.simpleName to it.range.get() }
    }

    @Test
    fun `any number of broken bodies leaves every member in reach`() = runBlocking<Unit> {
        checkAll(200, Arb.list(Arb.of(brokenStatements), 1..30)) { broken ->
            val methods = broken.mapIndexed { i, line -> "   void m$i(int a) {\n      $line\n   }" }
            val text = "package p;\n\nimport p.Foo.asFlow..inlined.x.1;\n\npublic class Foo {\n" +
                methods.joinToString("\n\n") + "\n\n   int target() {\n      return 7;\n   }\n}\n"
            val unit = parseJavaDeclarations("p/Foo.java", text).shouldNotBeNull()
            val shown = unit.compilationUnit.types.single().members.map { member ->
                member.range.get().let { unit.lines.subList(it.begin.line - 1, it.end.line).joinToString("\n") }
            }
            shown shouldBe methods + "   int target() {\n      return 7;\n   }"
        }
    }

    @Test
    fun `a member is found past the repairs that fix single tokens`() {
        val broken = brokenStatements.joinToString("\n") { "      $it" }
        val text = "package p;\npublic class Foo {\n   void bad() {\n$broken\n   }\n   int target() { return 7; }\n}\n"
        find(text, "target") shouldBe "   int target() { return 7; }"
        find(text, "bad") shouldBe "   void bad() {\n$broken\n   }"
    }

    @Test
    fun `names that are Java keywords are found by their own name`() {
        val text = """
            package p;
            public class Foo {
               private final Function1<K, V> default;
               private final Object final = UNINITIALIZED;
               public static final <T> Flow<T> catch(@NotNull Flow<? extends T> self, char char) { return 1; }
               private static final void assert(boolean value) { return 2; }
               private static final void assert(boolean value, Function0<? extends Object> lazy) { return 3; }
            }
        """.trimIndent()
        val unit = parseJavaDeclarations("p/Foo.java", text).shouldNotBeNull()
        val foo = unit.compilationUnit.types.single()
        foo.fields.map { it.variables.single().nameAsString } shouldBe listOf("default", "final")
        foo.methods.map { it.nameAsString } shouldBe listOf("catch", "assert", "assert")
        find(text, "assert", "boolean", "kotlin.jvm.functions.Function0").trim().endsWith("{ return 3; }") shouldBe true
    }

    @Test
    fun `unusual types in a declaration do not stop the others`() {
        for (declaration in listOf(
            "Foo(1<? super T> self) { }",
            "Foo(2 self) { }",
            "Object f(p.Foo.catch..inlined.unsafeFlow.12 self) { }",
            "static <C extends Object[] & R, R> R ifEmpty(C self) { }",
            "static final double LN2 = Math.log(2.0) + 1.5e-3 + .5f;",
            "Object f = new 1(this);",
        )) {
            withClue(declaration) {
                val text = "package p;\nclass Foo {\n   $declaration\n   int bad() { new Foo; }\n   int target() { return 7; }\n}\n"
                find(text, "target") shouldBe "   int target() { return 7; }"
            }
        }
    }

    @Test
    fun `text that parses keeps its members at their places`() {
        val text = """
            package p;
            import java.util.List;
            @Metadata(mv = {2, 1, 0}, d1 = {"} class X {", "\""})
            public class Foo<T extends Object & Comparable<T>> {
               // a comment with { and "
               private static final char QUOTE = '"', BRACE = '{';
               private final Runnable r = new Runnable() { public void run() { class Local { } } };
               private int[] a = {1, 2}, b[] = {{3}};
               static { System.out.println("}"); }
               @SuppressWarnings({"unchecked"}) public Foo(List<? extends T> l) { super(); }
               public Class<?> type() { return Foo.class; }
               enum Color { RED { int x() { return 1; } }, GREEN(2); int x() { return 0; } }
               record Point(int x, int y) { Point { } }
               interface Shape { default int area() { return (int) 1.5; } }
               @interface Mark { String[] value() default {"a"}; }
               String block() { return ${"\"\"\""}
                  } " {
                  ${"\"\"\""}; }
            }
        """.trimIndent()
        val full = parseJavaUnit("p/Foo.java", text).shouldBeInstanceOf<JavaUnit.Unit>()
        val declarations = parseJavaDeclarations("p/Foo.java", text).shouldNotBeNull()
        membersOf(declarations) shouldBe membersOf(full)
        declarations.lines shouldBe full.lines
    }

    @Test
    fun `text whose brackets or quotes do not pair up has no skeleton`() {
        for (text in listOf("class A {", "class A { } }", "class A { void m( { }", "class A { /* }", "class A { String s = \"}; }")) {
            withClue(text) { javaSkeleton(text) shouldBe null }
        }
    }

    @Test
    fun `any text keeps its length and line breaks, and nothing throws`() = runBlocking<Unit> {
        val pieces = Arb.of("{", "}", "(", ")", ";", "class A", "=", "1", ".", "..", "\"", "'", "//", "/*", "*/", "\n", "\r\n", " catch", "[]", "&", "a")
        checkAll(2_000, Arb.list(pieces, 0..25), Arb.string(0, 10)) { parts, tail ->
            val text = parts.joinToString("") + tail
            val skeleton = javaSkeleton(text)?.text ?: return@checkAll
            skeleton.length shouldBe text.length
            skeleton.indices.filter { skeleton[it] in "\r\n" } shouldBe text.indices.filter { text[it] in "\r\n" }
        }
    }
}

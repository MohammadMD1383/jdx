package dev.jdx.sources

import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.random.Random
import org.junit.jupiter.api.Test

/** [scanScala] on the parts of Scala's syntax that decide where a declaration ends (issue #351). */
class ScalaScannerTest {

    private fun scan(text: String): List<ScalaDecl> = scanScala(text).shouldBeInstanceOf<ScalaScan.Scanned>().declarations

    /** `owner#name/parameters start-end` for every member. */
    private fun members(text: String): List<String> = scan(text)
        .filter { it.kind == ScalaDeclKind.DEF || it.kind == ScalaDeclKind.VAL }
        .map { "${it.owner}#${it.names.joinToString(",")}/${it.parameterCount} ${it.startLine}-${it.endLine}" }

    @Test
    fun `a line break ends a statement only where scala says so`() {
        members(
            """
            package a.b
            object O {
              def chained = List(1)
                .map(_ + 1)
              def operator = 1 +
                2
              def block =
                { 1 }
              def branches(x: Int) = if (x > 0) 1
                else 2
              val last = 3
            }
            """.trimIndent(),
        ) shouldBe listOf("a/b/O$#chained/0 3-4", "a/b/O$#operator/0 5-6", "a/b/O$#block/0 7-8", "a/b/O$#branches/1 9-10", "a/b/O$#last/0 11-11")
    }

    @Test
    fun `strings comments and characters hide their delimiters`() {
        members(
            "class C {\n  def a = \"}\" + '}' + '\\'' + s\"${'$'}{ \"}\" + f(1) } }\"\n" +
                "  def b = \"\"\"}\n}\"\"\"\" /* } /* } */ */ // }\n  def c = 'sym\n}\n",
        ) shouldBe listOf("C#<init>/0 1-1", "C#a/0 2-2", "C#b/0 3-4", "C#c/0 5-5")
    }

    @Test
    fun `names owners and parameter counts are the class file's`() {
        members(
            """
            package a
            class Outer[T: Show](val x: Int, y: String)(implicit z: Z) { self: Other =>
              def ::(b: T): Int = 1
              object In { def this_is(a: Int => Int, b: (Int, Int)): Int = 2 }
              class `odd name` { val p, q = 1; def foo_+ = 3 }
              def this() = this(1, "")(null)
            }
            package object util { def f[A <% Ordered[A]](a: A) = a }
            """.trimIndent(),
        ) shouldBe listOf(
            "a/Outer#<init>/4 2-2", "a/Outer#\$colon\$colon/1 3-3", "a/Outer\$In$#this_is/2 4-4",
            "a/Outer\$odd\$u0020name#<init>/0 5-5", "a/Outer\$odd\$u0020name#p,q/0 5-5", "a/Outer\$odd\$u0020name#foo_\$plus/0 5-5",
            "a/Outer#<init>/1 6-6", "a/util/package$#f/2 8-8",
        )
    }

    @Test
    fun `annotations and scaladoc belong to the declaration after them`() {
        val found = scan("class C {\n  /** Says hi. */\n  @deprecated(\"x\", \"1\") @inline\n  final def hi = 1\n}").single { "hi" in it.names }
        found.doc shouldBe " Says hi. "
        found.docLines shouldBe 2..2
        found.endLine shouldBe 4
    }

    @Test
    fun `unusual prefixes and self types do not split a declaration`() {
        members(
            """
            trait T {
              self: Other.type =>
              @(deprecated @getter)("x", "1")
              private[a]
              def a = 1
            }
            """.trimIndent(),
        ) shouldBe listOf("T#<init>/0 1-1", "T#a/0 3-5")
    }

    @Test
    fun `what cannot be read is refused by name`() {
        for ((text, reason) in listOf(
            "class C { def a = <b>}</b> }" to "XML literal at line 1",
            "class C {\n  def a = 1" to "unclosed '{' at line 2",
            "class C ]" to "unmatched ']' at line 1",
            "class C { val s = \"\n }" to "unterminated string at line 1",
        )) scanScala(text) shouldBe ScalaScan.Refused(reason)
    }

    @Test
    fun `braceless bodies are doubted, never cut short`() {
        val found = scan("object O {\n  def a =\n    one()\n    two()\n  def b = 1\n}")
        (found.single { "a" in it.names }.doubt != null) shouldBe true
        found.single { "b" in it.names }.doubt shouldBe null
    }

    @Test
    fun `a file cut off anywhere never throws`() {
        val whole = "package a.b\n@(x @y)(1) private[a] class C[T: S] @Inject() private[a] (@z val x: Int) extends D { self => val (p, q) = 1; def +(a: Int)(implicit b: B) = a }"
        for (length in 0..whole.length) {
            // Closed again, or the lexer would refuse most cuts before the headers are read.
            val open = ArrayDeque<Char>()
            for (char in whole.take(length)) {
                if (char in "([{") open.addLast(char) else if (char in ")]}") open.removeLast()
            }
            val text = whole.take(length) + open.asReversed().joinToString("") { mapOf('(' to ")", '[' to "]", '{' to "}").getValue(it) }
            withClue(text) { scanScala(text) }
        }
        scanScala("class C @").shouldBeInstanceOf<ScalaScan.Scanned>()
    }

    @Test
    fun `random damage never throws`() {
        val original = "package a\n/** D. */\nclass C[T: S](val x: Int) { def f(a: Int) = s\"${'$'}{a}\" + '}' ; val (p, q) = (1, 2) }\n"
        val random = Random(351)
        val alphabet = "{}()[]\"'`/*\\\$<>=:;,.@ \n#xdefclass1"
        repeat(20_000) { round ->
            val text = StringBuilder(original)
            repeat(1 + round % 5) {
                val at = random.nextInt(text.length)
                if (random.nextBoolean()) text.setCharAt(at, alphabet[random.nextInt(alphabet.length)]) else text.deleteCharAt(at)
            }
            withClue(text) { scanScala(text.toString()) }
        }
    }
}

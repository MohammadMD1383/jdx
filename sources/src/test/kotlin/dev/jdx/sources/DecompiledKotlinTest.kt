package dev.jdx.sources

import dev.jdx.core.model.Origin
import dev.jdx.core.model.typeNameFromBinaryName
import dev.jdx.sources.DecompiledMember.Function
import dev.jdx.sources.DecompiledMember.Property
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test

/** Members out of Kotlin text as Vineflower 1.12.0 writes it (issue #358): right, or none. */
class DecompiledKotlinTest {

    // Shapes copied from its output for kotlin-stdlib, invalid Kotlin included.
    private val regex = """
        |package kotlin.text
        |
        |import java.util.regex.Pattern
        |
        |@SourceDebugExtension(["SMAP\nRegex.kt {\n"])
        |public class Regex @PublishedApi  internal constructor(nativePattern: Pattern) : Serializable {
        |   @JvmStatic
        |   public Companion Companion = Companion(null);
        |   private final val nativePattern: Pattern
        |
        |   init {
        |      this.nativePattern = nativePattern
        |   }
        |
        |   public constructor(pattern: String)  {
        |      val var10001: Pattern = Pattern.compile(pattern)
        |      this(var10001)
        |   }
        |
        |   public final val pattern: String
        |      public final get() {
        |         val var10000: java.lang.String = this.nativePattern.pattern()
        |         return var10000
        |      }
        |
        |
        |   public infix fun matches(input: CharSequence): Boolean {
        |      val local: Int = (int)`${'$'}this${'$'}range`.start()
        |      return this.nativePattern.matcher(input).matches()
        |   }
        |
        |   public fun find(input: CharSequence, startIndex: Int = 0): MatchResult? {
        |      return null
        |   }
        |
        |   public fun at(d: Date) {
        |   }
        |
        |   public fun at(d: java.sql.Date) {
        |   }
        |}
    """.trimMargin()

    private fun function(name: String, vararg params: String, getter: String? = null) =
        Function(name, listOf(params.map(::typeNameFromBinaryName)), getter = getter)

    private fun find(member: DecompiledMember, text: String = regex, binary: String = "kotlin.text.Regex") =
        findDecompiledKotlin(text, "kotlin/text/Regex.kt", binary, member)

    @Test
    fun `a function is found whole and alone`() {
        val body = find(function("matches", "java.lang.CharSequence")).shouldNotBeNull()
        body.text shouldContain "matcher(input).matches()"
        body.text shouldNotContain "fun find"
        body.text.lines().first() shouldBe "   public infix fun matches(input: CharSequence): Boolean {"
        body.text.lines().last() shouldBe "   }"
        body.origin shouldBe Origin.DECOMPILED_VINEFLOWER
        body.file shouldBe "kotlin/text/Regex.kt"
    }

    @Test
    fun `a getter is its property when the text has the getter`() {
        val getter = find(function("getPattern", getter = "getPattern")).shouldNotBeNull()
        getter.text shouldContain "nativePattern.pattern()"
        getter.text shouldNotContain "fun matches"
        find(function("getNativePattern", getter = "getNativePattern")) shouldBe null
        find(Property("nativePattern")).shouldNotBeNull().text.trim() shouldBe "private final val nativePattern: Pattern"
    }

    @Test
    fun `anything uncertain is not found`() {
        find(function("matches", "java.lang.String")) shouldBe null
        find(function("find", "java.lang.CharSequence")) shouldBe null // the default does not stand in
        find(function("at", "java.util.Date")) shouldBe null // two namesakes
        find(function("missing")) shouldBe null
        find(Property("local")) shouldBe null
        find(Property("Companion")) shouldBe null
        find(function("matches", "java.lang.CharSequence"), binary = "kotlin.text.Other") shouldBe null
        find(function("matches", "java.lang.CharSequence"), text = regex.dropLast(1)) shouldBe null
    }

    @Test
    fun `an impl method of a value class is not the method it implements`() {
        // From `UByteArray`: `containsAll-impl` is written as `containsAll`, its array hidden.
        val text = """
            |package kotlin
            |
            |public class UByteArray {
            |   @JvmStatic
            |   public open fun containsAll(elements: Collection<UByte>): Boolean {
            |      return arg0.length == 0
            |   }
            |
            |   override fun containsAll(elements: MutableCollection<*>): Boolean {
            |      containsAll_impl(this.storage, elements)
            |   }
            |}
        """.trimMargin()
        find(function("containsAll", "java.util.Collection"), text, "kotlin.UByteArray") shouldBe null
        val both = function("containsAll", "java.util.Collection").copy(overloads = 2)
        find(both, text, "kotlin.UByteArray").shouldNotBeNull()
    }

    @Test
    fun `facades and nested classes have their own shapes`() {
        val facade = "package a\n\npublic fun String.trim(n: Int): String {\n   val inner: Int = 1\n   return this\n}\n"
        find(function("trim", "java.lang.String", "int"), facade, "a.TextKt").shouldNotBeNull().text shouldContain "return this"
        find(Property("inner"), facade, "a.TextKt") shouldBe null
        val nested = "package a\n\npublic class `Outer${'$'}Inner` {\n   fun go() {\n   }\n}\n"
        find(function("go"), nested, "a.Outer${'$'}Inner").shouldNotBeNull()
        find(function("go"), nested, "a.Outer") shouldBe null
    }

    @Test
    fun `the package line tells the languages apart`() {
        isDecompiledKotlin(regex) shouldBe true
        isDecompiledKotlin("package a;\n\npublic class B {\n}\n") shouldBe false
        isDecompiledKotlin("// comment\nimport a.B\n") shouldBe true
        isDecompiledKotlin("public class B {\n}\n") shouldBe false
    }
}

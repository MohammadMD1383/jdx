package dev.jdx.core.model

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.property.Arb
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.map
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test

/** [ScalaNames] and the two Scala shapes [typeNameFromBinaryName] keeps whole (issue #30). */
class ScalaNamesTest {

    @Test
    fun `symbolic names encode to the words the compiler writes`() {
        ScalaNames.encode("::") shouldBe "\$colon\$colon"
        ScalaNames.encode("+") shouldBe "\$plus"
        ScalaNames.encode("x_=") shouldBe "x_\$eq"
        ScalaNames.encode("a name") shouldBe "a\$u0020name"
        ScalaNames.encode("plain") shouldBe "plain"
    }

    @Test
    fun `every operator character has its own word`() {
        "~=<>!#%^&|*/+-:\\?@".map { ScalaNames.encode(it.toString()) } shouldBe listOf(
            "\$tilde", "\$eq", "\$less", "\$greater", "\$bang", "\$hash", "\$percent", "\$up", "\$amp", "\$bar",
            "\$times", "\$div", "\$plus", "\$minus", "\$colon", "\$bslash", "\$qmark", "\$at",
        )
    }

    @Test
    fun `decoding leaves an unknown dollar alone`() {
        ScalaNames.decode("copy\$default\$1") shouldBe "copy\$default\$1"
        ScalaNames.decode("trailing\$") shouldBe "trailing\$"
        ScalaNames.decode("\$u00") shouldBe "\$u00"
        ScalaNames.decode("\$u00zz") shouldBe "\$u00zz"
        ScalaNames.decode("a\$u0020name") shouldBe "a name"
        ScalaNames.decode("\$colon\$colon") shouldBe "::"
    }

    @Test
    fun `decode undoes encode`() = runBlocking<Unit> {
        val pieces = Arb.element("a", "Foo", "x1", "+", "::", "=", "<", " ", "-", "_", "λ")
        checkAll(Arb.list(pieces, 1..6).map { it.joinToString("") }) { name ->
            ScalaNames.decode(ScalaNames.encode(name)) shouldBe name
        }
    }

    @Test
    fun `only operator characters make a name symbolic`() {
        ScalaNames.isSymbolic("::") shouldBe true
        ScalaNames.isSymbolic("x_=") shouldBe false
        ScalaNames.isSymbolic("") shouldBe false
    }

    @Test
    fun `an object class keeps its trailing dollar on the last segment`() {
        segments("a.b.Foo\$") shouldBe listOf("Foo\$")
        segments("a.b.Outer\$Inner\$") shouldBe listOf("Outer", "Inner\$")
        typeNameFromBinaryName("a.b.Outer\$Inner\$").simpleName shouldBe "Inner\$"
    }

    @Test
    fun `a leading operator name is one segment`() {
        segments("a.\$colon\$colon") shouldBe listOf("\$colon\$colon")
        segments("\$plus\$") shouldBe listOf("\$plus\$")
        segments("a.\$colon\$colon\$Inner") shouldBe listOf("\$colon\$colon", "Inner")
    }

    @Test
    fun `an object keeps its dollar before an anonymous or symbolic class`() {
        segments("a.Foo\$\$anon\$1") shouldBe listOf("Foo\$", "anon", "1")
        segments("a.Foo\$\$anon\$1\$\$anon\$2") shouldBe listOf("Foo\$", "anon", "1\$", "anon", "2")
        segments("a.Foo\$\$anonfun\$go\$1") shouldBe listOf("Foo\$", "anonfun", "go", "1")
        segments("a.package\$\$colon\$plus\$") shouldBe listOf("package\$", "colon", "plus\$")
    }

    @Test
    fun `a double dollar scalac does not write stays unnameable`() {
        for (name in listOf("p.Host\$go\$\$inlined\$map\$1", "java.lang.Exception\$JB\$\$Assertion", "a.Foo\$\$\$anon\$1", "a.\$\$anon\$1")) {
            shouldThrow<IllegalArgumentException> { typeNameFromBinaryName(name) }
        }
    }

    @Test
    fun `binary names survive the split`() {
        for (name in listOf("a.Foo\$", "a.Outer\$Inner\$", "\$colon\$colon", "a.\$less\$colon\$less\$", "a.Map\$Entry", "x.A_\$plus", "a.Foo\$\$anon\$1", "a.O\$\$less\$colon\$less\$")) {
            typeNameFromBinaryName(name).binaryName shouldBe name
        }
    }

    private fun segments(binary: String): List<String> =
        (typeNameFromBinaryName(binary) as TypeName.ClassType).nestedNames
}

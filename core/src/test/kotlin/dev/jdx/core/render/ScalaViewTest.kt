package dev.jdx.core.render

import dev.jdx.core.model.Access
import dev.jdx.core.model.AccessFlag
import dev.jdx.core.model.ClassInfo
import dev.jdx.core.model.JvmDescriptor
import dev.jdx.core.model.KotlinMethodView
import dev.jdx.core.model.KotlinPropertyView
import dev.jdx.core.model.MemberSymbolRef
import dev.jdx.core.model.MethodInfo
import dev.jdx.core.model.TypeKind
import dev.jdx.core.model.TypeName
import dev.jdx.core.model.kotlinViewKey
import dev.jdx.core.ref.SymbolRefParseResult
import dev.jdx.core.ref.SymbolRefParser
import dev.jdx.core.resolve.MemberResolver
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test

/** How `core` renders the Scala views `index` attaches (issue #30). */
class ScalaViewTest {

    private val type = TypeName.ClassType("a", listOf("Repo"))
    private val plus = method("\$plus", "(I)I")
    private val size = method("size", "()I")

    private val repo = ClassInfo(
        name = type,
        kind = TypeKind.INTERFACE,
        access = Access.of(AccessFlag.PUBLIC),
        methods = listOf(plus, size),
        isScala = true,
        scalaDeclaration = "trait Repo[+A]",
        kotlinMethodViews = mapOf(
            kotlinViewKey("\$plus", "(I)I") to KotlinMethodView("+", declaration = "def +(n: Int): Int"),
        ),
        kotlinProperties = mapOf(
            "size" to KotlinPropertyView("size", isVar = false, displayType = "Int", declaration = "val size: Int", isAccessorNamed = true),
        ),
        kotlinHiddenMethods = setOf(kotlinViewKey("size", "()I")),
    )

    @Test
    fun `a listing prints the scala text and keeps jvm refs`() {
        val listing = buildMemberListing(repo, MemberResolver.resolve(repo, { null }), emptyList())
        val text = listing.renderText()
        text shouldContain "  method def +(n: Int): Int"
        text shouldContain "  property val size: Int"
        val refs = listing.groups.flatMap { it.rows }.map { it.canonicalRef }.toSet()
        refs shouldBe setOf("a.Repo#\$plus(int)", "a.Repo#size()")
        // Every printed ref parses back to a member of this type.
        for (ref in refs) (SymbolRefParser.parse(ref) as SymbolRefParseResult.Ok).ref.let { (it as MemberSymbolRef).declaringType shouldBe type }
    }

    @Test
    fun `a symbolic name parses to its class file spelling`() {
        for ((typed, stored) in listOf("a.Repo#+" to "\$plus", "a.Repo#::" to "\$colon\$colon", "a.Repo#<=" to "\$less\$eq", "a.Repo#*(int)" to "\$times")) {
            val ref = (SymbolRefParser.parse(typed) as SymbolRefParseResult.Ok).ref as MemberSymbolRef
            ref.name shouldBe stored
        }
    }

    @Test
    fun `a constructor view replaces the constructor line`() {
        val view = KotlinMethodView("<init>", declaration = "def this(label: java.lang.String)")
        SignatureLines.methodLine(method("<init>", "(Ljava/lang/String;)V"), declaringSimpleName = "Repo", kotlinView = view) shouldBe
            "def this(label: java.lang.String)"
    }

    @Test
    fun `the class card carries the declaration in text and json`() {
        val card = buildClassCard(repo, emptyList())
        card.renderText() shouldContain "\n  scala: trait Repo[+A]\n"
        card.toJson("show") shouldContain "\"scala\":true,\"scalaDeclaration\":\"trait Repo[+A]\""
    }

    @Test
    fun `a scala class without a signature still says it is scala`() {
        val card = buildClassCard(repo.copy(scalaDeclaration = null), emptyList())
        card.renderText() shouldContain "\n  scala\n"
        card.toJson("show") shouldNotContain "scalaDeclaration"
    }

    private fun method(name: String, descriptor: String) = MethodInfo(
        name = name,
        descriptor = JvmDescriptor.parse(descriptor) as JvmDescriptor.Method,
        access = Access.of(AccessFlag.PUBLIC),
    )
}

package dev.jdx.core.diff

import dev.jdx.core.model.Access
import dev.jdx.core.model.AccessFlag
import dev.jdx.core.model.AnnotationInfo
import dev.jdx.core.model.AnnotationValue
import dev.jdx.core.model.ClassInfo
import dev.jdx.core.model.FieldInfo
import dev.jdx.core.model.JvmDescriptor
import dev.jdx.core.model.JvmPrimitive
import dev.jdx.core.model.MethodInfo
import dev.jdx.core.model.ReferenceEdge
import dev.jdx.core.model.ReferenceKind
import dev.jdx.core.model.TypeKind
import dev.jdx.core.model.TypeName
import dev.jdx.core.model.typeNameFromBinaryName
import dev.jdx.core.render.buildDiffReport
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.property.Arb
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.list
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test

/**
 * `jdx diff --used-by` (issue #338): findings are matched against a consumer's
 * bytecode on JVM identity, through inheritance and mixins, never on bare names.
 */
class ConsumerUsesTest {

    private val int = TypeName.PrimitiveType(JvmPrimitive.INT)
    private val void = TypeName.PrimitiveType(JvmPrimitive.VOID)
    private val public = Access(AccessFlag.PUBLIC.mask)

    private fun type(binary: String) = typeNameFromBinaryName(binary) as TypeName.ClassType

    private fun method(name: String, vararg parameters: TypeName, annotations: List<AnnotationInfo> = emptyList()) =
        MethodInfo(name, JvmDescriptor.Method(parameters.toList(), void), public, annotations = annotations)

    private fun cls(
        binary: String,
        superclass: String? = "java.lang.Object",
        methods: List<MethodInfo> = emptyList(),
        fields: List<FieldInfo> = emptyList(),
        annotations: List<AnnotationInfo> = emptyList(),
    ) = ClassInfo(
        name = type(binary),
        kind = TypeKind.CLASS,
        access = public,
        superclass = superclass?.let(::type),
        methods = methods,
        fields = fields,
        annotations = annotations,
        sourceFileName = binary.substringAfterLast('.') + ".java",
    )

    private fun call(fromClass: String, owner: String, name: String, descriptor: String, line: Int = 7) =
        ReferenceEdge(fromClass, "run", "()V", owner, name, descriptor, ReferenceKind.METHOD_CALL, line, "Mod.java")

    // Baseline: Entity#is(int) and ItemStack#is(int) both change; Player extends Entity.
    private val oldClasses = listOf(
        cls("mc.Entity", methods = listOf(method("is", int), method("tick"))),
        cls("mc.Player", superclass = "mc.Entity", methods = listOf(method("giveExperiencePoints", int))),
        cls("mc.ItemStack", methods = listOf(method("is", int))),
        cls("mc.Gone"),
    )
    private val newClasses = listOf(
        cls("mc.Entity", methods = listOf(method("tick"))),
        cls("mc.Player", superclass = "mc.Entity"),
        cls("mc.ItemStack"),
    )
    private val old = ApiSnapshot.of("old.jar", oldClasses)
    private val diff = ApiDiffer.diff(old, ApiSnapshot.of("new.jar", newClasses))

    private fun finding(ref: String) = diff.findings.single { it.ref == ref }

    @Test
    fun `member findings carry their member key`() {
        finding("mc.Entity#is(int)").member shouldBe ApiMethodKey("is", listOf(int))
        finding("mc.Gone").member shouldBe null
    }

    @Test
    fun `a call through a subclass matches, a same-name call on an unrelated type does not`() {
        val uses = ConsumerUses(listOf(call("mod.Foo", "mc.Player", "is", "(I)Z")), emptyList(), old)
        uses.sitesFor(finding("mc.Entity#is(int)")) shouldBe
            listOf(UseSite("mod.Foo#run()", "call", "Mod.java", 7))
        uses.sitesFor(finding("mc.ItemStack#is(int)")).shouldBeEmpty()
    }

    @Test
    fun `a different parameter list is a different member`() {
        val uses = ConsumerUses(listOf(call("mod.Foo", "mc.Entity", "is", "(J)Z")), emptyList(), old)
        uses.sitesFor(finding("mc.Entity#is(int)")).shouldBeEmpty()
    }

    @Test
    fun `a consumer override and a type mention both count`() {
        val consumer = cls("mod.MyPlayer", superclass = "mc.Player", methods = listOf(method("is", int)))
        val uses = ConsumerUses(emptyList(), listOf(consumer), old)
        uses.sitesFor(finding("mc.Entity#is(int)")).map { it.kind } shouldBe listOf("override")
        val refs = ConsumerUses(
            listOf(ReferenceEdge("mod.Foo", "run", "()V", "mc.Gone", null, null, ReferenceKind.TYPE_REFERENCE)),
            listOf(cls("mod.Sub", superclass = "mc.Gone")),
            old,
        )
        refs.sitesFor(finding("mc.Gone")).map { it.from to it.kind } shouldBe
            listOf("mod.Foo#run()" to "ref", "mod.Sub" to "extends")
    }

    @Test
    fun `mixins match by target, injector selector, at target and shadow`() {
        val mixin = AnnotationInfo(
            type("org.spongepowered.asm.mixin.Mixin"),
            elements = mapOf("value" to AnnotationValue.Arr(listOf(AnnotationValue.Scalar("mc.Player.class")))),
        )
        val inject = AnnotationInfo(
            type("org.spongepowered.asm.mixin.injection.Inject"),
            elements = mapOf(
                "method" to AnnotationValue.Arr(listOf(AnnotationValue.Scalar("\"giveExperiencePoints(I)V\""))),
                "at" to AnnotationValue.Nested(
                    type("org.spongepowered.asm.mixin.injection.At"),
                    mapOf("target" to AnnotationValue.Scalar("\"Lmc/Entity;tick()V\"")),
                ),
            ),
        )
        val consumer = cls(
            "mod.mixin.PlayerMixin",
            methods = listOf(method("onXp", int, annotations = listOf(inject)), method("is", int)),
            annotations = listOf(mixin),
        )
        val uses = ConsumerUses(emptyList(), listOf(consumer), old)
        uses.sitesFor(finding("mc.Player#giveExperiencePoints(int)")).map { it.from to it.kind } shouldBe
            listOf("mod.mixin.PlayerMixin#onXp(int)" to "mixin")
        uses.sitesFor(finding("mc.Entity#is(int)")).map { it.from to it.kind } shouldBe
            listOf("mod.mixin.PlayerMixin#is(int)" to "override")
        val tick = ApiDiffer.diff(old, ApiSnapshot.of("n", listOf(cls("mc.Entity", methods = listOf(method("is", int))))))
            .findings.single { it.ref == "mc.Entity#tick()" }
        uses.sitesFor(tick).map { it.kind } shouldBe listOf("mixin")
        uses.sitesFor(finding("mc.ItemStack#is(int)")).shouldBeEmpty()
    }

    @Test
    fun `a new abstract requirement reaches classes and lambdas that do not implement it`() {
        val abstractAccess = Access(AccessFlag.PUBLIC.mask or AccessFlag.ABSTRACT.mask)
        fun iface(vararg names: String) = cls("mc.Listener").copy(
            kind = TypeKind.INTERFACE,
            methods = names.map { MethodInfo(it, JvmDescriptor.Method(emptyList(), void), abstractAccess) },
        )
        val before = ApiSnapshot.of("old.jar", listOf(iface("on")))
        val added = ApiDiffer.diff(before, ApiSnapshot.of("new.jar", listOf(iface("on", "off"))))
            .findings.single { it.rule == CompatRule.INTERFACE_METHOD_ADDED }
        fun impl(name: String, vararg methods: String, parent: String = "java.lang.Object") =
            cls(name, superclass = parent, methods = methods.map { method(it) })
                .copy(interfaces = listOf(type("mc.Listener")))
        val uses = ConsumerUses(
            edges = emptyList(),
            classes = listOf(
                impl("mod.Broken", "on"),
                impl("mod.Base", "on", "off"),
                impl("mod.Inherits", parent = "mod.Base"),
                cls("mod.Unrelated", methods = listOf(method("on"))),
            ),
            old = before,
            lambdas = listOf(
                LambdaUse("mc.Listener", UseSite("mod.Foo#run()", "lambda", "Foo.java")),
                LambdaUse("mc.Other", UseSite("mod.Foo#other()", "lambda", "Foo.java")),
            ),
        )
        uses.sitesFor(added).map { it.from to it.kind } shouldBe listOf(
            "mod.Base#off()" to "override",
            "mod.Broken" to "implements",
            "mod.Foo#run()" to "lambda",
        )
    }

    @Test
    fun `selectors parse every mixin spelling and refuse wildcards`() {
        ConsumerUses.Selector.parse("tick") shouldBe ConsumerUses.Selector(null, "tick", null, null)
        ConsumerUses.Selector.parse("Lmc/Entity;is(I)Z") shouldBe ConsumerUses.Selector("mc.Entity", "is", "(I)", null)
        ConsumerUses.Selector.parse("Lmc/Entity;hp:F") shouldBe ConsumerUses.Selector("mc.Entity", "hp", null, "F")
        ConsumerUses.Selector.parse("tick*") shouldBe null
    }

    @Test
    fun `the report keeps only used findings and lists their sites`() {
        val uses = ConsumerUses(listOf(call("mod.Foo", "mc.Player", "is", "(I)Z")), emptyList(), old)
        val report = buildDiffReport(diff, failOn = FailOn.BREAKING, uses = uses, usedBy = listOf("build/classes"))
        report.findings.map { it.ref } shouldBe listOf("mc.Entity#is(int)")
        report.outOfScope shouldBe diff.findings.size - 1
        val text = report.renderText()
        text shouldContain "  used by mod.Foo#run() (call)  Mod.java:7"
        text shouldContain "outside --used-by build/classes"
        val json = report.toJson("diff")
        json shouldContain "\"usedBy\":[{\"from\":\"mod.Foo#run()\",\"kind\":\"call\",\"location\":\"Mod.java:7\"}]"
        json shouldContain "\"usedBy\":[\"build/classes\"]"
    }

    @Test
    fun `edges on types outside the baseline never change the answer`() = runBlocking<Unit> {
        val base = listOf(call("mod.Foo", "mc.Player", "is", "(I)Z"))
        val noise = Arb.element(
            call("mod.Bar", "other.Thing", "is", "(I)Z"),
            call("mod.Bar", "other.Thing", "giveExperiencePoints", "(I)V"),
            ReferenceEdge("mod.Bar", "x", "()V", "other.Thing", null, null, ReferenceKind.TYPE_REFERENCE),
        )
        val expected = diff.findings.associateWith { ConsumerUses(base, emptyList(), old).sitesFor(it) }
        checkAll(50, Arb.list(noise, 0..5)) { extra ->
            val uses = ConsumerUses(base + extra, emptyList(), old)
            diff.findings.associateWith { uses.sitesFor(it) } shouldBe expected
        }
    }
}

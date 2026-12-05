package dev.jdx.index.service

import dev.jdx.index.service.JdxService.CallOptions
import dev.jdx.index.service.JdxService.RootsSpec
import dev.jdx.index.service.JdxService.ServiceOutcome
import dev.jdx.index.service.JdxService.UsageKindFilter
import dev.jdx.index.service.JdxService.UsageOptions
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import java.nio.file.Files
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test

/**
 * Inherited members (issue #212): a call naming a subtype that only inherits
 * the method — an interface default, a superclass method — is a call site of
 * the declaration it resolves to, and the member can be queried through the
 * subtype, the way `members` lists it.
 */
@Tag("tier2")
class InheritedMemberCallersTest {

    private val tempDir = Files.createTempDirectory("inherited-callers-test")

    private fun caseRoots(): RootsSpec =
        RootsSpec(jarSpecs = listOf(buildInheritedCallsCaseJar(tempDir).toString()), includeJdk = false)

    private fun callerRefs(query: String, exact: Boolean = false): List<String> {
        val outcome = JdxService.callers(query, caseRoots(), CallOptions(exact = exact))
        return ((outcome as? ServiceOutcome.CallGraph)?.listing ?: error("expected CallGraph, got $outcome"))
            .rows.map { it.ref }
    }

    private fun usageRefs(query: String, kind: UsageKindFilter = UsageKindFilter.ALL): List<String> {
        val outcome = JdxService.usages(query, caseRoots(), UsageOptions(kind = kind))
        return ((outcome as? ServiceOutcome.UsageList)?.listing ?: error("expected UsageList, got $outcome"))
            .hits.map { it.fromRef }
    }

    // -- callers ----------------------------------------------------------------

    @Test
    fun `callers of an interface default include calls through inheriting subtypes`() {
        callerRefs("i.ICancel#setCanceled(boolean)") shouldContainExactlyInAnyOrder listOf(
            "i.ViaDeep#run()",
            "i.ViaIface#run()",
            "i.ViaOverride#run()",
            "i.ViaSub#run()",
        )
    }

    @Test
    fun `exact callers of an interface default stay owner-faithful`() {
        callerRefs("i.ICancel#setCanceled(boolean)", exact = true) shouldBe listOf("i.ViaIface#run()")
    }

    @Test
    fun `an inherited default resolves when queried through the subtype`() {
        val expected = listOf("i.ViaDeep#run()", "i.ViaIface#run()", "i.ViaSub#run()")
        callerRefs("i.DeathEvent#setCanceled(boolean)") shouldContainExactlyInAnyOrder expected
        callerRefs("i.DeathEvent#setCanceled") shouldContainExactlyInAnyOrder expected
        callerRefs("i.DeathEvent#setCanceled(boolean)", exact = true) shouldBe listOf("i.ViaSub#run()")
    }

    @Test
    fun `an inherited superclass method resolves through the subtype`() {
        callerRefs("i.Event#fire()") shouldBe listOf("i.ViaField#run()")
        callerRefs("i.DeathEvent#fire()") shouldBe listOf("i.ViaField#run()")
    }

    @Test
    fun `calls of an inherited member walk the declaring body`() {
        val outcome = JdxService.calls("i.DeathEvent#setCanceled(boolean)", caseRoots(), CallOptions())
        val listing = (outcome as? ServiceOutcome.CallGraph)?.listing ?: error("expected CallGraph, got $outcome")
        listing.rows.map { it.ref } shouldBe listOf("i.Util#log()")
    }

    @Test
    fun `an inherited field still has no call hierarchy`() {
        JdxService.callers("i.DeathEvent#count", caseRoots()).exitCode shouldBe 3
    }

    @Test
    fun `a member nobody declares stays not found`() {
        JdxService.callers("i.DeathEvent#nope()", caseRoots()).exitCode shouldBe 1
        JdxService.usages("i.DeathEvent#nope", caseRoots()).exitCode shouldBe 1
    }

    // -- usages -----------------------------------------------------------------

    @Test
    fun `usages of an interface default include calls through inheriting subtypes but not overrides`() {
        usageRefs("i.ICancel#setCanceled(boolean)") shouldContainExactlyInAnyOrder listOf(
            "i.ViaDeep#run()",
            "i.ViaIface#run()",
            "i.ViaSub#run()",
        )
    }

    @Test
    fun `usages through the subtype list only call sites resolving through it`() {
        usageRefs("i.DeathEvent#setCanceled(boolean)") shouldContainExactlyInAnyOrder listOf(
            "i.ViaDeep#run()",
            "i.ViaSub#run()",
        )
        usageRefs("i.Overrider#setCanceled(boolean)") shouldBe listOf("i.ViaOverride#run()")
    }

    @Test
    fun `usages of inherited superclass members follow the subtype owner`() {
        usageRefs("i.Event#count", UsageKindFilter.READ) shouldBe listOf("i.ViaField#run()")
        usageRefs("i.DeathEvent#count", UsageKindFilter.READ) shouldBe listOf("i.ViaField#run()")
        usageRefs("i.Event#fire", UsageKindFilter.CALL) shouldBe listOf("i.ViaField#run()")
    }

    @Test
    fun `run twice is deterministic`() {
        val first = JdxService.usages("i.ICancel#setCanceled(boolean)", caseRoots())
        val second = JdxService.usages("i.ICancel#setCanceled(boolean)", caseRoots())
        first.toJson("usages") shouldBe second.toJson("usages")
    }
}

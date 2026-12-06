package dev.jdx.index.metadata

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.property.Arb
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test

/** Version predicates behind the `resources --check` range check (issue #199). */
class VersionRangesTest {

    private fun ok(p: VersionRanges.Parsed) = p.shouldBeInstanceOf<VersionRanges.Parsed.Ok>().range
    private fun v(text: String) = VersionRanges.version(text)!!
    private fun fabric(spec: String, version: String) = ok(VersionRanges.fabric(spec)).matches(v(version))
    private fun maven(spec: String, version: String) = ok(VersionRanges.maven(spec)).matches(v(version))

    @Test
    fun `versions compare by numeric core, pre-releases sort first, build metadata is ignored`() {
        (v("1.10.0") > v("1.9.9")) shouldBe true
        v("1.20").compareTo(v("1.20.0")) shouldBe 0
        (v("1.0.0-beta.2") < v("1.0.0")) shouldBe true
        (v("1.0.0-beta.2") < v("1.0.0-beta.10")) shouldBe true
        (v("1.0.0-alpha") < v("1.0.0-beta")) shouldBe true
        v("0.15.11+build.7").compareTo(v("0.15.11")) shouldBe 0
        VersionRanges.version("\${file.jarVersion}") shouldBe null
        VersionRanges.version("23w13a") shouldBe null
    }

    @Test
    fun `fabric operators`() {
        fabric(">=0.15", "0.15.11") shouldBe true
        fabric(">=0.15", "0.14.22") shouldBe false
        fabric("<2", "1.99") shouldBe true
        fabric(">1.0 <2.0", "2.0.0") shouldBe false
        fabric("1.20.1", "1.20.1") shouldBe true
        fabric("=1.20.1", "1.20.2") shouldBe false
        fabric("~1.20.1", "1.20.4") shouldBe true
        fabric("~1.20.1", "1.21") shouldBe false
        fabric("^2.3", "2.9.0") shouldBe true
        fabric("^2.3", "3.0.0") shouldBe false
        fabric("1.20.x", "1.20.6") shouldBe true
        fabric("1.20.x", "1.21") shouldBe false
        fabric("*", "0.0.1") shouldBe true
        ok(VersionRanges.fabricAny(listOf("1.19.x", "1.20.x"))).matches(v("1.20.1")) shouldBe true
        ok(VersionRanges.fabricAny(listOf("1.19.x", "1.20.x"))).matches(v("1.21")) shouldBe false
    }

    @Test
    fun `unreadable fabric and quilt predicates are Bad with a reason, never a guess`() {
        VersionRanges.fabric(">=banana").shouldBeInstanceOf<VersionRanges.Parsed.Bad>().reason shouldContain "banana"
        VersionRanges.fabric(">=1.x").shouldBeInstanceOf<VersionRanges.Parsed.Bad>()
        VersionRanges.fabricAny(42L).shouldBeInstanceOf<VersionRanges.Parsed.Bad>()
        VersionRanges.quilt(mapOf("some" to listOf("1"))).shouldBeInstanceOf<VersionRanges.Parsed.Bad>()
    }

    @Test
    fun `quilt versions take strings, arrays and any or all objects`() {
        ok(VersionRanges.quilt(">=1.2")).matches(v("1.3")) shouldBe true
        ok(VersionRanges.quilt(mapOf("all" to listOf(">=1.0", "<1.5")))).matches(v("1.6")) shouldBe false
        ok(VersionRanges.quilt(mapOf("any" to listOf("1.0", "2.0")))).matches(v("2.0")) shouldBe true
    }

    @Test
    fun `maven ranges as forge reads them`() {
        maven("[47,)", "47.2.0") shouldBe true
        maven("[47,)", "46.0.1") shouldBe false
        maven("[1.20.1,1.21)", "1.21") shouldBe false
        maven("[1.20.1,1.21)", "1.20.4") shouldBe true
        maven("(,2.0]", "2.0") shouldBe true
        maven("(1.0,2.0)", "1.0") shouldBe false
        maven("[1.0]", "1.0.0") shouldBe true
        maven("[1.0]", "1.0.1") shouldBe false
        maven("[1.0,1.2),[1.5,)", "1.3") shouldBe false
        maven("[1.0,1.2),[1.5,)", "1.6") shouldBe true
        maven("1.0", "0.1") shouldBe true // a bare version is a soft requirement
        maven("*", "9") shouldBe true
        maven("", "9") shouldBe true
    }

    @Test
    fun `malformed maven ranges are Bad`() {
        for (bad in listOf("[1.0", "(1.0)", "[2.0,1.0]", "[1,2,3]", "[1,2) x", "[1,2),", "[a,b]", "1.0]")) {
            VersionRanges.maven(bad).shouldBeInstanceOf<VersionRanges.Parsed.Bad>()
        }
    }

    @Test
    fun `parsers never throw on arbitrary text`(): Unit = runBlocking {
        checkAll(300, Arb.string(0..16)) { s ->
            VersionRanges.fabric(s)
            VersionRanges.maven(s)
            VersionRanges.version(s)
        }
    }

    @Test
    fun `an inclusive range always contains its own bounds and excludes what lies past them`(): Unit = runBlocking {
        val part = Arb.list(Arb.int(0..30), 1..3)
        checkAll(200, part, part) { a, b ->
            val (low, high) = listOf(a, b).map { it.joinToString(".") }.let { (x, y) ->
                if (v(x) <= v(y)) x to y else y to x
            }
            maven("[$low,$high]", low) shouldBe true
            maven("[$low,$high]", high) shouldBe true
            maven("[$low,$high]", "$high.1") shouldBe false
            fabric(">=$low <=$high", low) shouldBe true
            fabric(">=$low <=$high", "$high.1") shouldBe false
        }
    }
}

package dev.jdx.index.service

import dev.jdx.index.service.JdxService.RootsSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.nio.file.Path
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * `members --since` / `outline --since` (issue #27, tier 2): each JDK row gains
 * the release that introduced it, read from the running JDK's ct.sym; rows of
 * library types stay unchanged, and without the flag nothing changes.
 */
@Tag("tier2")
class MembersSinceServiceTest {

    private fun stringMembers(since: Boolean, grep: String): JdxService.ServiceOutcome =
        JdxService.members(
            "java.lang.String",
            RootsSpec(),
            JdxService.MemberFilters(grep = Regex(grep), since = since),
            declaredOnly = true,
        )

    @Test
    fun `JDK rows carry their release in text and json`() {
        val outcome = stringMembers(since = true, grep = "^(isBlank|strip|length)$")
        outcome.exitCode shouldBe 0
        val text = outcome.renderText()
        text shouldContain "isBlank()  [since 11]"
        text shouldContain "strip()  [since 11]"
        text shouldContain "length()  [since 8 (or earlier)]"
        val json = outcome.toJson("members")
        json shouldContain "\"since\":\"11\""
        json shouldContain "\"since\":\"8 (or earlier)\""
    }

    @Test
    fun `without the flag the listing is unchanged`() {
        val with = stringMembers(since = false, grep = "^isBlank$")
        with.renderText() shouldNotContain "[since"
        with.toJson("members") shouldNotContain "\"since\""
    }

    @Test
    fun `deprecations show in the label`() {
        val outcome = JdxService.members(
            "java.lang.Integer",
            RootsSpec(),
            JdxService.MemberFilters(grep = Regex("^<init>$|^Integer$"), since = true),
            declaredOnly = true,
        )
        outcome.exitCode shouldBe 0
        outcome.renderText() shouldContain "Integer(int value)  [since 8 (or earlier) (deprecated in 9, for removal in 16)]"
    }

    @Test
    fun `library rows get no label`(@TempDir tempDir: Path) {
        val jars = buildDocCaseJars(tempDir)
        val outcome = JdxService.members(
            "doc.Base",
            RootsSpec(jarSpecs = listOf(jars.binary.toString()), includeJdk = false),
            JdxService.MemberFilters(since = true),
            declaredOnly = true,
        )
        outcome.exitCode shouldBe 0
        outcome.renderText() shouldNotContain "[since"
    }
}

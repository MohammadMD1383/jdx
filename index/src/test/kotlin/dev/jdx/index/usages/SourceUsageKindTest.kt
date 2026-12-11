package dev.jdx.index.usages

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class SourceUsageKindTest {
    @Test
    fun `member mentions classify as call read write or ref`() {
        SourceUsages.kindOfLine("    l.greet(\"x\");", "greet", true) shouldBe "call"
        SourceUsages.kindOfLine("  void greet(String s) {", "greet", true) shouldBe "ref"
        SourceUsages.kindOfLine("  fun greet(s: String) {", "greet", true) shouldBe "ref"
        SourceUsages.kindOfLine("    count = 1", "count", true) shouldBe "write"
        SourceUsages.kindOfLine("    count += 1", "count", true) shouldBe "write"
        SourceUsages.kindOfLine("    count++", "count", true) shouldBe "write"
        SourceUsages.kindOfLine("    return count;", "count", true) shouldBe "read"
        SourceUsages.kindOfLine("    if (count == 1) {}", "count", true) shouldBe "read"
        SourceUsages.kindOfLine("    val f = Lib::greet", "greet", true) shouldBe "ref"
        SourceUsages.kindOfLine("    // l.greet(\"x\")", "greet", true) shouldBe "ref"
        SourceUsages.kindOfLine("    log(\"call greet( here\")", "greet", true) shouldBe "ref"
    }

    @Test
    fun `type mentions classify as new or ref`() {
        SourceUsages.kindOfLine("    Lib x = new Lib();", "Lib", false) shouldBe "new"
        SourceUsages.kindOfLine("import u.Lib;", "Lib", false) shouldBe "ref"
        SourceUsages.kindOfLine("  Lib lib;", "Lib", false) shouldBe "ref"
    }
}

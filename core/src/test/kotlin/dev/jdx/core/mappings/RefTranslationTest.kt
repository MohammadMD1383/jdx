package dev.jdx.core.mappings

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test

class RefTranslationTest {

    private val tiny = parseOk(TINY_V2_SAMPLE)

    private fun names(ref: String, table: MappingTable = tiny) =
        RefTranslation.classCandidates(table, "m.tiny", ref).map { it.toNamespace to it.toName }

    @Test
    fun `named ref yields the other namespaces in file order`() {
        names("net.minecraft.entity.Entity") shouldBe
            listOf("official" to "a", "intermediary" to "net.minecraft.class_1297")
        RefTranslation.classCandidates(tiny, "m.tiny", "net.minecraft.entity.Entity").first().fromNamespace shouldBe "named"
    }

    @Test
    fun `separators are accepted generously`() {
        for (ref in listOf("net/minecraft/entity/Entity", "net.minecraft.entity.Entity\$RemovalReason".replace("\$", "."))) {
            names(ref).isNotEmpty() shouldBe true
        }
        names("net/minecraft/class_1297\$class_5529") shouldBe listOf(
            "official" to "a\$a",
            "named" to "net.minecraft.entity.Entity\$RemovalReason",
        )
    }

    @Test
    fun `bare simple name matches in any namespace`() {
        names("MovementType") shouldBe listOf("official" to "b", "intermediary" to "net.minecraft.class_1313")
    }

    @Test
    fun `missing names in a namespace are skipped, unknown and member refs give nothing`() {
        names("net.minecraft.class_9999") shouldBe listOf("official" to "c")
        names("com.example.Unknown").shouldBeEmpty()
        names("net.minecraft.entity.Entity#tick").shouldBeEmpty()
        names("  ").shouldBeEmpty()
    }

    @Test
    fun `provenance text and json name the file and both namespaces`() {
        val m = RefTranslation.classCandidates(tiny, "m.tiny", "net.minecraft.entity.Entity")[1]
        m.renderText() shouldBe
            "mapped: net.minecraft.entity.Entity (named) -> net.minecraft.class_1297 (intermediary) via m.tiny (tiny v2)"
        m.toJson() shouldContain "\"from\":{\"namespace\":\"named\",\"name\":\"net.minecraft.entity.Entity\"}"
        m.toJson() shouldContain "\"to\":{\"namespace\":\"intermediary\",\"name\":\"net.minecraft.class_1297\"}"
    }
}

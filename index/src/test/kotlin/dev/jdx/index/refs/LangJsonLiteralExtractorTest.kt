package dev.jdx.index.refs

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/** Minecraft lang-file reading for `jdx literals` (issue #172). */
class LangJsonLiteralExtractorTest {

    private fun extract(path: String, text: String) =
        LangJsonLiteralExtractor.extract(path, text.toByteArray(Charsets.UTF_8))

    @Test
    fun `only assets namespace lang json paths qualify`() {
        LangJsonLiteralExtractor.isLangPath("assets/examplemod/lang/en_us.json") shouldBe true
        LangJsonLiteralExtractor.isLangPath("META-INF/versions/21/assets/m/lang/de_de.JSON") shouldBe true
        LangJsonLiteralExtractor.isLangPath("assets/examplemod/lang/en_us.lang") shouldBe true
        LangJsonLiteralExtractor.isLangPath("assets/examplemod/lang/.lang") shouldBe false
        LangJsonLiteralExtractor.isLangPath("assets/examplemod/lang/en_us.txt") shouldBe false
        LangJsonLiteralExtractor.isLangPath("assets/examplemod/models/item/x.json") shouldBe false
        LangJsonLiteralExtractor.isLangPath("data/examplemod/lang/en_us.json") shouldBe false
        LangJsonLiteralExtractor.isLangPath("fabric.mod.json") shouldBe false
    }

    @Test
    fun `reads string pairs, decodes escapes, skips other values and sorts by key`() {
        val hits = extract(
            "assets/m/lang/en_us.json",
            "\uFEFF{\n  \"item.m.ruby\": \"Ruby\",\n  \"m.count\": 3,\n  \"m.nested\": {\"a\": [1, \"x\"]},\n" +
                "  \"block.m.lamp\": \"Lamp \\\"on\\\" \\u00e9\\n\",\n  \"item.m.ruby\": \"dup\"\n}",
        )
        hits.map { it.key to it.value } shouldBe listOf(
            "block.m.lamp" to "Lamp \"on\" \u00e9\n",
            "item.m.ruby" to "Ruby",
        )
    }

    @Test
    fun `malformed or non-lang input is empty, never a throw`() {
        extract("assets/m/lang/en_us.json", "{\"a\": \"b\"") shouldBe emptyList()
        extract("assets/m/lang/en_us.json", "[\"a\"]") shouldBe emptyList()
        extract("assets/m/lang/en_us.json", "{\"a\": \"\\q\"}") shouldBe emptyList()
        extract("assets/m/lang/en_us.json", "{}") shouldBe emptyList()
        extract("fabric.mod.json", "{\"a\": \"b\"}") shouldBe emptyList()
        LangJsonLiteralExtractor.extract("assets/m/lang/en_us.json", byteArrayOf(0, 1, 2)) shouldBe emptyList()
    }

    @Test
    fun `reads pre-1_13 lang key=value lines, skipping comments, blanks and junk`() {
        val hits = extract(
            "assets/m/lang/en_US.lang",
            "\uFEFF# comment\r\n\r\nitem.m.ruby.name=Ruby Gem\r\n" +
                "tile.m.lamp.name=Lamp = on\nno separator here\n=no key\n" +
                "  # indented comment\nitem.m.ruby.name=dup\nmsg.m.empty=\n",
        )
        hits.map { it.key to it.value } shouldBe listOf(
            "item.m.ruby.name" to "Ruby Gem",
            "msg.m.empty" to "",
            "tile.m.lamp.name" to "Lamp = on",
        )
        hits.first().path shouldBe "assets/m/lang/en_US.lang"
        LangJsonLiteralExtractor.extract("assets/m/lang/en_us.lang", byteArrayOf(0, 1, 2)) shouldBe emptyList()
    }
}

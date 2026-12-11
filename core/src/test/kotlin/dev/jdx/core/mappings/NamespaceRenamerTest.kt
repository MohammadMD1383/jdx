package dev.jdx.core.mappings

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/** `--print-namespace` rewriting (issue #286) over the shared Tiny v2 sample. */
class NamespaceRenamerTest {

    private val tiny = parseOk(TINY_V2_SAMPLE)

    // namespaces: 0 official, 1 intermediary, 2 named
    private val intermediaryToNamed = NamespaceRenamer(tiny, 1, 2)
    private val officialToNamed = NamespaceRenamer(tiny, 0, 2)

    @Test
    fun `qualified classes, owner#member refs and digit-bearing bare names are rewritten`() {
        val text = "members of net.minecraft.class_1297\n" +
            "  method public void method_5773()\n" +
            "  method public boolean method_5698(net.minecraft.class_1297 other)\n" +
            "  field public int field_6012\n" +
            "caller net.minecraft.class_1297#method_5773()  uses net.minecraft.class_1297\$class_5529\n" +
            "body: class_1297 e = this; e.method_5773(); return e.field_6012;"
        intermediaryToNamed.rewriteText(text) shouldBe "members of net.minecraft.entity.Entity\n" +
            "  method public void tick()\n" +
            "  method public boolean isPartOf(net.minecraft.entity.Entity other)\n" +
            "  field public int age\n" +
            "caller net.minecraft.entity.Entity#tick()  uses net.minecraft.entity.Entity\$RemovalReason\n" +
            "body: Entity e = this; e.tick(); return e.age;"
    }

    @Test
    fun `names the file does not know, or has no target name for, stay as they are`() {
        intermediaryToNamed.rewriteText("java.lang.String net.minecraft.class_9999 method_1 class_42") shouldBe
            "java.lang.String net.minecraft.class_9999 method_1 class_42"
    }

    @Test
    fun `short obfuscated names change only as a qualified owner`() {
        // `a` is both tick and isPartOf in class a: ambiguous, kept. `b` is only the age field.
        officialToNamed.rewriteText("a#a a#b a b in a word") shouldBe
            "net.minecraft.entity.Entity#a net.minecraft.entity.Entity#age a b in a word"
    }

    @Test
    fun `json strings are rewritten and re-escaped, keys and other strings keep their bytes`() {
        val json = "{\"ref\":\"net.minecraft.class_1297#method_5773()\",\"code\":\"x\\nclass_1297 \\\"q\\\"\"," +
            "\"other\":\"a\\u0041\",\"n\":3}"
        intermediaryToNamed.rewriteJson(json) shouldBe
            "{\"ref\":\"net.minecraft.entity.Entity#tick()\",\"code\":\"x\\nEntity \\\"q\\\"\",\"other\":\"a\\u0041\",\"n\":3}"
    }

    @Test
    fun `ansi colors are kept and do not hide a name`() {
        intermediaryToNamed.rewriteText("\u001b[1mnet.minecraft.class_1297\u001b[0m#x") shouldBe
            "\u001b[1mnet.minecraft.entity.Entity\u001b[0m#x"
    }

    @Test
    fun `capitalized simple class names are rewritten, lowercase words are not`() {
        NamespaceRenamer(tiny, 2, 1).rewriteText("Entity e = new Entity(); tick(); entity") shouldBe
            "class_1297 e = new class_1297(); tick(); entity"
    }

    @Test
    fun `file names and paths are never rewritten`() {
        intermediaryToNamed.rewriteText("at class_1297.java:42 in net/minecraft/class_1297 of mod-class_1297.jar") shouldBe
            "at class_1297.java:42 in net/minecraft/class_1297 of mod-class_1297.jar"
    }

    @Test
    fun `hits count the names that would change`() {
        intermediaryToNamed.hits("net.minecraft.class_1297 java.lang.String method_5773") shouldBe 2
        officialToNamed.hits("net.minecraft.class_1297 java.lang.String method_5773") shouldBe 0
    }

    @Test
    fun `the names note names both namespaces, or says nothing mapped`() {
        NamesNote("m.tiny", MappingFormat.TINY_V2, "intermediary", "named").renderText() shouldBe
            "names: printed in named (the jar's names are intermediary) via m.tiny (tiny v2)"
        NamesNote("m.tiny", MappingFormat.TINY_V2, null, "named").toJson() shouldBe
            "{\"file\":\"m.tiny\",\"format\":\"tiny v2\",\"from\":null,\"to\":\"named\"}"
    }
}

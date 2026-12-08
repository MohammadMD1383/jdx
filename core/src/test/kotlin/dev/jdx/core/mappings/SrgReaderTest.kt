package dev.jdx.core.mappings

import dev.jdx.core.model.WarningCode
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test

internal val SRG_SAMPLE: String = listOf(
    "PK: . net/minecraft/src",
    "CL: a net/minecraft/world/Entity",
    "CL: a\$a net/minecraft/world/Entity\$RemovalReason",
    "FD: a/b net/minecraft/world/Entity/field_70173_aa",
    "FD: a/c I net/minecraft/world/Entity/field_70170_p I",
    "MD: a/a ()V net/minecraft/world/Entity/func_70071_h_ ()V",
    "MD: a/a (La;)Z net/minecraft/world/Entity/func_70028_i (Lnet/minecraft/world/Entity;)Z",
    "MD: b/a (I)V net/minecraft/util/Mth/func_76128_c (I)V",
).joinToString("\n") + "\n"

internal val TSRG_V1_SAMPLE: String = tabs(
    "a/ net/minecraft/world/",
    "a net/minecraft/world/Entity",
    "|b field_70173_aa",
    "|a ()V func_70071_h_",
    "|a (La;)Z func_70028_i",
    "a\$a net/minecraft/world/Entity\$RemovalReason",
)

internal val TSRG_V2_SAMPLE: String = tabs(
    "tsrg2 obf srg id",
    "a net/minecraft/world/Entity 1297",
    "|b field_70173_aa 6012",
    "|c I field_70170_p 6013",
    "|a ()V func_70071_h_ 5773",
    "||static",
    "|a (La;)Z func_70028_i 5698",
    "||0 o p_70028_1_ 1",
    "b net/minecraft/util/Mth 3532",
)

class SrgReaderTest {

    @Test
    fun `srg reads classes, fields (with and without descriptors) and methods`() {
        val table = parseOk(SRG_SAMPLE)
        table.format shouldBe MappingFormat.SRG
        table.namespaces shouldBe listOf("obf", "srg")
        table.warnings.shouldBeEmpty()
        table.classes.map { it.names } shouldBe listOf(
            listOf("a", "net/minecraft/world/Entity"),
            listOf("a\$a", "net/minecraft/world/Entity\$RemovalReason"),
            listOf("b", "net/minecraft/util/Mth"), // no CL row: owner name taken from the MD row
        )
        val entity = table.classes[0]
        entity.fields shouldBe listOf(
            MappedMember(MemberKind.FIELD, "", listOf("b", "field_70173_aa")),
            MappedMember(MemberKind.FIELD, "I", listOf("c", "field_70170_p")),
        )
        entity.methods shouldBe listOf(
            MappedMember(MemberKind.METHOD, "()V", listOf("a", "func_70071_h_")),
            MappedMember(MemberKind.METHOD, "(La;)Z", listOf("a", "func_70028_i")),
        )
    }

    @Test
    fun `srg bad rows warn with their line number and never throw`() {
        val table = parseOk("CL: a\nFD: nosl net/x/y\nMD: a/a ()V\nXX: a b\nCL: b net/B\n")
        table.classes.map { it.names } shouldBe listOf(listOf("b", "net/B"))
        table.warnings shouldHaveSize 4
        table.warnings.map { it.code }.toSet() shouldBe setOf(WarningCode.MAPPING_LINE_SKIPPED)
        table.warnings.map { it.message.substringBefore(" skipped") } shouldBe listOf("line 1", "line 2", "line 3", "line 4")
    }

    @Test
    fun `tsrg v1 reads classes and members and skips package rows`() {
        val table = parseOk(TSRG_V1_SAMPLE)
        table.format shouldBe MappingFormat.TSRG_V1
        table.namespaces shouldBe listOf("obf", "srg")
        table.warnings.shouldBeEmpty()
        table.classes shouldHaveSize 2
        table.classes[0].fields shouldBe listOf(MappedMember(MemberKind.FIELD, "", listOf("b", "field_70173_aa")))
        table.classes[0].methods.map { it.descriptor to it.names } shouldBe listOf(
            "()V" to listOf("a", "func_70071_h_"),
            "(La;)Z" to listOf("a", "func_70028_i"),
        )
        table.classes[1].names shouldBe listOf("a\$a", "net/minecraft/world/Entity\$RemovalReason")
    }

    @Test
    fun `tsrg v2 reads every namespace and skips parameter and static rows`() {
        val table = parseOk(TSRG_V2_SAMPLE)
        table.format shouldBe MappingFormat.TSRG_V2
        table.namespaces shouldBe listOf("obf", "srg", "id")
        table.warnings.shouldBeEmpty()
        val entity = table.classes[0]
        entity.names shouldBe listOf("a", "net/minecraft/world/Entity", "1297")
        entity.fields shouldBe listOf(
            MappedMember(MemberKind.FIELD, "", listOf("b", "field_70173_aa", "6012")),
            MappedMember(MemberKind.FIELD, "I", listOf("c", "field_70170_p", "6013")),
        )
        entity.methods.map { it.names[1] } shouldBe listOf("func_70071_h_", "func_70028_i")
        table.classes[1].names shouldBe listOf("b", "net/minecraft/util/Mth", "3532")
    }

    @Test
    fun `tsrg v2 bad header is unrecognized and bad rows warn`() {
        MappingReader.parse("tsrg2 obf\n").shouldBeInstanceOf<MappingParseResult.Unrecognized>()
        MappingReader.parse("tsrg2 a a\n").shouldBeInstanceOf<MappingParseResult.Unrecognized>()
        val table = parseOk(tabs("tsrg2 obf srg", "|x y", "a", "b net/B", "|q", "|f field_1"))
        table.classes.map { it.names } shouldBe listOf(listOf("b", "net/B"))
        table.classes[0].fields.map { it.names } shouldBe listOf(listOf("f", "field_1"))
        table.warnings.map { it.message.substringBefore(" skipped") } shouldBe listOf("line 2", "line 3", "line 5")
    }

    @Test
    fun `two stray words are not tsrg`() {
        (MappingReader.parse("hello world\n") as MappingParseResult.Unrecognized).message shouldContain "SRG or TSRG"
    }

    @Test
    fun `lookup turns an srg name into the obf name and gives fields without a descriptor a null one`() {
        val table = parseOk(SRG_SAMPLE)
        val (listing, error) = MappingLookup.lookup(table, "joined.srg", "func_70028_i")
        error shouldBe null
        listing!!.renderText() shouldBe listOf(
            "mappings matching 'func_70028_i'",
            "method net.minecraft.world.Entity#func_70028_i(net.minecraft.world.Entity)",
            "  obf  a#a(a)",
            "  srg  net.minecraft.world.Entity#func_70028_i(net.minecraft.world.Entity)",
            "source: joined.srg (srg: obf, srg)",
        ).joinToString("\n")
        val (field, _) = MappingLookup.lookup(table, "joined.srg", "net.minecraft.world.Entity#field_70173_aa")
        field!!.matches.single().names.map { it.descriptor } shouldBe listOf(null, null)
        field.toJson("mappings") shouldContain "\"descriptor\":null"
        val (typed, _) = MappingLookup.lookup(table, "joined.srg", "a#c", from = "obf", to = "srg")
        typed!!.renderText() shouldContain "  srg  net.minecraft.world.Entity#field_70170_p"
    }

    @Test
    fun `tsrg v2 matches are headed by the srg name, not the numeric id`() {
        val (listing, _) = MappingLookup.lookup(parseOk(TSRG_V2_SAMPLE), "joined.tsrg", "1297")
        listing!!.renderText().lines().take(2) shouldBe listOf(
            "mappings matching '1297'",
            "class net.minecraft.world.Entity",
        )
    }

    @Test
    fun `crlf srg and tsrg read the same`() {
        parseOk(SRG_SAMPLE.replace("\n", "\r\n")) shouldBe parseOk(SRG_SAMPLE)
        parseOk(TSRG_V2_SAMPLE.replace("\n", "\r\n")) shouldBe parseOk(TSRG_V2_SAMPLE)
    }
}

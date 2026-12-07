package dev.jdx.core.mappings

import dev.jdx.core.model.WarningCode
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test

/** `|` stands for a tab so the Kotlin source stays tab-free (lint). */
internal fun tabs(vararg lines: String): String = lines.joinToString("\n") { it.replace('|', '\t') } + "\n"

internal fun parseOk(text: String): MappingTable {
    val result = MappingReader.parse(text)
    result.shouldBeInstanceOf<MappingParseResult.Ok>()
    return result.table
}

internal val TINY_V2_SAMPLE: String = tabs(
    "tiny|2|0|official|intermediary|named",
    "|sorted",
    "c|a|net/minecraft/class_1297|net/minecraft/entity/Entity",
    "|c|An entity.",
    "|f|I|b|field_6012|age",
    "|m|()V|a|method_5773|tick",
    "||p|1|||other",
    "|m|(La;)Z|a|method_5698|isPartOf",
    "c|b|net/minecraft/class_1313|net/minecraft/entity/MovementType",
    "c|a\$a|net/minecraft/class_1297\$class_5529|net/minecraft/entity/Entity\$RemovalReason",
    "c|c|net/minecraft/class_9999|",
)

internal val PROGUARD_SAMPLE: String = listOf(
    "# compiler: R8",
    "com.example.mod.Engine -> a:",
    "    int speed -> a",
    "    java.lang.String[] names -> b",
    "    1:4:void start():10:13 -> a",
    "    5:5:void start():14:14 -> a",
    "    6:9:boolean accepts(com.example.mod.Engine,int[]) -> a",
    "    10:10:void com.example.mod.Util.log(java.lang.String):5:5 -> b",
    "com.example.mod.Engine\$Part -> a\$a:",
    "    com.example.mod.Engine owner -> a",
    "com.example.mod.Util -> b:",
    "    void log(java.lang.String) -> a",
).joinToString("\n") + "\n"

class MappingReaderTest {

    @Test
    fun `tiny v2 reads namespaces, classes, fields and methods`() {
        val table = parseOk(TINY_V2_SAMPLE)
        table.format shouldBe MappingFormat.TINY_V2
        table.namespaces shouldBe listOf("official", "intermediary", "named")
        table.warnings.shouldBeEmpty()
        table.classes shouldHaveSize 4
        val entity = table.classes[0]
        entity.names shouldBe listOf("a", "net/minecraft/class_1297", "net/minecraft/entity/Entity")
        entity.fields shouldBe listOf(MappedMember(MemberKind.FIELD, "I", listOf("b", "field_6012", "age")))
        entity.methods.map { it.names[2] } shouldBe listOf("tick", "isPartOf")
        entity.methods[1].descriptor shouldBe "(La;)Z"
    }

    @Test
    fun `tiny v2 empty name is null, never a guess`() {
        val table = parseOk(TINY_V2_SAMPLE)
        table.classes[3].names shouldBe listOf("c", "net/minecraft/class_9999", null)
    }

    @Test
    fun `tiny v2 remaps descriptors per namespace`() {
        val table = parseOk(TINY_V2_SAMPLE)
        table.remapDescriptor("(La;Lb;[La\$a;Ljava/lang/String;)V", 2) shouldBe
            "(Lnet/minecraft/entity/Entity;Lnet/minecraft/entity/MovementType;" +
            "[Lnet/minecraft/entity/Entity\$RemovalReason;Ljava/lang/String;)V"
        table.remapDescriptor("(La;)V", 0) shouldBe "(La;)V"
        table.remapDescriptor("(Lc;)V", 2) shouldBe "(Lc;)V"
        table.remapDescriptor("(Lbroken", 1) shouldBe "(Lbroken"
        table.className("java/lang/Object", 1) shouldBe "java/lang/Object"
        table.className("c", 2) shouldBe null
    }

    @Test
    fun `tiny v2 escaped names are unescaped`() {
        val table = parseOk(tabs("tiny|2|0|a|b", "|escaped-names", "c|x|y\\tz\\\\w\\n\\r\\0\\q"))
        table.classes.single().names shouldBe listOf("x", "y\tz\\w\n\r\u0000\\q")
    }

    @Test
    fun `tiny v2 bad lines become numbered warnings and the rest is read`() {
        val table = parseOk(
            tabs(
                "tiny|2|0|a|b",
                "|f|I|x|y",
                "c|A|B|C",
                "|m|()V|x|y",
                "x|what",
                "|m|()V|x|y",
                "c||B",
                "c|D|E",
                "|q|thing",
                "|f||x|y",
                "|m|()V|k|l",
            ),
        )
        table.classes.map { it.names } shouldBe listOf(listOf("D", "E"))
        table.classes.single().methods.single().names shouldBe listOf("k", "l")
        table.warnings.map { it.code }.toSet() shouldBe setOf(WarningCode.MAPPING_LINE_SKIPPED)
        table.warnings.map { it.message.substringBefore(" skipped") } shouldBe
            listOf("line 3", "line 4", "line 5", "line 6", "line 7", "line 9", "line 10")
        table.warnings[0].message shouldContain "class row needs 2 names with a non-empty first name, found 3"
    }

    @Test
    fun `tiny v2 header problems are unrecognized`() {
        MappingReader.parse("tiny\t3\t0\ta\tb\n").shouldBeInstanceOf<MappingParseResult.Unrecognized>()
        MappingReader.parse("tiny\t2\t0\ta\n").shouldBeInstanceOf<MappingParseResult.Unrecognized>()
        MappingReader.parse("tiny\t2\t0\ta\ta\n").shouldBeInstanceOf<MappingParseResult.Unrecognized>()
        MappingReader.parse("tiny\t2\t0\ta\t\n").shouldBeInstanceOf<MappingParseResult.Unrecognized>()
    }

    @Test
    fun `tiny v1 reads classes and groups members under their owner`() {
        val table = parseOk(
            tabs(
                "v1|official|intermediary|named",
                "# INTERMEDIARY-COUNTER class 2",
                "METHOD|b|(La;)V|a|method_7|link",
                "CLASS|a|net/minecraft/class_1297|net/minecraft/entity/Entity",
                "FIELD|a|I|b|field_6012|age",
                "METHOD|a|()V|a|method_5773|tick",
                "CLASS|b|net/minecraft/class_1313|net/minecraft/entity/MovementType",
                "METHOD|z|()V|a|method_9|",
                "BOGUS|row",
                "FIELD|a|I|b",
            ),
        )
        table.format shouldBe MappingFormat.TINY_V1
        table.classes.map { it.names[2] } shouldBe listOf("net/minecraft/entity/MovementType", "net/minecraft/entity/Entity", null)
        table.classes[0].methods.single().names shouldBe listOf("a", "method_7", "link")
        table.classes[1].fields.single().names shouldBe listOf("b", "field_6012", "age")
        table.classes[2].names shouldBe listOf("z", null, null)
        table.classes[2].methods.single().names shouldBe listOf("a", "method_9", null)
        table.warnings.map { it.message } shouldBe listOf(
            "line 9 skipped: unknown row 'BOGUS'",
            "line 10 skipped: FIELD row needs an owner, a descriptor and 3 names with a non-empty first name",
        )
    }

    @Test
    fun `tiny v1 bad header and bad class rows`() {
        MappingReader.parse("v1\tonly\n").shouldBeInstanceOf<MappingParseResult.Unrecognized>()
        val table = parseOk(tabs("v1|a|b", "CLASS|x"))
        table.classes.shouldBeEmpty()
        table.warnings.single().message shouldBe "line 2 skipped: CLASS row needs 2 names with a non-empty first name, found 1"
    }

    @Test
    fun `proguard reads classes, fields, methods and builds descriptors`() {
        val table = parseOk(PROGUARD_SAMPLE)
        table.format shouldBe MappingFormat.PROGUARD
        table.namespaces shouldBe listOf("original", "obfuscated")
        table.warnings.shouldBeEmpty()
        table.classes.map { it.names } shouldBe listOf(
            listOf("com/example/mod/Engine", "a"),
            listOf("com/example/mod/Engine\$Part", "a\$a"),
            listOf("com/example/mod/Util", "b"),
        )
        val engine = table.classes[0]
        engine.fields shouldBe listOf(
            MappedMember(MemberKind.FIELD, "I", listOf("speed", "a")),
            MappedMember(MemberKind.FIELD, "[Ljava/lang/String;", listOf("names", "b")),
        )
        // the R8 line-range repeat collapses; the inline frame from Util is not a member of Engine
        engine.methods shouldBe listOf(
            MappedMember(MemberKind.METHOD, "()V", listOf("start", "a")),
            MappedMember(MemberKind.METHOD, "(Lcom/example/mod/Engine;[I)Z", listOf("accepts", "a")),
        )
        table.remapDescriptor(engine.methods[1].descriptor, 1) shouldBe "(La;[I)Z"
    }

    @Test
    fun `proguard bad rows warn`() {
        val table = parseOk(
            listOf(
                "a.B -> c:",
                "    garbage",
                "not a class row",
                "    int x -> y",
                "d.E -> f:",
                "    long[][] grid -> g",
            ).joinToString("\n"),
        )
        table.classes.map { it.names[1] } shouldBe listOf("c", "f")
        table.classes.last().fields.single() shouldBe MappedMember(MemberKind.FIELD, "[[J", listOf("grid", "g"))
        table.warnings.map { it.message.substringBefore(":") } shouldBe
            listOf("line 2 skipped", "line 3 skipped", "line 4 skipped")
    }

    @Test
    fun `java types map to descriptors`() {
        MappingReader.javaTypeToDescriptor("void") shouldBe "V"
        MappingReader.javaTypeToDescriptor("boolean[]") shouldBe "[Z"
        MappingReader.javaTypeToDescriptor("a.b.C\$D[][]") shouldBe "[[La/b/C\$D;"
        listOf("byte", "char", "short", "int", "long", "float", "double").map {
            MappingReader.javaTypeToDescriptor(it)
        } shouldBe listOf("B", "C", "S", "I", "J", "F", "D")
    }

    @Test
    fun `unknown and empty input is unrecognized`() {
        (MappingReader.parse("") as MappingParseResult.Unrecognized).message shouldBe "the file is empty"
        (MappingReader.parse("hello world\n") as MappingParseResult.Unrecognized).message shouldContain
            "first line: 'hello world'"
        MappingReader.parse("PK\u0003\u0004").shouldBeInstanceOf<MappingParseResult.Unrecognized>()
    }

    @Test
    fun `CRLF line endings read the same`() {
        parseOk(TINY_V2_SAMPLE.replace("\n", "\r\n")) shouldBe parseOk(TINY_V2_SAMPLE)
        parseOk(PROGUARD_SAMPLE.replace("\n", "\r\n")) shouldBe parseOk(PROGUARD_SAMPLE)
    }
}

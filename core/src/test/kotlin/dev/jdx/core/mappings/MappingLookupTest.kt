package dev.jdx.core.mappings

import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test

class MappingLookupTest {

    private val tiny = parseOk(TINY_V2_SAMPLE)
    private val proguard = parseOk(PROGUARD_SAMPLE)

    private fun find(
        query: String,
        table: MappingTable = tiny,
        from: String? = null,
        to: String? = null,
        limit: Int = DEFAULT_MAPPINGS_LIMIT,
    ): MappingListing {
        val (listing, error) = MappingLookup.lookup(table, "m.tiny", query, from, to, limit)
        error.shouldBeNull()
        return listing.shouldNotBeNull()
    }

    @Test
    fun `class by full name in any namespace, dots or slashes`() {
        for (q in listOf("net.minecraft.class_1297", "net/minecraft/entity/Entity", "net/minecraft/class_1297")) {
            val listing = find(q)
            listing.matches.map { it.kind } shouldBe listOf(MatchKind.CLASS)
            listing.matches.single().names.map { it.name } shouldBe
                listOf("a", "net.minecraft.class_1297", "net.minecraft.entity.Entity")
        }
    }

    @Test
    fun `nested class with dollar`() {
        find("net.minecraft.entity.Entity\$RemovalReason").matches.single().names[1].name shouldBe
            "net.minecraft.class_1297\$class_5529"
    }

    @Test
    fun `bare name matches class simple names and member names`() {
        val listing = find("class_1297")
        listing.matches.map { it.kind } shouldBe listOf(MatchKind.CLASS)
        val tick = find("tick").matches.single()
        tick.kind shouldBe MatchKind.METHOD
        tick.names.map { it.name } shouldBe listOf(
            "a#a()",
            "net.minecraft.class_1297#method_5773()",
            "net.minecraft.entity.Entity#tick()",
        )
        tick.names.map { it.descriptor } shouldBe listOf("()V", "()V", "()V")
    }

    @Test
    fun `bare obfuscated name lists every class and member with that name, classes first`() {
        val listing = find("a")
        listing.matches.map { it.kind } shouldBe
            listOf(MatchKind.CLASS, MatchKind.METHOD, MatchKind.METHOD)
        find("b").matches.map { it.kind } shouldBe listOf(MatchKind.CLASS, MatchKind.FIELD)
    }

    @Test
    fun `member query ignores the parameter list and remaps descriptors`() {
        for (q in listOf("net.minecraft.entity.Entity#isPartOf", "a::a(...)", "net.minecraft.class_1297#method_5698(Entity)")) {
            val listing = find(q)
            val match = listing.matches.single { it.names[2].name!!.contains("isPartOf") }
            match.names.map { it.name } shouldBe listOf(
                "a#a(a)",
                "net.minecraft.class_1297#method_5698(net.minecraft.class_1297)",
                "net.minecraft.entity.Entity#isPartOf(net.minecraft.entity.Entity)",
            )
            match.names[2].descriptor shouldBe "(Lnet/minecraft/entity/Entity;)Z"
        }
    }

    @Test
    fun `field rows carry the field descriptor`() {
        val age = find("net.minecraft.entity.Entity#age").matches.single()
        age.kind shouldBe MatchKind.FIELD
        age.names.map { it.name } shouldBe listOf("a#b", "net.minecraft.class_1297#field_6012", "net.minecraft.entity.Entity#age")
        age.names.map { it.descriptor } shouldBe listOf("I", "I", "I")
    }

    @Test
    fun `from limits matching to one namespace`() {
        find("a", from = "named").matches.size shouldBe 0
        find("a", from = "official").matches.size shouldBe 3
        find("tick", from = "intermediary").matches.size shouldBe 0
    }

    @Test
    fun `to prints one namespace and heads matches with it`() {
        val listing = find("class_1297", to = "official")
        val text = listing.renderText()
        text shouldBe "mappings matching 'class_1297'\n" +
            "class a\n" +
            "  official  a\n" +
            "source: m.tiny (tiny v2: official, intermediary, named)"
        listing.toJson("mappings") shouldNotContain "\"intermediary\",\"name\""
    }

    @Test
    fun `missing name prints a dash and json null, label falls back to the nearest earlier namespace`() {
        val listing = find("class_9999")
        listing.renderText() shouldContain "class net.minecraft.class_9999\n"
        listing.renderText() shouldContain "  named         -"
        listing.toJson("mappings") shouldContain "{\"namespace\":\"named\",\"name\":null,\"descriptor\":null}"
    }

    @Test
    fun `unknown namespaces are usage errors that name the file's namespaces`() {
        MappingLookup.lookup(tiny, "m.tiny", "a", from = "yarn").second!!.message shouldBe
            "usage error: unknown --from namespace 'yarn' (this file has: official, intermediary, named)"
        MappingLookup.lookup(tiny, "m.tiny", "a", to = "mojang").second!!.message shouldBe
            "usage error: unknown --to namespace 'mojang' (this file has: official, intermediary, named)"
    }

    @Test
    fun `limit truncates with a footer and a json truncated object`() {
        val listing = find("a", limit = 1)
        listing.matches.size shouldBe 1
        listing.renderText() shouldContain "1 of 3 matches shown (--limit 3 to see more)"
        listing.toJson("mappings") shouldContain "\"truncated\":{\"shown\":1,\"total\":3,\"hint\":\"--limit 3\"}"
        listing.exitCode shouldBe 0
    }

    @Test
    fun `a miss says so and exits 1`() {
        val listing = find("nothing_here")
        listing.exitCode shouldBe 1
        listing.renderText() shouldBe "no mappings matching 'nothing_here'\n" +
            "source: m.tiny (tiny v2: official, intermediary, named)"
        listing.toJson("mappings") shouldContain "\"matches\":[]"
        find("   ").matches.size shouldBe 0
    }

    @Test
    fun `proguard lookup goes both ways`() {
        val start = find("com.example.mod.Engine#start", proguard).matches.single()
        start.names.map { it.name } shouldBe listOf("com.example.mod.Engine#start()", "a#a()")
        val accepts = find("accepts", proguard).matches.single()
        accepts.names[1].name shouldBe "a#a(a, int[])"
        val part = find("a\$a", proguard).matches.single()
        part.names[0].name shouldBe "com.example.mod.Engine\$Part"
        find("start", proguard).renderText() shouldContain "method com.example.mod.Engine#start()\n"
        find("a", proguard, from = "obfuscated").matches.map { it.kind } shouldBe
            listOf(MatchKind.CLASS, MatchKind.FIELD, MatchKind.FIELD, MatchKind.METHOD, MatchKind.METHOD, MatchKind.METHOD)
    }

    @Test
    fun `json carries every text fact`() {
        val json = find("tick").toJson("mappings")
        json shouldContain "\"command\":\"mappings\""
        json shouldContain "\"file\":\"m.tiny\",\"format\":\"tiny v2\",\"namespaces\":[\"official\",\"intermediary\",\"named\"]"
        json shouldContain "{\"kind\":\"method\",\"ref\":\"net.minecraft.entity.Entity#tick()\",\"names\":["
        json shouldContain "{\"namespace\":\"intermediary\",\"name\":\"net.minecraft.class_1297#method_5773()\",\"descriptor\":\"()V\"}"
    }

    @Test
    fun `parameter text from descriptors`() {
        MappingLookup.parameterText("()V") shouldBe ""
        MappingLookup.parameterText("(IJ[[Ljava/lang/String;Z)V") shouldBe "int, long, java.lang.String[][], boolean"
        MappingLookup.parameterText("(BCSFD)V") shouldBe "byte, char, short, float, double"
        MappingLookup.parameterText("I") shouldBe "I"
        MappingLookup.parameterText("(I") shouldBe "(I"
        MappingLookup.parameterText("(Ljava/lang)V") shouldBe "(Ljava/lang)V"
        MappingLookup.parameterText("(V)V") shouldBe "(V)V"
        MappingLookup.parameterText("(Q)V") shouldBe "(Q)V"
        MappingLookup.parameterText("([)V") shouldBe "([)V"
    }
}

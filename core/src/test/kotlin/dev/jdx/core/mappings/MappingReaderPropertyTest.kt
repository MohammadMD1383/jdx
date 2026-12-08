package dev.jdx.core.mappings

import dev.jdx.core.gen.JDX_PROPERTY_ITERATIONS
import io.kotest.property.Arb
import io.kotest.property.arbitrary.Codepoint
import io.kotest.property.arbitrary.az
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.orNull
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test

/**
 * Generative laws for the mapping readers (issue #230, TESTING.md §4/§7):
 * Tiny v2 round trip (parse(print(table)) == table) and fault injection
 * (damaged input never throws, whatever the format).
 */
class MappingReaderPropertyTest {

    private fun arbName(): Arb<String> =
        Arb.bind(
            Arb.string(1..8, Codepoint.az()),
            Arb.element("", "\t", "\\", "\n", "_1", "/x", "\$y", "\r", "\u0000"),
        ) { stem, tail -> stem + tail }

    private fun arbTable(): Arb<MappingTable> =
        Arb.bind(Arb.int(2..4), Arb.list(arbClassSeed(), 0..5)) { n, seeds ->
            MappingTable(
                format = MappingFormat.TINY_V2,
                namespaces = (0 until n).map { "ns$it" },
                classes = seeds.map { seed -> seed(n) },
            )
        }

    private fun arbMemberSeed(): Arb<(Int) -> MappedMember> =
        Arb.bind(
            Arb.element(MemberKind.FIELD, MemberKind.METHOD),
            Arb.element("I", "()V", "(La;[J)Lb\$c;", "Ljava/lang/String;"),
            arbName(),
            Arb.list(arbName().orNull(0.3), 3..3),
        ) { kind, desc, first, rest ->
            { n: Int -> MappedMember(kind, desc, listOf(first) + rest.take(n - 1)) }
        }

    private fun arbClassSeed(): Arb<(Int) -> MappedClass> =
        Arb.bind(
            arbName(),
            Arb.list(arbName().orNull(0.3), 3..3),
            Arb.list(arbMemberSeed(), 0..4),
        ) { first, rest, members ->
            { n: Int ->
                val built = members.map { it(n) }
                MappedClass(
                    names = listOf(first) + rest.take(n - 1),
                    fields = built.filter { it.kind == MemberKind.FIELD }.distinct(),
                    methods = built.filter { it.kind == MemberKind.METHOD }.distinct(),
                )
            }
        }

    @Test
    fun `tiny v2 round trip parse(print(table)) == table`(): Unit = runBlocking {
        checkAll(JDX_PROPERTY_ITERATIONS, arbTable()) { table ->
            val printed = TinyV2Writer.write(table)
            val parsed = MappingReader.parse(printed)
            assert(parsed == MappingParseResult.Ok(table)) { "round trip failed for:\n$printed\n-> $parsed" }
        }
    }

    @Test
    fun `damaged mapping text never throws`(): Unit = runBlocking {
        val samples = listOf(
            TINY_V2_SAMPLE, PROGUARD_SAMPLE, tabs("v1|a|b|c", "CLASS|a|b|c", "FIELD|a|I|x|y|z"),
            SRG_SAMPLE, TSRG_V1_SAMPLE, TSRG_V2_SAMPLE,
        )
        val junk = listOf("", "\t", "\n", "\r", " -> ", ":", "(", ")", ";", "L", "[", "\\", "c\t", "#", "1:2:")
        checkAll(
            JDX_PROPERTY_ITERATIONS,
            Arb.element(samples),
            Arb.list(Arb.bind(Arb.int(0..2000), Arb.int(0..5), Arb.element(junk)) { at, cut, text -> Triple(at, cut, text) }, 1..6),
        ) { sample, edits ->
            var text = sample
            for ((at, cut, insert) in edits) {
                val i = at % (text.length + 1)
                text = text.substring(0, i) + insert + text.substring((i + cut).coerceAtMost(text.length))
            }
            when (val result = MappingReader.parse(text)) {
                is MappingParseResult.Ok -> {
                    val table = result.table
                    for (cls in table.classes) {
                        assert(cls.names.size == table.namespaces.size && cls.names[0] != null) { "bad class $cls" }
                        for (m in cls.fields + cls.methods) assert(m.names.size == table.namespaces.size && m.names[0] != null) { "bad member $m" }
                    }
                    for (ns in table.namespaces.indices) {
                        for (cls in table.classes) {
                            for (m in cls.fields + cls.methods) {
                                table.remapDescriptor(m.descriptor, ns)
                                MappingLookup.parameterText(m.descriptor)
                            }
                        }
                    }
                    MappingLookup.lookup(table, "f", "a")
                    MappingLookup.lookup(table, "f", "a#b(")
                }
                is MappingParseResult.Unrecognized -> Unit
            }
        }
    }
}

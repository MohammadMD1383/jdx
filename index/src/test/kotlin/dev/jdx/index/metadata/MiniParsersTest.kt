package dev.jdx.index.metadata

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test

/** The two dependency-free readers behind `resources --check` (issue #179). */
class MiniParsersTest {

    @Test
    fun `json parses objects arrays numbers and escapes`() {
        val v = MiniJson.parse("""{"a":[1,2.5,true,null,"x\n\u0041"],"b":{"c":-3}}""") as Map<*, *>
        (v["a"] as List<*>) shouldBe listOf(1L, 2.5, true, null, "x\nA")
        ((v["b"] as Map<*, *>)["c"]) shouldBe -3L
    }

    @Test
    fun `json rejects trailing comma, trailing data, bad escape and reports a position`() {
        shouldThrow<MiniJson.JsonError> { MiniJson.parse("""{"a":1,}""") }
        shouldThrow<MiniJson.JsonError> { MiniJson.parse("""{"a":1} x""") }
        shouldThrow<MiniJson.JsonError> { MiniJson.parse("\"\\q\"") }
        shouldThrow<MiniJson.JsonError> { MiniJson.parse("{\"a\":\n  tru}") }.message shouldContain "line 2"
        shouldThrow<MiniJson.JsonError> { MiniJson.parse("") }
    }

    @Test
    fun `json refuses runaway nesting instead of overflowing the stack`() {
        shouldThrow<MiniJson.JsonError> { MiniJson.parse("[".repeat(10_000)) }
    }

    @Test
    fun `toml reads tables, arrays of tables, strings and numbers`() {
        val toml = MiniToml.parse(
            """
            modLoader = "javafml"  # comment
            loaderVersion = '[47,)'
            n = 0x1F
            f = 1e3
            ok = true
            list = [
              "a", # one
              "b",
            ]
            [[mods]]
            modId = "examplemod"
            [[dependencies.examplemod]]
            modId = "forge"
            mandatory = true
            [meta]
            inline = { a = 1, b = "x" }
            text = ${"\"\"\""}
            line one
            line two${"\"\"\""}
            """.trimIndent(),
        )
        toml["modLoader"] shouldBe "javafml"
        toml["loaderVersion"] shouldBe "[47,)"
        toml["n"] shouldBe 31L
        toml["list"] shouldBe listOf("a", "b")
        ((toml["mods"] as List<*>)[0] as Map<*, *>)["modId"] shouldBe "examplemod"
        val dep = ((toml["dependencies"] as Map<*, *>)["examplemod"] as List<*>)[0] as Map<*, *>
        dep["mandatory"] shouldBe true
        val meta = toml["meta"] as Map<*, *>
        (meta["inline"] as Map<*, *>)["b"] shouldBe "x"
        meta["text"] shouldBe "line one\nline two"
    }

    @Test
    fun `toml rejects duplicate keys, reopened tables and junk after a value`() {
        shouldThrow<MiniToml.TomlError> { MiniToml.parse("a = 1\na = 2") }.message shouldContain "line 2"
        shouldThrow<MiniToml.TomlError> { MiniToml.parse("[t]\n[t]") }
        shouldThrow<MiniToml.TomlError> { MiniToml.parse("a = 1 2") }
        shouldThrow<MiniToml.TomlError> { MiniToml.parse("a = \"unterminated") }
        shouldThrow<MiniToml.TomlError> { MiniToml.parse("a =") }
        shouldThrow<MiniToml.TomlError> { MiniToml.parse("a = [1, 2") }
        shouldThrow<MiniToml.TomlError> { MiniToml.parse("a = bareword") }
    }

    @Test
    fun `toml accepts dates and refuses runaway nesting`() {
        MiniToml.parse("d = 1979-05-27T07:32:00Z\ne = 1979-05-27 07:32:00\n")["d"] shouldBe MiniToml.TomlDate("1979-05-27T07:32:00Z")
        shouldThrow<MiniToml.TomlError> { MiniToml.parse("a = " + "[".repeat(10_000)) }
    }

    @Test
    fun `hostile input only ever surfaces as a finding, never an exception`() {
        val random = java.util.Random(179)
        val alphabet = "{}[]\",:=#.'\\\n \t0123456789abtrueflsn-+eE\u00e9"
        val ctx = MetadataChecker.Context(classExists = { false }, resourceExists = { false }, modIds = emptySet())
        repeat(2_000) {
            val text = String(CharArray(random.nextInt(60)) { alphabet[random.nextInt(alphabet.length)] })
            for (kind in MetadataChecker.Kind.entries) {
                MetadataChecker.check(kind, text.toByteArray(), ctx)
            }
        }
        MetadataChecker.check(MetadataChecker.Kind.FABRIC, byteArrayOf(0xFF.toByte(), 0xFE.toByte()), ctx)
            .single().message shouldContain "UTF-8"
    }
}

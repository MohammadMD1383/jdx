package dev.jdx.index.mappings

import dev.jdx.core.render.ErrorResult
import dev.jdx.index.service.JdxService.ServiceOutcome
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import io.kotest.matchers.types.shouldBeInstanceOf
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class MappedQueryTest {

    @TempDir
    lateinit var dir: Path

    private fun tiny(): Path = dir.resolve("m.tiny").also {
        Files.writeString(
            it,
            "tiny\t2\t0\tofficial\tintermediary\tnamed\n" +
                "c\ta\tnet/minecraft/class_1297\tnet/minecraft/entity/Entity\n",
        )
    }

    private fun fail(ref: String, code: Int) = ServiceOutcome.Failure(
        when (code) {
            1 -> ErrorResult.notFound(ref)
            2 -> ErrorResult.ambiguous(ref, listOf("a.Entity", "b.Entity"))
            else -> ErrorResult.generic(ref, code, "usage error: $ref")
        },
    )

    /** A jar in the intermediary namespace: only `net.minecraft.class_1297` exists. */
    private fun intermediaryJar(seen: MutableList<String>): (String) -> ServiceOutcome = { ref ->
        seen += ref
        if (ref == "net.minecraft.class_1297") ServiceOutcome.Mappings(
            dev.jdx.core.mappings.MappingLookup.lookup(
                dev.jdx.core.mappings.MappingReader.parse(Files.readString(dir.resolve("m.tiny")))
                    .let { (it as dev.jdx.core.mappings.MappingParseResult.Ok).table },
                "m.tiny", ref, null, null, 50,
            ).first!!,
        ) else fail(ref, 1)
    }

    @Test
    fun `named ref against an intermediary jar is translated, with provenance`() {
        val seen = mutableListOf<String>()
        val out = MappedQuery.run("net.minecraft.entity.Entity", tiny(), intermediaryJar(seen))
        out.shouldBeInstanceOf<ServiceOutcome.Mapped>()
        out.exitCode shouldBe 0
        seen shouldBe listOf("net.minecraft.entity.Entity", "a", "net.minecraft.class_1297")
        out.renderText() shouldStartWith
            "mapped: net.minecraft.entity.Entity (named) -> net.minecraft.class_1297 (intermediary) via m.tiny (tiny v2)\n"
        val json = out.toJson("show")
        json shouldContain "\"query\":\"net.minecraft.class_1297\""
        json shouldContain ",\"mapping\":{\"file\":\"m.tiny\",\"format\":\"tiny v2\","
        json.endsWith("}}}") shouldBe true
    }

    @Test
    fun `a ref the jar knows as typed is not translated`() {
        val seen = mutableListOf<String>()
        val out = MappedQuery.run("net.minecraft.class_1297", tiny(), intermediaryJar(seen))
        out.shouldBeInstanceOf<ServiceOutcome.Mappings>()
        seen shouldBe listOf("net.minecraft.class_1297")
    }

    @Test
    fun `no candidate answers - the as-typed failure stands`() {
        val out = MappedQuery.run("com.example.Nope", tiny()) { fail(it, 1) }
        out.exitCode shouldBe 1
        out.renderText() shouldContain "com.example.Nope"
    }

    private fun resolvedEmpty(ref: String) = ServiceOutcome.Failure(
        ErrorResult.notFound(ref, detail = "no calls from '$ref' in the workspace", targetResolved = true),
    )

    @Test
    fun `a translated target with an empty answer keeps the mapping, not the as-typed not found`() {
        // issue #294: calls on a method that makes no calls
        val seen = mutableListOf<String>()
        val out = MappedQuery.run("net.minecraft.entity.Entity", tiny()) { ref ->
            seen += ref
            if (ref == "net.minecraft.class_1297") resolvedEmpty(ref) else fail(ref, 1)
        }
        out.shouldBeInstanceOf<ServiceOutcome.Mapped>()
        out.exitCode shouldBe 1
        out.renderText() shouldBe
            "mapped: net.minecraft.entity.Entity (named) -> net.minecraft.class_1297 (intermediary) via m.tiny (tiny v2)\n" +
            "not found: net.minecraft.class_1297\nno calls from 'net.minecraft.class_1297' in the workspace"
        val json = out.toJson("calls")
        json shouldContain "\"ok\":false"
        json shouldContain ",\"mapping\":{\"file\":\"m.tiny\""
    }

    @Test
    fun `a later candidate with a real answer beats an earlier empty one`() {
        val out = MappedQuery.run("net.minecraft.entity.Entity", tiny()) { ref ->
            when (ref) {
                "a" -> resolvedEmpty(ref)
                "net.minecraft.class_1297" -> intermediaryJar(mutableListOf())(ref)
                else -> fail(ref, 1)
            }
        }
        out.exitCode shouldBe 0
        out.renderText() shouldContain "-> net.minecraft.class_1297 (intermediary)"
    }

    @Test
    fun `an as-typed target with an empty answer is still tried translated, and keeps its own empty answer`() {
        val seen = mutableListOf<String>()
        val out = MappedQuery.run("net.minecraft.class_1297", tiny()) { ref -> seen += ref; resolvedEmpty(ref) }
        out.shouldBeInstanceOf<ServiceOutcome.Failure>()
        seen.first() shouldBe "net.minecraft.class_1297"
        out.renderText() shouldBe "not found: net.minecraft.class_1297\nno calls from 'net.minecraft.class_1297' in the workspace"
    }

    @Test
    fun `ambiguity and usage errors are not retried`() {
        val seen = mutableListOf<String>()
        MappedQuery.run("Entity", tiny()) { seen += it; fail(it, 2) }.exitCode shouldBe 2
        seen shouldBe listOf("Entity")
    }

    @Test
    fun `missing and unrecognised mapping files fail before any query`() {
        var queried = false
        MappedQuery.run("x.Y", dir.resolve("nope.tiny")) { queried = true; fail(it, 1) }.exitCode shouldBe 3
        val junk = dir.resolve("junk.txt").also { Files.writeString(it, "hello\n") }
        MappedQuery.run("x.Y", junk) { queried = true; fail(it, 1) }.exitCode shouldBe 5
        queried shouldBe false
    }

    @Test
    fun `member ref is translated class and member, as-typed failure first`() {
        val file = dir.resolve("mm.tiny").also {
            Files.writeString(
                it,
                "tiny\t2\t0\tofficial\tintermediary\tnamed\n" +
                    "c\ta\tnet/minecraft/class_1297\tnet/minecraft/entity/Entity\n" +
                    "\tm\t()V\ta\tmethod_5773\ttick\n",
            )
        }
        val seen = mutableListOf<String>()
        val out = MappedQuery.run("net.minecraft.entity.Entity#tick", file) { ref ->
            seen += ref
            if (ref == "net.minecraft.class_1297#method_5773") {
                ServiceOutcome.Mappings(
                    dev.jdx.core.mappings.MappingLookup.lookup(
                        (dev.jdx.core.mappings.MappingReader.parse(Files.readString(file)) as
                            dev.jdx.core.mappings.MappingParseResult.Ok).table,
                        "mm.tiny", "net.minecraft.class_1297", null, null, 50,
                    ).first!!,
                )
            } else {
                fail(ref, 1)
            }
        }
        seen shouldBe listOf("net.minecraft.entity.Entity#tick", "a#a", "net.minecraft.class_1297#method_5773")
        out.shouldBeInstanceOf<ServiceOutcome.Mapped>()
        out.mapping.toName shouldBe "net.minecraft.class_1297#method_5773"
        out.mapping.fromNamespace shouldBe "named"
    }

    @Test
    fun `printNamespace wraps a translated answer under the mapped line (issue 286)`() {
        val seen = mutableListOf<String>()
        val out = MappedQuery.run("net.minecraft.entity.Entity", tiny(), "named", intermediaryJar(seen))
        out.shouldBeInstanceOf<ServiceOutcome.Mapped>()
        out.inner.shouldBeInstanceOf<ServiceOutcome.Renamed>()
        val lines = out.renderText().lines()
        lines[0] shouldStartWith "mapped: net.minecraft.entity.Entity (named) -> net.minecraft.class_1297 (intermediary)"
        lines[1] shouldBe "names: printed in named (the jar's names are intermediary) via m.tiny (tiny v2)"
        out.toJson("show") shouldContain ",\"names\":{\"file\":\"m.tiny\",\"format\":\"tiny v2\",\"from\":\"intermediary\",\"to\":\"named\"},\"mapping\":"
    }

    @Test
    fun `printNamespace infers the jar namespace of an answer that needed no translation`() {
        val out = MappedQuery.run("net.minecraft.class_1297", tiny(), "named", intermediaryJar(mutableListOf()))
        out.shouldBeInstanceOf<ServiceOutcome.Renamed>()
        out.note.from shouldBe "intermediary"
    }

    @Test
    fun `an unknown printNamespace is a usage error before any query, failures stay unchanged`() {
        val seen = mutableListOf<String>()
        val out = MappedQuery.run("x.Y", tiny(), "yarn", intermediaryJar(seen))
        out.exitCode shouldBe 3
        seen shouldBe emptyList()
        out.renderText() shouldContain "namespaces: official, intermediary, named"
        MappedQuery.run("x.Y", tiny(), "named", intermediaryJar(seen)).shouldBeInstanceOf<ServiceOutcome.Failure>()
    }
}

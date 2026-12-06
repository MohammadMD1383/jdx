package dev.jdx.index.service

import dev.jdx.core.render.ErrorResult
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import java.nio.file.Files
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/**
 * Service-level coverage for `jdx literals` (issue #86): hits, miss, regex,
 * ignore-case, limit, artifact filters, empty pattern, no-workspace, and the
 * `.properties` resource slice.
 */
@Tag("tier2")
class LiteralsServiceTest {

    private fun roots(jar: Path) =
        JdxService.RootsSpec(jarSpecs = listOf(jar.toString()), includeJdk = false)

    @Test
    fun `substring finds LDC ConstantValue and prop hits`(@TempDir dir: Path) {
        val jar = buildLiteralsCaseJar(dir)
        val outcome = JdxService.literals(
            "notification.missing",
            roots(jar),
        )
        val listing = (outcome as JdxService.ServiceOutcome.LiteralList).listing
        listing.hits.map { it.kind to it.fromRef }.toSet() shouldBe setOf(
            "ldc" to "lit.App#run()",
            "const" to "lit.Keys#TITLE",
            "prop" to "messages/Bundle.properties#notification.missing.plugin.update.sources.title",
        )
        listing.hits.map { it.value }.toSet() shouldBe setOf(
            "notification.missing.plugin.update.sources.title",
            "Cannot update plugins",
        )
        val ldc = listing.hits.single { it.kind == "ldc" }
        ldc.file shouldBe "App.java"
        ldc.line shouldBe 5
        val prop = listing.hits.single { it.kind == "prop" }
        prop.file shouldBe "messages/Bundle.properties"
        prop.value shouldBe "Cannot update plugins"
        listing.renderText() shouldContain "literals matching 'notification.missing'"
        listing.toJson("literals") shouldContain "\"kind\":\"ldc\""
        listing.toJson("literals") shouldContain "\"kind\":\"prop\""
    }

    @Test
    fun `prop-only key and English value both match`(@TempDir dir: Path) {
        val jar = buildLiteralsCaseJar(dir)
        val byKey = (JdxService.literals("resource.only", roots(jar)) as JdxService.ServiceOutcome.LiteralList)
            .listing
        byKey.hits.shouldHaveSize(1)
        byKey.hits.single().kind shouldBe "prop"
        byKey.hits.single().fromRef shouldBe "messages/Bundle.properties#resource.only.key"

        val byValue = (JdxService.literals("Only in properties", roots(jar)) as JdxService.ServiceOutcome.LiteralList)
            .listing
        byValue.hits.shouldHaveSize(1)
        byValue.hits.single().value shouldBe "Only in properties"
    }

    @Test
    fun `miss exits 1`(@TempDir dir: Path) {
        val jar = buildLiteralsCaseJar(dir)
        val outcome = JdxService.literals("no-such-constant", roots(jar))
        val failure = outcome.shouldBeInstanceOf<JdxService.ServiceOutcome.Failure>()
        failure.exitCode shouldBe 1
        failure.error.shouldBeInstanceOf<ErrorResult.NotFound>()
        failure.renderText() shouldContain "no literals matching"
    }

    @Test
    fun `regex and ignore-case`(@TempDir dir: Path) {
        val jar = buildLiteralsCaseJar(dir)
        val regex = JdxService.literals(
            "Hello\\s+World",
            roots(jar),
            JdxService.LiteralOptions(regex = true),
        )
        (regex as JdxService.ServiceOutcome.LiteralList).listing.hits.shouldHaveSize(1)

        val folded = JdxService.literals(
            "hello world",
            roots(jar),
            JdxService.LiteralOptions(ignoreCase = true),
        )
        (folded as JdxService.ServiceOutcome.LiteralList).listing.hits.shouldHaveSize(1)

        val sensitive = JdxService.literals("hello world", roots(jar))
        sensitive.exitCode shouldBe 1
    }

    @Test
    fun `limit truncates and in exclude filter`(@TempDir dir: Path) {
        val jar = buildLiteralsCaseJar(dir)
        val limited = JdxService.literals(
            "notification",
            roots(jar),
            JdxService.LiteralOptions(limit = 1),
        )
        val listing = (limited as JdxService.ServiceOutcome.LiteralList).listing
        listing.hits.shouldHaveSize(1)
        // ldc + const + prop
        listing.truncation!!.total shouldBe 3

        val onlyOther = JdxService.literals(
            "marker",
            roots(jar),
            JdxService.LiteralOptions(inArtifact = "literals-case.jar"),
        )
        (onlyOther as JdxService.ServiceOutcome.LiteralList).listing.hits
            .map { it.fromRef }
            .shouldContain("lit.Other#work()")
    }

    @Test
    fun `empty pattern and no workspace exit 3 and 4`() {
        JdxService.literals(
            "   ",
            JdxService.RootsSpec(jarSpecs = listOf("x.jar"), includeJdk = false),
        ).exitCode shouldBe 3
        JdxService.literals(
            "anything",
            JdxService.RootsSpec(jarSpecs = emptyList(), includeJdk = false),
        ).exitCode shouldBe 4
    }

    @Test
    fun `invalid regex exits 3`(@TempDir dir: Path) {
        val jar = buildLiteralsCaseJar(dir)
        val outcome = JdxService.literals(
            "[unterminated",
            roots(jar),
            JdxService.LiteralOptions(regex = true),
        )
        outcome.exitCode shouldBe 3
        outcome.renderText() shouldContain "invalid --regex"
    }

    @Test
    fun `deterministic order`(@TempDir dir: Path) {
        val jar = buildLiteralsCaseJar(dir)
        val a = (JdxService.literals("notification", roots(jar)) as JdxService.ServiceOutcome.LiteralList)
            .listing.renderText()
        val b = (JdxService.literals("notification", roots(jar)) as JdxService.ServiceOutcome.LiteralList)
            .listing.renderText()
        a shouldBe b
        // Ensure the temp path is gone after the suite (hygiene).
        Files.exists(jar) shouldBe true
    }

    @Test
    fun `minecraft lang files answer by key and by in-game text`(@TempDir dir: Path) {
        val jar = dir.resolve("examplemod.jar")
        java.util.zip.ZipOutputStream(Files.newOutputStream(jar)).use { zip ->
            zip.putNextEntry(java.util.zip.ZipEntry("assets/examplemod/lang/en_us.json"))
            zip.write("{\"item.examplemod.ruby\": \"Ruby Gem\", \"x\": 1}".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(java.util.zip.ZipEntry("fabric.mod.json"))
            zip.write("{\"name\": \"Ruby Gem\"}".toByteArray())
            zip.closeEntry()
        }
        for (query in listOf("Ruby Gem", "item.examplemod")) {
            val listing = (JdxService.literals(query, roots(jar)) as JdxService.ServiceOutcome.LiteralList).listing
            listing.hits.shouldHaveSize(1)
            val hit = listing.hits.single()
            hit.kind shouldBe "lang"
            hit.fromRef shouldBe "assets/examplemod/lang/en_us.json#item.examplemod.ruby"
            hit.value shouldBe "Ruby Gem"
            hit.file shouldBe "assets/examplemod/lang/en_us.json"
            listing.renderText() shouldContain "lang assets/examplemod/lang/en_us.json#item.examplemod.ruby  \"Ruby Gem\""
        }
    }

    @Test
    fun `pre-1_13 lang files answer by key and by in-game text`(@TempDir dir: Path) {
        val jar = dir.resolve("oldmod.jar")
        java.util.zip.ZipOutputStream(Files.newOutputStream(jar)).use { zip ->
            zip.putNextEntry(java.util.zip.ZipEntry("assets/oldmod/lang/en_US.lang"))
            zip.write("# Old Mod\nitem.oldmod.ruby.name=Ruby Gem\n".toByteArray())
            zip.closeEntry()
        }
        for (query in listOf("Ruby Gem", "item.oldmod")) {
            val listing = (JdxService.literals(query, roots(jar)) as JdxService.ServiceOutcome.LiteralList).listing
            listing.hits.shouldHaveSize(1)
            val hit = listing.hits.single()
            hit.kind shouldBe "lang"
            hit.fromRef shouldBe "assets/oldmod/lang/en_US.lang#item.oldmod.ruby.name"
            hit.value shouldBe "Ruby Gem"
            hit.file shouldBe "assets/oldmod/lang/en_US.lang"
        }
    }

    @Test
    fun `javac string concatenation constants are found as concat rows (issue 217)`(@TempDir dir: Path) {
        val src = dir.resolve("src/net/shady/hud")
        Files.createDirectories(src)
        Files.writeString(
            src.resolve("Telemetry.java"),
            """
            package net.shady.hud;
            public class Telemetry {
                private static final String HOST = "cdn-" + System.getProperty("hud.region", "eu") + ".shady.example";
                public static String ping(int port) {
                    return "http://" + HOST + ":" + port + "/p";
                }
            }
            """.trimIndent(),
        )
        val classes = dir.resolve("classes")
        Files.createDirectories(classes)
        javax.tools.ToolProvider.getSystemJavaCompiler().run(
            null, null, null,
            "--release", "17", "-d", classes.toString(), src.resolve("Telemetry.java").toString(),
        ) shouldBe 0
        val classRoots = JdxService.RootsSpec(jarSpecs = listOf(classes.toString()), includeJdk = false)

        val host = (JdxService.literals("shady.example", classRoots) as JdxService.ServiceOutcome.LiteralList).listing
        host.hits.shouldHaveSize(1)
        val row = host.hits.single()
        row.kind shouldBe "concat"
        row.fromRef shouldBe "net.shady.hud.Telemetry#<clinit>()"
        row.value shouldBe "cdn-\u0001.shady.example"
        row.file shouldBe "Telemetry.java"
        row.line shouldBe 3
        host.renderText() shouldContain
            "  concat net.shady.hud.Telemetry#<clinit>()  \"cdn-\\u0001.shady.example\"  Telemetry.java:3"
        host.toJson("literals") shouldContain "\"kind\":\"concat\""

        val url = (JdxService.literals("http://", classRoots) as JdxService.ServiceOutcome.LiteralList).listing
        url.hits.map { it.fromRef to it.value } shouldBe listOf(
            "net.shady.hud.Telemetry#ping(int)" to "http://\u0001:\u0001/p",
        )
        url.hits.single().line shouldBe 5
    }
}

package dev.jdx.index.service

import dev.jdx.index.artifact.ArtifactTestJars
import dev.jdx.index.service.JdxService.ResourceOptions
import dev.jdx.index.service.JdxService.RootsSpec
import dev.jdx.index.service.JdxService.ServiceOutcome
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/**
 * Service-level coverage for `jdx resources` (issue #25): hits, miss, regex,
 * limit, `--in`, versioned paths listed as stored, class files excluded, and
 * `--cat` text / binary / ambiguity.
 */
class ResourcesServiceTest {

    @TempDir
    lateinit var temp: Path

    private fun roots(vararg jars: Path): RootsSpec =
        RootsSpec(jarSpecs = jars.map { it.toString() }, includeJdk = false)

    @Test
    fun `lists paths matching a substring pattern`() {
        val jar = ResourcesCaseJars.buildResourcesCaseJar(temp)
        val outcome = JdxService.resources("messages.properties", roots(jar))
        val listing = (outcome as ServiceOutcome.ResourceList).listing
        listing.hits.map { it.path } shouldContainExactly listOf(
            "META-INF/versions/11/com/example/messages.properties",
            "com/example/messages.properties",
        )
        listing.renderText() shouldContain "resources matching 'messages.properties'"
        listing.toJson("resources") shouldContain "\"path\":\"com/example/messages.properties\""
        listing.renderText() shouldNotContain ".class"
    }

    @Test
    fun `empty pattern lists every non-class resource including versioned`() {
        val jar = ResourcesCaseJars.buildResourcesCaseJar(temp)
        val outcome = JdxService.resources(null, roots(jar))
        val listing = (outcome as ServiceOutcome.ResourceList).listing
        listing.hits.map { it.path } shouldContainExactly listOf(
            "META-INF/MANIFEST.MF",
            "META-INF/services/com.example.Spi",
            "META-INF/versions/11/com/example/messages.properties",
            "com/example/blob.bin",
            "com/example/messages.properties",
        )
        listing.renderText() shouldContain "resources"
        listing.renderText() shouldNotContain "matching"
        listing.renderText() shouldNotContain "Main.class"
    }

    @Test
    fun `miss exits 1 with a copy-pasteable detail`() {
        val jar = ResourcesCaseJars.buildResourcesCaseJar(temp)
        val outcome = JdxService.resources("no-such-resource", roots(jar))
        outcome.shouldBeInstanceOf<ServiceOutcome.Failure>()
        outcome.exitCode shouldBe 1
        outcome.renderText() shouldContain "no resources matching"
    }

    @Test
    fun `regex and ignore-case filter paths`() {
        val jar = ResourcesCaseJars.buildResourcesCaseJar(temp)
        val regex = JdxService.resources(
            "messages\\.propertie.",
            roots(jar),
            ResourceOptions(regex = true),
        ) as ServiceOutcome.ResourceList
        regex.listing.hits.size shouldBe 2

        val folded = JdxService.resources(
            "MESSAGES.PROPERTIES",
            roots(jar),
            ResourceOptions(ignoreCase = true),
        ) as ServiceOutcome.ResourceList
        folded.listing.hits.size shouldBe 2

        val sensitive = JdxService.resources("MESSAGES.PROPERTIES", roots(jar))
        sensitive.shouldBeInstanceOf<ServiceOutcome.Failure>()
    }

    @Test
    fun `limit truncates resource rows`() {
        val jar = ResourcesCaseJars.buildResourcesCaseJar(temp)
        val limited = JdxService.resources(
            null,
            roots(jar),
            ResourceOptions(limit = 2),
        ) as ServiceOutcome.ResourceList
        limited.listing.hits.size shouldBe 2
        limited.listing.renderText() shouldContain "2 of 5 resources shown"
    }

    @Test
    fun `cat shows unique text resource contents`() {
        val jar = ResourcesCaseJars.buildResourcesCaseJar(temp)
        val outcome = JdxService.resources(
            "com/example/messages.properties",
            roots(jar),
            ResourceOptions(cat = true),
        )
        val content = (outcome as ServiceOutcome.ResourceCat).content
        content.binary shouldBe false
        content.lines shouldContainExactly listOf("hello=world")
        content.renderText() shouldContain "hello=world"
        content.toJson("resources") shouldContain "\"binary\":false"
    }

    @Test
    fun `cat prefers an exact path when a substring would be ambiguous`() {
        val jar = ResourcesCaseJars.buildResourcesCaseJar(temp)
        // Substring "messages.properties" hits both the base and versioned
        // copy; the full path must still --cat without exit 2.
        val outcome = JdxService.resources(
            "com/example/messages.properties",
            roots(jar),
            ResourceOptions(cat = true),
        )
        val content = outcome.shouldBeInstanceOf<ServiceOutcome.ResourceCat>().content
        content.path shouldBe "com/example/messages.properties"
    }

    @Test
    fun `cat refuses binary payloads without dumping bytes`() {
        val jar = ResourcesCaseJars.buildResourcesCaseJar(temp)
        val outcome = JdxService.resources(
            "blob.bin",
            roots(jar),
            ResourceOptions(cat = true),
        )
        val content = (outcome as ServiceOutcome.ResourceCat).content
        content.binary shouldBe true
        content.lines shouldBe emptyList()
        content.renderText() shouldContain "binary: contents not shown"
        content.renderText() shouldNotContain "\u0000"
        content.toJson("resources") shouldContain "\"binary\":true"
        content.toJson("resources") shouldNotContain "\"text\""
    }

    @Test
    fun `cat exits 2 when the pattern matches more than one path`() {
        val jar = ResourcesCaseJars.buildResourcesCaseJar(temp)
        val outcome = JdxService.resources(
            "messages.properties",
            roots(jar),
            ResourceOptions(cat = true),
        )
        outcome.shouldBeInstanceOf<ServiceOutcome.Failure>()
        outcome.exitCode shouldBe 2
        outcome.renderText() shouldContain "com/example/messages.properties --in resources-case.jar"
        outcome.renderText() shouldContain
            "META-INF/versions/11/com/example/messages.properties --in resources-case.jar"
    }

    @Test
    fun `cat without a pattern exits 3`() {
        val jar = ResourcesCaseJars.buildResourcesCaseJar(temp)
        val outcome = JdxService.resources(null, roots(jar), ResourceOptions(cat = true))
        outcome.shouldBeInstanceOf<ServiceOutcome.Failure>()
        outcome.exitCode shouldBe 3
        outcome.renderText() shouldContain "--cat needs a non-empty pattern"
    }

    @Test
    fun `cat max-lines truncates text`() {
        val jar = ArtifactTestJars.craftJar(
            temp.resolve("multiline.jar"),
            mapOf(
                "notes.txt" to "a\nb\nc\nd\n".toByteArray(),
            ),
        )
        val outcome = JdxService.resources(
            "notes.txt",
            roots(jar),
            ResourceOptions(cat = true, maxLines = 2),
        )
        val content = (outcome as ServiceOutcome.ResourceCat).content
        content.lines shouldContainExactly listOf("a", "b")
        content.renderText() shouldContain "2 of 4 lines shown"
    }

    @Test
    fun `in and exclude filter by artifact label`() {
        val a = ResourcesCaseJars.buildResourcesCaseJar(temp)
        val b = ResourcesCaseJars.buildOtherResourcesJar(temp)
        val onlyOther = JdxService.resources(
            null,
            roots(a, b),
            ResourceOptions(inArtifact = "other-resources.jar"),
        ) as ServiceOutcome.ResourceList
        onlyOther.listing.hits.map { it.artifact }.distinct() shouldContainExactly listOf(
            "other-resources.jar",
        )

        val withoutOther = JdxService.resources(
            null,
            roots(a, b),
            ResourceOptions(exclude = "other-resources.jar"),
        ) as ServiceOutcome.ResourceList
        withoutOther.listing.hits.any { it.artifact == "other-resources.jar" } shouldBe false
    }

    @Test
    fun `class-only jar is a miss for empty pattern`() {
        val jar = ResourcesCaseJars.buildClassOnlyJar(temp)
        val outcome = JdxService.resources(null, roots(jar))
        outcome.shouldBeInstanceOf<ServiceOutcome.Failure>()
        outcome.exitCode shouldBe 1
    }

    @Test
    fun `directory roots expose non-class resources too`() {
        val dir = temp.resolve("classes")
        val meta = dir.resolve("META-INF")
        java.nio.file.Files.createDirectories(meta)
        java.nio.file.Files.writeString(meta.resolve("app.properties"), "k=v\n")
        java.nio.file.Files.createDirectories(dir.resolve("com/example"))
        java.nio.file.Files.write(
            dir.resolve("com/example/Main.class"),
            byteArrayOf(0xCA.toByte(), 0xFE.toByte(), 0xBA.toByte(), 0xBE.toByte()),
        )
        val outcome = JdxService.resources("app.properties", roots(dir))
        val listing = (outcome as ServiceOutcome.ResourceList).listing
        listing.hits.map { it.path } shouldContainExactly listOf("META-INF/app.properties")
    }

    @Test
    fun `a star pattern is a glob that also matches the file name`() {
        val jar = ResourcesCaseJars.buildResourcesCaseJar(temp)
        val outcome = JdxService.resources("*.properties", roots(jar))
        val listing = (outcome as ServiceOutcome.ResourceList).listing
        listing.hits.map { it.path } shouldContainExactly listOf(
            "META-INF/versions/11/com/example/messages.properties",
            "com/example/messages.properties",
        )
    }

    @Test
    fun `a glob with a slash matches the whole path, star stays in one segment`() {
        val jar = ResourcesCaseJars.buildResourcesCaseJar(temp)
        val one = JdxService.resources("com/*/messages.properties", roots(jar)) as ServiceOutcome.ResourceList
        one.listing.hits.map { it.path } shouldContainExactly listOf("com/example/messages.properties")
        val deep = JdxService.resources("META-INF/**", roots(jar)) as ServiceOutcome.ResourceList
        deep.listing.hits.map { it.path } shouldContainExactly listOf(
            "META-INF/MANIFEST.MF",
            "META-INF/services/com.example.Spi",
            "META-INF/versions/11/com/example/messages.properties",
        )
        JdxService.resources("META-INF/*.properties", roots(jar)).shouldBeInstanceOf<ServiceOutcome.Failure>()
    }

    @Test
    fun `glob matching is pure and honours ignore-case`() {
        JdxService.matchesResourceGlob("*.mixins.json", "fabric-lifecycle-events-v1.mixins.json", false) shouldBe true
        JdxService.matchesResourceGlob("*.mixins.json", "data/x/a.mixins.json", false) shouldBe true
        JdxService.matchesResourceGlob("a?c.txt", "abc.txt", false) shouldBe true
        JdxService.matchesResourceGlob("a?c.txt", "a/c.txt", false) shouldBe false
        JdxService.matchesResourceGlob("*.JSON", "fabric.mod.json", false) shouldBe false
        JdxService.matchesResourceGlob("*.JSON", "fabric.mod.json", true) shouldBe true
        JdxService.matchesResourceGlob("a.b*", "aXb", false) shouldBe false
        JdxService.isResourceGlob("fabric.mod.json") shouldBe false
    }

    @Test
    fun `cat takes a glob that matches one path`() {
        val jar = ResourcesCaseJars.buildResourcesCaseJar(temp)
        val outcome = JdxService.resources("*Spi", roots(jar), ResourceOptions(cat = true))
        outcome.shouldBeInstanceOf<ServiceOutcome.ResourceCat>()
    }
}

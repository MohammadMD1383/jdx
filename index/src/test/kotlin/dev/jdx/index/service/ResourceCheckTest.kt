package dev.jdx.index.service

import dev.jdx.index.artifact.ArtifactTestJars
import dev.jdx.index.asm.buildClass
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

/** `resources --check` (issue #179): findings are reported, `--cat` stays raw, nothing is fetched. */
class ResourceCheckTest {

    @TempDir
    lateinit var temp: Path

    private val check = ResourceOptions(check = true)

    private fun roots(vararg jars: Path): RootsSpec =
        RootsSpec(jarSpecs = jars.map { it.toString() }, includeJdk = false)

    private fun jar(name: String, files: Map<String, String>, classes: List<String> = emptyList()): Path =
        ArtifactTestJars.craftJar(
            temp.resolve(name),
            files.mapValues { it.value.toByteArray() } +
                classes.associate { "${it.replace('.', '/')}.class" to buildClass(it.replace('.', '/')) },
        )

    private fun report(outcome: ServiceOutcome) =
        outcome.shouldBeInstanceOf<ServiceOutcome.ResourceCheck>().report

    private val goodFabric = """
        {"schemaVersion":1,"id":"examplemod","version":"1.0.0",
         "entrypoints":{"main":["examplemod.Main"],"client":[{"value":"examplemod.Client::init"}]},
         "mixins":["examplemod.mixins.json"],
         "depends":{"fabricloader":">=0.15","minecraft":"1.20.1"}}
    """.trimIndent()

    private val goodMixins = """{"package":"examplemod.mixin","mixins":["FooMixin"],"client":["BarMixin"]}"""

    @Test
    fun `a healthy fabric mod checks clean`() {
        val mod = jar(
            "good.jar",
            mapOf("fabric.mod.json" to goodFabric, "examplemod.mixins.json" to goodMixins),
            listOf("examplemod.Main", "examplemod.Client", "examplemod.mixin.FooMixin", "examplemod.mixin.BarMixin"),
        )
        val r = report(JdxService.resources(null, roots(mod), check))
        r.totalFiles shouldBe 2
        r.totalErrors shouldBe 0
        r.totalWarnings shouldBe 0
        r.renderText() shouldContain "checked 2 metadata files: 0 errors, 0 warnings"
        r.files.map { it.path } shouldContainExactly listOf("examplemod.mixins.json", "fabric.mod.json")
    }

    @Test
    fun `missing entrypoint and mixin classes are errors that name the class`() {
        val mod = jar(
            "bad.jar",
            mapOf("fabric.mod.json" to goodFabric, "examplemod.mixins.json" to goodMixins),
            listOf("examplemod.Client"),
        )
        val r = report(JdxService.resources(null, roots(mod), check))
        val text = r.renderText()
        text shouldContain "entrypoint 'main' class examplemod.Main is not on the classpath"
        text shouldContain "mixin class examplemod.mixin.FooMixin (in 'mixins') is not on the classpath"
        text shouldContain "mixin class examplemod.mixin.BarMixin (in 'client') is not on the classpath"
        text shouldNotContain "examplemod.Client is not"
        r.totalErrors shouldBe 3
        r.toJson("resources") shouldContain "\"errors\":3"
    }

    @Test
    fun `malformed json and toml are one error with a position, and the run still succeeds`() {
        val mod = jar(
            "broken.jar",
            mapOf(
                "fabric.mod.json" to "{\"id\": \"x\",\n \"version\": }",
                "META-INF/mods.toml" to "modLoader = \"javafml\"\nmodLoader = \"again\"\n",
            ),
        )
        val outcome = JdxService.resources(null, roots(mod), check)
        outcome.exitCode shouldBe 0
        val text = report(outcome).renderText()
        text shouldContain "malformed JSON: line 2"
        text shouldContain "malformed TOML: line 2"
    }

    @Test
    fun `required fabric fields are reported`() {
        val mod = jar("empty.jar", mapOf("fabric.mod.json" to "{}"))
        val text = report(JdxService.resources(null, roots(mod), check)).renderText()
        text shouldContain "missing required field 'schemaVersion'"
        text shouldContain "missing required field 'id'"
        text shouldContain "missing required field 'version'"
    }

    @Test
    fun `forge mods toml needs its fields and warns about a dependency no jar provides`() {
        val toml = """
            modLoader = "javafml"
            loaderVersion = "[47,)"
            license = "MIT"
            [[mods]]
            modId = "examplemod"
            [[dependencies.examplemod]]
            modId = "forge"
            mandatory = true
            [[dependencies.examplemod]]
            modId = "needslib"
            mandatory = true
            [[dependencies.examplemod]]
            modId = "optionallib"
            mandatory = false
        """.trimIndent()
        val mod = jar("forge.jar", mapOf("META-INF/mods.toml" to toml))
        val alone = report(JdxService.resources(null, roots(mod), check))
        alone.totalErrors shouldBe 0
        alone.totalWarnings shouldBe 1
        alone.renderText() shouldContain "dependency 'needslib' is not provided by any opened jar"
        alone.renderText() shouldNotContain "optionallib"

        val lib = jar(
            "needslib.jar",
            mapOf(
                "META-INF/mods.toml" to """
                    modLoader = "javafml"
                    loaderVersion = "[47,)"
                    license = "MIT"
                    [[mods]]
                    modId = "needslib"
                """.trimIndent(),
            ),
        )
        val both = report(JdxService.resources(null, roots(mod, lib), check))
        both.totalWarnings shouldBe 0
        both.totalFiles shouldBe 2

        val noMods = jar("nomods.jar", mapOf("META-INF/mods.toml" to "modLoader = \"javafml\"\n"))
        val missing = report(JdxService.resources(null, roots(noMods), check)).renderText()
        missing shouldContain "missing required field 'loaderVersion'"
        missing shouldContain "missing required field 'license'"
        missing shouldContain "missing required table '[[mods]]'"
    }

    @Test
    fun `a fabric dependency provided by another jar in --jars is not flagged`() {
        val app = jar(
            "app.jar",
            mapOf("fabric.mod.json" to """{"schemaVersion":1,"id":"app","version":"1","depends":{"libmod":"*","absent":"*"}}"""),
        )
        val lib = jar(
            "lib.jar",
            mapOf("fabric.mod.json" to """{"schemaVersion":1,"id":"libmod","version":"1","provides":["libalias"]}"""),
        )
        val text = report(JdxService.resources(null, roots(app, lib), check)).renderText()
        text shouldContain "dependency 'absent' is not provided"
        text shouldNotContain "dependency 'libmod'"
    }

    @Test
    fun `a mixin config named by the mod but absent from the jar is an error`() {
        val mod = jar(
            "nomixin.jar",
            mapOf("fabric.mod.json" to goodFabric),
            listOf("examplemod.Main", "examplemod.Client"),
        )
        report(JdxService.resources(null, roots(mod), check)).renderText() shouldContain
            "mixin config 'examplemod.mixins.json' is not in this jar"
    }

    @Test
    fun `a pattern narrows which files are checked and --in picks the artifact`() {
        val a = jar("a.jar", mapOf("fabric.mod.json" to goodFabric))
        val b = jar("b.jar", mapOf("fabric.mod.json" to "{}"))
        val only = report(JdxService.resources("fabric.mod.json", roots(a, b), check.copy(inArtifact = "b.jar")))
        only.files.map { it.artifact } shouldContainExactly listOf("b.jar")
    }

    @Test
    fun `no metadata at all exits 1, and check with cat is a usage error`() {
        val plain = jar("plain.jar", mapOf("data.txt" to "x"))
        val none = JdxService.resources(null, roots(plain), check)
        none.shouldBeInstanceOf<ServiceOutcome.Failure>()
        none.exitCode shouldBe 1
        none.renderText() shouldContain "no mod metadata found"

        val both = JdxService.resources("fabric.mod.json", roots(plain), check.copy(cat = true))
        both.exitCode shouldBe 3
        both.renderText() shouldContain "--check and --cat cannot be combined"
    }

    @Test
    fun `cat stays a raw print of a malformed file`() {
        val mod = jar("raw.jar", mapOf("fabric.mod.json" to "{ not json"))
        val cat = JdxService.resources("fabric.mod.json", roots(mod), ResourceOptions(cat = true))
        cat.shouldBeInstanceOf<ServiceOutcome.ResourceCat>()
        cat.renderText() shouldContain "{ not json"
    }

    @Test
    fun `listing is unchanged without check`() {
        val mod = jar("list.jar", mapOf("fabric.mod.json" to "{}"))
        JdxService.resources(null, roots(mod)).shouldBeInstanceOf<ServiceOutcome.ResourceList>()
    }

    @Test
    fun `quilt metadata is read from quilt_loader`() {
        val mod = jar(
            "quilt.jar",
            mapOf(
                "quilt.mod.json" to """
                    {"schema_version":1,"quilt_loader":{"id":"qmod","version":"1","entrypoints":{"init":"qmod.Init"},
                     "depends":["quilt_loader",{"id":"nolib"},{"id":"opt","optional":true}]}}
                """.trimIndent(),
            ),
        )
        val text = report(JdxService.resources(null, roots(mod), check)).renderText()
        text shouldContain "entrypoint 'init' class qmod.Init is not on the classpath"
        text shouldContain "dependency 'nolib'"
        text shouldNotContain "dependency 'opt'"
    }
}

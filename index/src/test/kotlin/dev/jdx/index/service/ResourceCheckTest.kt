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
import java.io.ByteArrayOutputStream
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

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
        alone.renderText() shouldContain "dependency 'needslib' is not provided by any opened jar or nested jar"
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
                    {"schema_version":1,"quilt_loader":{"group":"com.example","id":"qmod","version":"1","entrypoints":{"init":"qmod.Init"},
                     "depends":["quilt_loader",{"id":"nolib"},{"id":"opt","optional":true}]}}
                """.trimIndent(),
            ),
        )
        val text = report(JdxService.resources(null, roots(mod), check)).renderText()
        text shouldContain "entrypoint 'init' class qmod.Init is not on the classpath"
        text shouldContain "dependency 'nolib'"
        text shouldNotContain "dependency 'opt'"
    }

    @Test
    fun `a healthy quilt mod with mixin plugin, refmap and nested jar checks clean`() {
        val mod = jar(
            "goodquilt.jar",
            mapOf(
                "quilt.mod.json" to """
                    {"schema_version":1,
                     "quilt_loader":{"group":"com.example","id":"qmod","version":"1.0.0",
                       "entrypoints":{"init":"qmod.Init","client":["qmod.Client"]},
                       "jars":["META-INF/jars/lib.jar"],
                       "depends":["org.quiltmc:quilt_loader",{"id":"minecraft","versions":">=1.20"},[{"id":"a"},{"id":"b"}]]},
                     "mixin":"qmod.mixins.json"}
                """.trimIndent(),
                "qmod.mixins.json" to """{"package":"qmod.mixin","plugin":"qmod.Plugin","refmap":"qmod-refmap.json","mixins":["FooMixin"]}""",
                "qmod-refmap.json" to "{}",
                "META-INF/jars/lib.jar" to "",
            ),
            listOf("qmod.Init", "qmod.Client", "qmod.Plugin", "qmod.mixin.FooMixin"),
        )
        val r = report(JdxService.resources(null, roots(mod), check))
        r.renderText() shouldContain "checked 2 metadata files: 0 errors, 0 warnings"
    }

    @Test
    fun `quilt gets the fabric checks where the format has the field`() {
        val mod = jar(
            "badquilt.jar",
            mapOf(
                "quilt.mod.json" to """
                    {"quilt_loader":{"id":"Q","version":"1",
                       "jars":["META-INF/jars/gone.jar", 3],
                       "depends":[{"versions":"*"},"com.example:nolib"]},
                     "mixin":["qmod.mixins.json", 7]}
                """.trimIndent(),
                "qmod.mixins.json" to """{"package":"qmod.mixin","plugin":"qmod.Plugin","refmap":"qmod-refmap.json"}""",
            ),
        )
        val text = report(JdxService.resources(null, roots(mod), check)).renderText()
        text shouldContain "missing required field 'schema_version'"
        text shouldContain "missing required field 'quilt_loader.group'"
        text shouldContain "'quilt_loader.id' \"Q\" must be 2-64 characters"
        text shouldContain "nested jar 'META-INF/jars/gone.jar' is not in this jar"
        text shouldContain "'quilt_loader.jars' has an entry that is not a string path"
        text shouldContain "a 'quilt_loader.depends' entry has no 'id'"
        text shouldContain "dependency 'nolib' is not provided"
        text shouldContain "'mixin' has an entry that is not a string"
        text shouldContain "mixin plugin class qmod.Plugin is not on the classpath"
        text shouldContain "refmap 'qmod-refmap.json' is not in this jar"
    }

    @Test
    fun `quilt fields of the wrong shape are errors`() {
        val mod = jar(
            "shapequilt.jar",
            mapOf(
                "quilt.mod.json" to """
                    {"schema_version":2,"quilt_loader":{"group":"bad group!","id":"qmod","version":"1",
                       "jars":"lib.jar","depends":{"x":"*"}},"mixin":{"config":"x.json"}}
                """.trimIndent(),
            ),
        )
        val text = report(JdxService.resources(null, roots(mod), check)).renderText()
        text shouldContain "'schema_version' is 2; the loader reads 1"
        text shouldContain "'quilt_loader.group' \"bad group!\" may only contain"
        text shouldContain "'quilt_loader.jars' must be an array"
        text shouldContain "'quilt_loader.depends' must be an array"
        text shouldContain "'mixin' must be a string or an array of strings"

        val notObject = jar("nobj.jar", mapOf("quilt.mod.json" to """{"schema_version":1,"quilt_loader":[]}"""))
        report(JdxService.resources(null, roots(notObject), check)).renderText() shouldContain
            "'quilt_loader' must be an object"
    }

    /** Bytes of a jar so it can be nested inside another jar (issue #201). */
    private fun nestedJarBytes(files: Map<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, text) in files.entries.sortedBy { it.key }) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    @Test
    fun `a dependency bundled only as a nested jar is not flagged`() {
        val lib = nestedJarBytes(
            mapOf("fabric.mod.json" to """{"schemaVersion":1,"id":"libmod","version":"1","provides":["libalias"]}"""),
        )
        val app = ArtifactTestJars.craftJar(
            temp.resolve("app.jar"),
            mapOf(
                "fabric.mod.json" to """{"schemaVersion":1,"id":"app","version":"1","depends":{"libmod":"*","libalias":"*","absent":"*"}}""".toByteArray(),
                "META-INF/jars/lib.jar" to lib,
            ),
        )
        val text = report(JdxService.resources(null, roots(app), check)).renderText()
        text shouldContain "dependency 'absent' is not provided"
        text shouldNotContain "dependency 'libmod'"
        text shouldNotContain "dependency 'libalias'"
        text shouldContain "app.jar!META-INF/jars/lib.jar"
        text shouldContain "fabric.mod.json"
    }

    @Test
    fun `a forge dependency bundled only under META-INF jarjar is not flagged`() {
        val lib = nestedJarBytes(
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
        val app = ArtifactTestJars.craftJar(
            temp.resolve("forge-app.jar"),
            mapOf(
                "META-INF/mods.toml" to """
                    modLoader = "javafml"
                    loaderVersion = "[47,)"
                    license = "MIT"
                    [[mods]]
                    modId = "examplemod"
                    [[dependencies.examplemod]]
                    modId = "needslib"
                    mandatory = true
                    [[dependencies.examplemod]]
                    modId = "absentlib"
                    mandatory = true
                """.trimIndent().toByteArray(),
                "META-INF/jarjar/needslib.jar" to lib,
            ),
        )
        val text = report(JdxService.resources(null, roots(app), check)).renderText()
        text shouldContain "dependency 'absentlib' is not provided"
        text shouldNotContain "dependency 'needslib'"
    }

    @Test
    fun `a spring boot BOOT-INF lib dependency is not flagged, and a truly missing one still is`() {
        val lib = nestedJarBytes(
            mapOf("fabric.mod.json" to """{"schemaVersion":1,"id":"bootlib","version":"1"}"""),
        )
        val app = ArtifactTestJars.craftJar(
            temp.resolve("app-boot.jar"),
            mapOf(
                "fabric.mod.json" to """{"schemaVersion":1,"id":"app","version":"1","depends":{"bootlib":"*","nope":"*"}}""".toByteArray(),
                "BOOT-INF/lib/bootlib.jar" to lib,
            ),
        )
        val text = report(JdxService.resources(null, roots(app), check)).renderText()
        text shouldContain "dependency 'nope' is not provided"
        text shouldNotContain "dependency 'bootlib'"

        val warLib = nestedJarBytes(
            mapOf("fabric.mod.json" to """{"schemaVersion":1,"id":"warlib","version":"1"}"""),
        )
        val war = ArtifactTestJars.craftJar(
            temp.resolve("app-war.war"),
            mapOf(
                "fabric.mod.json" to """{"schemaVersion":1,"id":"warapp","version":"1","depends":{"warlib":"*"}}""".toByteArray(),
                "WEB-INF/lib/warlib.jar" to warLib,
            ),
        )
        report(JdxService.resources(null, roots(war), check)).renderText() shouldNotContain "dependency 'warlib'"
    }

    @Test
    fun `--in on the outer jar still counts a nested dependency, and a skipped nested jar still warns`() {
        val lib = nestedJarBytes(
            mapOf("fabric.mod.json" to """{"schemaVersion":1,"id":"libmod","version":"1"}"""),
        )
        val app = ArtifactTestJars.craftJar(
            temp.resolve("narrow.jar"),
            mapOf(
                "fabric.mod.json" to """{"schemaVersion":1,"id":"app","version":"1","depends":{"libmod":"*"}}""".toByteArray(),
                "META-INF/jars/lib.jar" to lib,
            ),
        )
        val narrowed = report(JdxService.resources(null, roots(app), check.copy(inArtifact = "narrow.jar")))
        // The nested root's label contains a '!', so --in 'narrow.jar' may or may
        // not list its file; either way libmod must not be flagged as missing.
        narrowed.renderText() shouldNotContain "dependency 'libmod'"

        val broken = ArtifactTestJars.craftJar(
            temp.resolve("broken-nest.jar"),
            mapOf(
                "fabric.mod.json" to """{"schemaVersion":1,"id":"app","version":"1","depends":{"libmod":"*"}}""".toByteArray(),
                "META-INF/jars/lib.jar" to "not a zip".toByteArray(),
            ),
        )
        val text = report(JdxService.resources(null, roots(broken), check)).renderText()
        text shouldContain "dependency 'libmod' is not provided by any opened jar or nested jar"
        text shouldContain "NESTED_JAR_SKIPPED"
    }

    // -- version ranges (issue #199) ----------------------------------------

    private fun fabricMod(id: String, version: String, depends: String = "{}") =
        """{"schemaVersion":1,"id":"$id","version":"$version","depends":$depends}"""

    @Test
    fun `a fabric dependency whose opened version is outside the range is an error`() {
        val app = jar("app.jar", mapOf("fabric.mod.json" to fabricMod("app", "1", """{"libmod":">=2.0 <3"}""")))
        val old = jar("libmod-1.5.jar", mapOf("fabric.mod.json" to fabricMod("libmod", "1.5.0")))
        val r = report(JdxService.resources(null, roots(app, old), check))
        r.renderText() shouldContain
            "error: dependency 'libmod' needs version \">=2.0 <3\" but the opened jars provide version 1.5.0"
        r.totalErrors shouldBe 1
        r.toJson("resources") shouldContain "needs version"

        val good = jar("libmod-2.4.jar", mapOf("fabric.mod.json" to fabricMod("libmod", "2.4.1")))
        report(JdxService.resources(null, roots(app, good), check)).totalErrors shouldBe 0
        // Two copies open: one that satisfies the range is enough.
        report(JdxService.resources(null, roots(app, old, good), check)).totalErrors shouldBe 0
    }

    @Test
    fun `minecraft and loader ranges are checked only when a jar declaring them is opened`() {
        val app = jar(
            "app.jar",
            mapOf("fabric.mod.json" to fabricMod("app", "1", """{"minecraft":"~1.20.1","fabricloader":">=0.15"}""")),
        )
        report(JdxService.resources(null, roots(app), check)).totalFiles shouldBe 1
        report(JdxService.resources(null, roots(app), check)).totalErrors shouldBe 0
        val loader = jar("fabric-loader.jar", mapOf("fabric.mod.json" to fabricMod("fabricloader", "0.14.21")))
        val text = report(JdxService.resources(null, roots(app, loader), check.copy(inArtifact = "app.jar"))).renderText()
        text shouldContain "dependency 'fabricloader' needs version \">=0.15\" but the opened jars provide version 0.14.21"
        text shouldNotContain "'minecraft' needs"
    }

    @Test
    fun `a provides entry carries the providing mod's version`() {
        val app = jar("app.jar", mapOf("fabric.mod.json" to fabricMod("app", "1", """{"alias":"^3"}""")))
        val lib = jar(
            "lib.jar",
            mapOf("fabric.mod.json" to """{"schemaVersion":1,"id":"libmod","version":"2.0.0","provides":["alias"]}"""),
        )
        report(JdxService.resources(null, roots(app, lib), check)).renderText() shouldContain
            "dependency 'alias' needs version \"^3\" but the opened jars provide version 2.0.0"
    }

    @Test
    fun `an unreadable range or version is a warning, never a guess`() {
        val app = jar("app.jar", mapOf("fabric.mod.json" to fabricMod("app", "1", """{"libmod":">=banana"}""")))
        val lib = jar("lib.jar", mapOf("fabric.mod.json" to fabricMod("libmod", "1.0")))
        val r = report(JdxService.resources(null, roots(app, lib), check))
        r.renderText() shouldContain "warning: version range \">=banana\" of dependency 'libmod' could not be checked: 'banana' is not a version number"
        r.totalErrors shouldBe 0

        val app2 = jar("app2.jar", mapOf("fabric.mod.json" to fabricMod("app2", "1", """{"snap":">=1.0"}""")))
        val snap = jar("snap.jar", mapOf("fabric.mod.json" to fabricMod("snap", "23w13a")))
        report(JdxService.resources(null, roots(app2, snap), check)).renderText() shouldContain
            "opened version 23w13a is not a version number"
    }

    @Test
    fun `forge versionRange is a maven range checked against the jar version`() {
        val toml = """
            modLoader = "javafml"
            loaderVersion = "[47,)"
            license = "MIT"
            [[mods]]
            modId = "examplemod"
            [[dependencies.examplemod]]
            modId = "needslib"
            mandatory = true
            versionRange = "[2.0,3.0)"
            [[dependencies.examplemod]]
            modId = "optlib"
            mandatory = false
            versionRange = "[9,)"
        """.trimIndent()
        val libToml = { id: String, version: String ->
            "modLoader = \"javafml\"\nloaderVersion = \"[47,)\"\nlicense = \"MIT\"\n[[mods]]\nmodId = \"$id\"\nversion = \"$version\"\n"
        }
        val mod = jar("mod.jar", mapOf("META-INF/mods.toml" to toml))
        val lib = jar(
            "needslib.jar",
            mapOf(
                "META-INF/mods.toml" to libToml("needslib", "\${file.jarVersion}"),
                "META-INF/MANIFEST.MF" to "Manifest-Version: 1.0\r\nImplementation-Version: 1.9.2\r\n\r\n",
            ),
        )
        val opt = jar("optlib.jar", mapOf("META-INF/mods.toml" to libToml("optlib", "1.0")))
        val text = report(JdxService.resources(null, roots(mod, lib, opt), check)).renderText()
        text shouldContain "dependency 'needslib' needs version \"[2.0,3.0)\" but the opened jars provide version 1.9.2"
        text shouldNotContain "'optlib' needs"

        val newer = jar("needslib2.jar", mapOf("META-INF/mods.toml" to libToml("needslib", "2.1")))
        report(JdxService.resources(null, roots(mod, newer), check)).totalErrors shouldBe 0
    }

    @Test
    fun `quilt versions are checked`() {
        val quilt = """
            {"schema_version":1,"quilt_loader":{"group":"com.example","id":"qapp","version":"1",
             "depends":[{"id":"com.example:qlib","versions":{"any":["1.x","2.x"]}}]}}
        """.trimIndent()
        val app = jar("qapp.jar", mapOf("quilt.mod.json" to quilt))
        val lib = jar("qlib.jar", mapOf("fabric.mod.json" to fabricMod("qlib", "3.0.0")))
        report(JdxService.resources(null, roots(app, lib), check)).renderText() shouldContain
            "dependency 'qlib' needs version \"1.x || 2.x\" but the opened jars provide version 3.0.0"
    }

    @Test
    fun `fabric breaks an opened mod in range is an error, conflicts is a warning`() {
        val app = jar(
            "skyhud.jar",
            mapOf(
                "fabric.mod.json" to """{"schemaVersion":1,"id":"skyhud","version":"3.1.0",
                    "breaks":{"optifabric":"*","sodium":"<0.5.0"},"conflicts":{"oldhud":"*"}}""",
            ),
        )
        val sodium = jar("sodium.jar", mapOf("fabric.mod.json" to fabricMod("sodium", "0.4.10")))
        val oldhud = jar("oldhud.jar", mapOf("fabric.mod.json" to fabricMod("oldhud", "1.0.0")))
        val r = report(JdxService.resources(null, roots(app, sodium, oldhud), check))
        val text = r.renderText()
        text shouldContain "error: breaks 'sodium' \"<0.5.0\" but the opened jars provide version 0.4.10"
        text shouldContain "warning: conflicts with 'oldhud' \"*\" but the opened jars provide version 1.0.0"
        // optifabric is not opened: nothing to report.
        text shouldNotContain "optifabric"
        r.totalErrors shouldBe 1
        r.totalWarnings shouldBe 1
        r.toJson("resources") shouldContain "breaks 'sodium'"

        // A sodium outside the range, and no oldhud: clean.
        val newer = jar("sodium-new.jar", mapOf("fabric.mod.json" to fabricMod("sodium", "0.5.3")))
        val clean = report(JdxService.resources(null, roots(app, newer), check))
        clean.totalErrors shouldBe 0
        clean.totalWarnings shouldBe 0
    }

    @Test
    fun `fabric breaks takes an array of predicates, and a provided id counts`() {
        val app = jar(
            "app.jar",
            mapOf("fabric.mod.json" to """{"schemaVersion":1,"id":"app","version":"1","breaks":{"alias":["<1.0", ">=2.0"]}}"""),
        )
        val lib = jar(
            "lib.jar",
            mapOf("fabric.mod.json" to """{"schemaVersion":1,"id":"libmod","version":"2.1.0","provides":["alias"]}"""),
        )
        report(JdxService.resources(null, roots(app, lib), check)).renderText() shouldContain
            "error: breaks 'alias' \"<1.0 || >=2.0\" but the opened jars provide version 2.1.0"
        val mid = jar("mid.jar", mapOf("fabric.mod.json" to fabricMod("alias", "1.5")))
        report(JdxService.resources(null, roots(app, mid), check)).totalErrors shouldBe 0
    }

    @Test
    fun `an unreadable breaks range or a malformed breaks field is reported, never guessed`() {
        val app = jar(
            "app.jar",
            mapOf("fabric.mod.json" to """{"schemaVersion":1,"id":"app","version":"1","breaks":{"libmod":">=banana"}}"""),
        )
        val lib = jar("lib.jar", mapOf("fabric.mod.json" to fabricMod("libmod", "1.0")))
        val r = report(JdxService.resources(null, roots(app, lib), check))
        r.renderText() shouldContain "warning: version range \">=banana\" of 'libmod' in 'breaks' could not be checked"
        r.totalErrors shouldBe 0

        val bad = jar("bad.jar", mapOf("fabric.mod.json" to """{"schemaVersion":1,"id":"bad","version":"1","breaks":["x"]}"""))
        report(JdxService.resources(null, roots(bad), check)).renderText() shouldContain "error: 'breaks' must be an object"
    }

    @Test
    fun `quilt breaks is an error with its reason, and unless is not guessed`() {
        val quilt = """
            {"schema_version":1,"quilt_loader":{"group":"com.example","id":"qapp","version":"1",
             "breaks":["com.example:gone",
                       {"id":"com.example:qlib","versions":"<2.0","reason":"qlib 1.x crashes on load"},
                       {"id":"other","unless":"bridge"}]}}
        """.trimIndent()
        val app = jar("qapp.jar", mapOf("quilt.mod.json" to quilt))
        val lib = jar("qlib.jar", mapOf("fabric.mod.json" to fabricMod("qlib", "1.4.0")))
        val gone = jar("gone.jar", mapOf("fabric.mod.json" to fabricMod("gone", "0.1")))
        val other = jar("other.jar", mapOf("fabric.mod.json" to fabricMod("other", "1.0")))
        val r = report(JdxService.resources(null, roots(app, lib, gone, other), check))
        val text = r.renderText()
        text shouldContain
            "error: breaks 'qlib' \"<2.0\" (reason: qlib 1.x crashes on load) but the opened jars provide version 1.4.0"
        text shouldContain "error: breaks 'gone' \"*\" but the opened jars provide version 0.1"
        text shouldNotContain "'other'"
        r.totalErrors shouldBe 2
    }

    @Test
    fun `neoforge incompatible is an error and discouraged a warning, forge type is ignored`() {
        val deps = """
            modLoader = "javafml"
            loaderVersion = "[2,)"
            license = "MIT"
            [[mods]]
            modId = "examplemod"
            [[dependencies.examplemod]]
            modId = "badlib"
            type = "incompatible"
            versionRange = "[1.0,2.0)"
            reason = "badlib 1.x corrupts chunks"
            [[dependencies.examplemod]]
            modId = "meh"
            type = "discouraged"
            [[dependencies.examplemod]]
            modId = "absent"
            type = "incompatible"
        """.trimIndent()
        val libToml = { id: String, version: String ->
            "modLoader = \"javafml\"\nloaderVersion = \"[2,)\"\nlicense = \"MIT\"\n[[mods]]\nmodId = \"$id\"\nversion = \"$version\"\n"
        }
        val mod = jar("mod.jar", mapOf("META-INF/neoforge.mods.toml" to deps))
        val bad = jar("badlib.jar", mapOf("META-INF/neoforge.mods.toml" to libToml("badlib", "1.2.0")))
        val meh = jar("meh.jar", mapOf("META-INF/neoforge.mods.toml" to libToml("meh", "3.0")))
        val r = report(JdxService.resources(null, roots(mod, bad, meh), check))
        val text = r.renderText()
        text shouldContain
            "error: is incompatible with 'badlib' \"[1.0,2.0)\" (reason: badlib 1.x corrupts chunks) but the opened jars provide version 1.2.0"
        text shouldContain "warning: discourages 'meh' \"*\" but the opened jars provide version 3.0"
        text shouldNotContain "'absent'"
        r.totalErrors shouldBe 1
        r.totalWarnings shouldBe 1

        val fixed = jar("badlib2.jar", mapOf("META-INF/neoforge.mods.toml" to libToml("badlib", "2.0.1")))
        report(JdxService.resources(null, roots(mod, fixed), check)).totalErrors shouldBe 0

        // Old Forge mods.toml has no incompatibility type: not read as one.
        val forge = jar("forge.jar", mapOf("META-INF/mods.toml" to deps))
        val forgeBad = jar("forgebad.jar", mapOf("META-INF/mods.toml" to libToml("badlib", "1.2.0")))
        report(JdxService.resources(null, roots(forge, forgeBad), check)).renderText() shouldNotContain "incompatible with"
    }
}

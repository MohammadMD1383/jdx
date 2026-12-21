package dev.jdx.index.workspace

import dev.jdx.core.model.Warning
import dev.jdx.core.model.WarningCode
import dev.jdx.index.service.JdxService
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.property.Arb
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * Fabric Loom auto-discovery (issue #336): `gradle.properties`-interpolated
 * coordinates and the Loom-built Minecraft jars, with no Gradle run.
 */
@Tag("tier2")
class LoomDiscoveryTest {

    private val properties = mapOf("minecraft_version" to "26.4", "loader_version" to "0.17.3", "fabric_version" to "0.130.0+26.4")

    @Test
    fun `every common property spelling interpolates`() {
        val text = """
            minecraft("com.mojang:minecraft:${'$'}{project.property("minecraft_version")}")
            modImplementation("net.fabricmc:fabric-loader:${'$'}{property("loader_version")}")
            modImplementation("net.fabricmc.fabric-api:fabric-api:${'$'}{findProperty("fabric_version") as String}")
            a "x:y:${'$'}{providers.gradleProperty("loader_version").get()}"
            b "x:y:${'$'}{project.loader_version}"
            c "x:y:${'$'}{loader_version}"
            d "x:y:${'$'}loader_version"
            e "x:y:${'$'}{unknown}"
        """.trimIndent()
        val out = LoomDiscovery.interpolate(text, properties)
        out shouldContain "com.mojang:minecraft:26.4"
        out shouldContain "net.fabricmc:fabric-loader:0.17.3"
        out shouldContain "net.fabricmc.fabric-api:fabric-api:0.130.0+26.4"
        listOf("a", "b", "c", "d").forEach { out shouldContain "$it \"x:y:0.17.3\"" }
        out shouldContain "e \"x:y:${'$'}{unknown}\""
    }

    @Test
    fun `text without known properties is returned unchanged`() = runBlocking<Unit> {
        checkAll(200, Arb.string(0..60)) { text ->
            LoomDiscovery.interpolate(text, emptyMap()) shouldBe text
            // No property name can appear in text without a `$`, so nothing changes.
            val noDollar = text.replace("$", "")
            LoomDiscovery.interpolate(noDollar, properties) shouldBe noDollar
        }
    }

    @Test
    fun `loom is recognised by both plugin ids and the version comes from the coordinate or property`() {
        LoomDiscovery.appliesLoom(listOf("plugins { id(\"net.fabricmc.fabric-loom\") version \"1.20\" }")) shouldBe true
        LoomDiscovery.appliesLoom(listOf("plugins { id 'fabric-loom' version '1.7' }")) shouldBe true
        LoomDiscovery.appliesLoom(listOf("plugins { id(\"java\") }")) shouldBe false
        LoomDiscovery.minecraftVersion(listOf("minecraft(\"com.mojang:minecraft:1.21.4\")"), emptyMap()) shouldBe "1.21.4"
        LoomDiscovery.minecraftVersion(listOf("nothing"), properties) shouldBe "26.4"
        LoomDiscovery.minecraftVersion(listOf("nothing"), emptyMap()) shouldBe null
    }

    private fun touch(path: Path): Path {
        Files.createDirectories(path.parent)
        Files.write(path, byteArrayOf(0x50, 0x4B, 5, 6))
        return path
    }

    @Test
    fun `mapped minecraftMaven jars win, project cache first, merged over split`(@TempDir temp: Path) {
        val project = temp.resolve("mod")
        val loom = temp.resolve("caches/fabric-loom")
        touch(loom.resolve("26.4/minecraft-common.jar"))
        val common = touch(loom.resolve("minecraftMaven/net/minecraft/minecraft-common-deobf/26.4/minecraft-common-deobf-26.4.jar"))
        val client = touch(loom.resolve("minecraftMaven/net/minecraft/minecraft-clientonly-deobf/26.4/minecraft-clientonly-deobf-26.4.jar"))
        touch(loom.resolve("minecraftMaven/net/minecraft/minecraft-common-deobf/26.3/minecraft-common-deobf-26.3.jar"))
        LoomDiscovery.minecraftJars(project, "26.4", loom) shouldBe listOf(client.toString(), common.toString()).sorted()

        val projectMerged = touch(
            project.resolve(".gradle/loom-cache/minecraftMaven/net/minecraft/minecraft-merged-abc/26.4/minecraft-merged-abc-26.4.jar"),
        )
        LoomDiscovery.minecraftJars(project, "26.4", loom) shouldBe listOf(projectMerged.toString())
    }

    @Test
    fun `raw version-dir jars are the fallback and several mapping variants are never guessed`(@TempDir temp: Path) {
        val loom = temp.resolve("fabric-loom")
        touch(loom.resolve("minecraftMaven/net/minecraft/minecraft-merged-a/1.20.1-yarn.1/minecraft-merged-a-1.20.1-yarn.1.jar"))
        touch(loom.resolve("minecraftMaven/net/minecraft/minecraft-merged-a/1.20.1-yarn.2/minecraft-merged-a-1.20.1-yarn.2.jar"))
        val common = touch(loom.resolve("1.20.1/minecraft-common.jar"))
        val client = touch(loom.resolve("1.20.1/minecraft-client-only.jar"))
        LoomDiscovery.minecraftJars(temp, "1.20.1", loom) shouldBe listOf(common.toString(), client.toString())
        LoomDiscovery.minecraftJars(temp, "9.9", loom) shouldBe emptyList()
    }

    private fun loomProject(root: Path, version: String): Path {
        Files.createDirectories(root)
        Files.writeString(
            root.resolve("build.gradle.kts"),
            "plugins { id(\"net.fabricmc.fabric-loom\") }\n" +
                "dependencies {\n" +
                "  minecraft(\"com.mojang:minecraft:\${project.property(\"minecraft_version\")}\")\n" +
                "  implementation(\"com.example:lib:\${project.property(\"lib_version\")}\")\n" +
                "}\n",
        )
        Files.writeString(root.resolve("gradle.properties"), "minecraft_version=$version\nlib_version=1.2\n")
        return root
    }

    @Test
    fun `discovery adds the game jar and gradle-properties coordinates`(@TempDir temp: Path) {
        val project = loomProject(temp.resolve("mod"), "26.4")
        val files = temp.resolve("caches/modules-2/files-2.1")
        val lib = touch(files.resolve("com.example/lib/1.2/hash/lib-1.2.jar"))
        val game = touch(temp.resolve("caches/fabric-loom/26.4/minecraft-merged.jar"))

        ProjectDiscovery.coordinatesOf(project) shouldContain ProjectDiscovery.MavenCoordinate("com.example", "lib", "1.2")
        val roots = ProjectDiscovery.discoverQueryRoots(project, temp.resolve("auto"), files, null)!!
        roots.jars shouldContain lib.toAbsolutePath().normalize().toString()
        roots.jars shouldContain game.toString()
        roots.warnings shouldBe emptyList()
    }

    @Test
    fun `a missing loom build warns with the version and the fix, and the game hint repeats it`(@TempDir temp: Path) {
        val project = loomProject(temp.resolve("mod"), "26.9")
        val files = temp.resolve("caches/modules-2/files-2.1")
        Files.createDirectories(files)
        val roots = ProjectDiscovery.discoverQueryRoots(project, temp.resolve("auto"), files, null)!!
        val warning = roots.warnings.single()
        warning.code shouldBe WarningCode.PROJECT_DISCOVERY_FALLBACK
        warning.message shouldContain "Minecraft 26.9"
        warning.message shouldContain "./gradlew build"
        LoomDiscovery.isLoomWarning(warning) shouldBe true

        JdxService.gameJarHint("net.minecraft.world", roots.warnings)!! shouldContain "Minecraft 26.9"
        JdxService.gameJarHint("net.minecraft.world", listOf(Warning(WarningCode.PROJECT_DISCOVERY_FALLBACK, "x")))!! shouldContain
            "add it with --jars"
    }

    @Test
    fun `the game jar appears once loom builds it, without a build-file change`(@TempDir temp: Path) {
        val project = loomProject(temp.resolve("mod"), "26.4")
        val files = temp.resolve("caches/modules-2/files-2.1")
        Files.createDirectories(files)
        val cache = temp.resolve("auto")
        ProjectDiscovery.discoverQueryRoots(project, cache, files, null)!!.jars.none { "minecraft" in it } shouldBe true
        val game = touch(temp.resolve("caches/fabric-loom/26.4/minecraft-merged.jar"))
        ProjectDiscovery.discoverQueryRoots(project, cache, files, null)!!.jars shouldContain game.toString()
    }

    @Test
    fun `a non-loom project is untouched`(@TempDir temp: Path) {
        Files.writeString(temp.resolve("build.gradle.kts"), "plugins { java }\n")
        LoomDiscovery.forProject(temp, temp.resolve("fabric-loom")) shouldBe LoomDiscovery.LoomRoots(emptyList())
    }
}

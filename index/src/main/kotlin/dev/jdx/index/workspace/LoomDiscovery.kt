package dev.jdx.index.workspace

import dev.jdx.core.model.Warning
import dev.jdx.core.model.WarningCode
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties

/**
 * Fabric Loom support for project auto-discovery (issue #336). Two gaps closed,
 * neither of which needs Gradle to run (D-030 still holds):
 *
 * 1. **Interpolated coordinates.** Loom projects write
 *    `modImplementation("net.fabricmc:fabric-loader:${project.property("loader_version")}")`
 *    with the versions in `gradle.properties`. [interpolate] substitutes the common
 *    spellings (`${project.property("x")}`, `${property("x")}`, `${findProperty("x")}`,
 *    `${providers.gradleProperty("x").get()}`, `${project.x}`, `${rootProject.x}`,
 *    `${x}`, `$x`) from `gradle.properties` before coordinates are parsed. A name that
 *    is not a property stays as written, so its coordinate simply does not parse.
 * 2. **The game jar.** Minecraft is not a Maven dependency; Loom builds it into its
 *    own cache. For a project that applies `fabric-loom` / `net.fabricmc.fabric-loom`
 *    [minecraftJars] finds, in order:
 *    - `<project>/.gradle/loom-cache/minecraftMaven` (project-specific: access
 *      wideners, interface injection), then `<gradle caches>/fabric-loom/minecraftMaven`
 *      — the mapped `net/minecraft/minecraft-{merged,common,clientonly}*` jars the
 *      project compiles against, version dir `<mc>` or one `<mc>-<mappings>` variant;
 *    - else `<gradle caches>/fabric-loom/<mc>/minecraft-merged.jar`, or
 *      `minecraft-common.jar` + `minecraft-client-only.jar`.
 *    When none exists a `PROJECT_DISCOVERY_FALLBACK` warning names the missing
 *    version and `./gradlew build` as the fix. These jars are looked up on every
 *    query, never cached, so they appear as soon as the build has run once.
 *
 * Every entry point is total: unreadable files read as "nothing found".
 */
public object LoomDiscovery {

    /** The Gradle scripts that can apply Loom and declare dependencies. */
    private val SCRIPTS: List<String> = listOf("build.gradle.kts", "build.gradle", "settings.gradle.kts", "settings.gradle")

    private val MINECRAFT_ARTIFACT = Regex("minecraft-(merged|common|clientonly)(-.+)?")

    /** `gradle.properties` at [projectRoot] as a map; empty when absent or unreadable. */
    public fun gradleProperties(projectRoot: Path): Map<String, String> = try {
        val file = projectRoot.resolve("gradle.properties")
        if (!Files.isRegularFile(file)) {
            emptyMap()
        } else {
            val properties = Properties()
            Files.newBufferedReader(file).use { properties.load(it) }
            properties.stringPropertyNames().associateWith { properties.getProperty(it).trim() }
        }
    } catch (e: Exception) {
        emptyMap()
    }

    private val PROPERTY_CALL = Regex(
        """\$\{\s*(?:(?:project|rootProject)\.)?(?:property|findProperty)\(\s*["']([\w.\-]+)["']\s*\)""" +
            """(?:\s*as\s+\w+\??)?(?:!!)?\s*\}""",
    )
    private val PROVIDER_CALL = Regex(
        """\$\{\s*providers\.gradleProperty\(\s*["']([\w.\-]+)["']\s*\)\.get\(\)\s*\}""",
    )
    private val BRACED_NAME = Regex("""\$\{\s*(?:(?:project|rootProject)\.)?([A-Za-z_][\w.]*)\s*\}""")
    private val BARE_NAME = Regex("""\$([A-Za-z_]\w*)""")

    /** [text] with every recognised property reference to a known property replaced by its value. */
    public fun interpolate(text: String, properties: Map<String, String>): String {
        if (properties.isEmpty() || '$' !in text) return text
        fun replace(source: String, regex: Regex): String =
            regex.replace(source) { match -> properties[match.groupValues[1]] ?: match.value }
        return listOf(PROPERTY_CALL, PROVIDER_CALL, BRACED_NAME, BARE_NAME).fold(text, ::replace)
    }

    /** The project's Gradle scripts, read and interpolated; unreadable scripts are skipped. */
    internal fun interpolatedScripts(projectRoot: Path): List<String> {
        val properties = gradleProperties(projectRoot)
        return SCRIPTS.mapNotNull { name ->
            val file = projectRoot.resolve(name)
            if (!Files.isRegularFile(file)) return@mapNotNull null
            runCatching { interpolate(Files.readString(file), properties) }.getOrNull()
        }
    }

    /** True when a script applies Fabric Loom (`fabric-loom` or `net.fabricmc.fabric-loom`). */
    public fun appliesLoom(scripts: List<String>): Boolean =
        scripts.any { Regex("""["'](?:net\.fabricmc\.)?fabric-loom["']""").containsMatchIn(it) }

    /**
     * The Minecraft version a Loom project targets: the `com.mojang:minecraft:<v>`
     * coordinate (after interpolation), else the `minecraft_version` property.
     */
    public fun minecraftVersion(scripts: List<String>, properties: Map<String, String>): String? =
        scripts.firstNotNullOfOrNull { Regex("""com\.mojang:minecraft:([\w.\-+]+)""").find(it)?.groupValues?.get(1) }
            ?: properties["minecraft_version"]?.takeIf { it.isNotEmpty() }

    /** The game jars for one Loom project, plus a warning when the Loom cache lacks them. */
    public data class LoomRoots(val jars: List<String>, val warning: Warning? = null)

    /**
     * The Minecraft jars for the Loom project at [projectRoot], or an empty result for
     * a project that does not apply Loom. [loomCache] is `<gradle caches>/fabric-loom`.
     */
    public fun forProject(projectRoot: Path, loomCache: Path?): LoomRoots = try {
        val root = projectRoot.toAbsolutePath().normalize()
        val scripts = interpolatedScripts(root)
        if (!appliesLoom(scripts)) {
            LoomRoots(emptyList())
        } else {
            val version = minecraftVersion(scripts, gradleProperties(root))
            if (version == null) {
                LoomRoots(emptyList(), warning(root, "a Fabric Loom project, but its Minecraft version is not readable"))
            } else {
                val jars = minecraftJars(root, version, loomCache)
                if (jars.isNotEmpty()) {
                    LoomRoots(jars)
                } else {
                    LoomRoots(
                        emptyList(),
                        warning(
                            root,
                            "a Fabric Loom project for Minecraft $version, but Loom has not built that " +
                                "version yet (nothing under fabric-loom/$version) — run ./gradlew build " +
                                "once, or pass the jar with --jars",
                        ),
                    )
                }
            }
        }
    } catch (e: Exception) {
        LoomRoots(emptyList())
    }

    /** See the class doc for the search order. Sorted within each location; empty when none exist. */
    internal fun minecraftJars(projectRoot: Path, version: String, loomCache: Path?): List<String> {
        val mavenRoots = listOfNotNull(
            projectRoot.resolve(".gradle/loom-cache/minecraftMaven"),
            loomCache?.resolve("minecraftMaven"),
        )
        for (mavenRoot in mavenRoots) {
            val found = mappedJars(mavenRoot.resolve("net/minecraft"), version)
            if (found.isNotEmpty()) return found
        }
        val versionDir = loomCache?.resolve(version) ?: return emptyList()
        val merged = versionDir.resolve("minecraft-merged.jar")
        if (Files.isRegularFile(merged)) return listOf(merged.toString())
        return listOf("minecraft-common.jar", "minecraft-client-only.jar")
            .map { versionDir.resolve(it) }
            .filter { Files.isRegularFile(it) }
            .map { it.toString() }
    }

    /**
     * `net/minecraft/<artifact>/<version dir>/<artifact>-<version dir>.jar` for every
     * `minecraft-{merged,common,clientonly}*` artifact. The version dir is [version]
     * exactly, or — for mapped builds — the single `<version>-…` dir; an artifact with
     * several mapping variants is skipped rather than guessed. A merged jar wins over
     * the split pair.
     */
    private fun mappedJars(netMinecraft: Path, version: String): List<String> {
        if (!Files.isDirectory(netMinecraft)) return emptyList()
        val byKind = sortedMapOf<String, String>()
        Files.list(netMinecraft).use { stream ->
            stream.filter { Files.isDirectory(it) }.sorted().forEach { artifactDir ->
                val artifact = artifactDir.fileName.toString()
                val kind = MINECRAFT_ARTIFACT.matchEntire(artifact)?.groupValues?.get(1) ?: return@forEach
                val versionDirs = Files.list(artifactDir).use { dirs ->
                    dirs.filter { Files.isDirectory(it) }
                        .map { it.fileName.toString() }
                        .filter { it == version || it.startsWith("$version-") }
                        .sorted()
                        .toList()
                }
                val chosen = versionDirs.singleOrNull() ?: versionDirs.firstOrNull { it == version } ?: return@forEach
                val jar = artifactDir.resolve(chosen).resolve("$artifact-$chosen.jar")
                if (Files.isRegularFile(jar) && kind !in byKind) byKind[kind] = jar.toString()
            }
        }
        byKind["merged"]?.let { return listOf(it) }
        return byKind.values.toList()
    }

    private fun warning(root: Path, what: String): Warning = Warning(
        code = WarningCode.PROJECT_DISCOVERY_FALLBACK,
        message = "auto-discovered project at $root is $what",
    )

    /** True for the warnings [forProject] emits, so a Minecraft not-found hint can repeat them. */
    public fun isLoomWarning(warning: Warning): Boolean =
        warning.code == WarningCode.PROJECT_DISCOVERY_FALLBACK && " is a Fabric Loom project" in warning.message
}

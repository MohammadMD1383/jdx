package dev.jdx.index.service

import dev.jdx.index.service.JdxService.BodyOptions
import dev.jdx.index.service.JdxService.RootsSpec
import dev.jdx.index.service.JdxService.ServiceOutcome
import dev.jdx.index.service.JdxService.SourceOptions
import dev.jdx.testsupport.fixtures.FixtureJars
import dev.jdx.testsupport.paths.symlinkOrCopy
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * `@Metadata`-aware `SOURCES_VERSION_MISMATCH` pairing (T-081, tier 2):
 * matched Kotlin jars stay silent across shapes (`@JvmName`, `suspend`,
 * default args, properties, data/value synthetics, companion statics,
 * facades), while crafted stale `.kt` sources warn on success — exit codes
 * unchanged either way.
 */
@Tag("tier2")
class KotlinMismatchServiceTest {

    private fun fixtureRoots(): RootsSpec =
        RootsSpec(jarSpecs = listOf(FixtureJars.binaryJar().absolutePath), includeJdk = false)

    private fun textOf(outcome: ServiceOutcome): String = outcome.renderText(false)

    // Pinned hermetic sidecar context: LINUX + empty env resolves the sidecar
    // under the temp home on every host OS. Ambient resolution would ignore
    // the temp home on Windows (%LOCALAPPDATA%) and macOS (~/Library) and
    // share the real machine's cache across parallel tests.
    private val ktOs: dev.jdx.core.paths.JdxOs = dev.jdx.core.paths.JdxOs.LINUX
    private val ktEnv: Map<String, String> = emptyMap()

    /** Borrowed from the Gradle module cache via the shared [SidecarJars] helper. */
    private fun cachedRuntimeJars(): Map<String, Path> =
        dev.jdx.testsupport.fixtures.SidecarJars.cachedRuntimeJars()

    /** A temp home with the sidecar set symlinked in (the `kotlinUserHome` seam). */
    private fun kotlinHome(home: Path): Path {
        val jars = cachedRuntimeJars()
        assumeTrue(
            jars.containsKey("kotlin-compiler-embeddable-2.4.20.jar"),
            "kotlin-compiler-embeddable 2.4.20 not in the Gradle cache",
        )
        // Product-resolved (ambient OS/env), exactly where the service looks:
        // a hardcoded `.cache/jdx` misses on macOS (`~/Library/Caches`)
        // and Windows (`%LOCALAPPDATA%`). Still hermetic: under @TempDir.
        val dir = dev.jdx.sources.kotlinSidecarDir(home, ktOs, ktEnv)
        Files.createDirectories(dir)
        // Link, copying where the host cannot symlink (Windows without
        // Developer Mode): skipping there would hollow the suite and the
        // coverage gates counting on it.
        for ((jarName, cached) in jars) {
            symlinkOrCopy(dir.resolve(jarName), cached)
        }
        return home
    }

    private fun realKotlinSourceText(): String =
        ZipFile(FixtureJars.sourcesJar()).use { zip ->
            zip.getInputStream(zip.getEntry("dev/jdx/fixtures/KotlinShapes.kt")).readBytes()
                .toString(StandardCharsets.UTF_8)
        }

    private fun staleKotlinPair(tempDir: Path, sourcesText: String): RootsSpec {
        val binary = tempDir.resolve("case.jar")
        val sources = tempDir.resolve("case-sources.jar")
        val classBytes = ZipFile(FixtureJars.binaryJar()).use { zip ->
            zip.getInputStream(zip.getEntry("dev/jdx/fixtures/KotlinMembers.class")).readBytes()
        }
        writeJar(binary, mapOf("dev/jdx/fixtures/KotlinMembers.class" to classBytes))
        writeJar(sources, mapOf("dev/jdx/fixtures/KotlinShapes.kt" to sourcesText.toByteArray()))
        return RootsSpec(jarSpecs = listOf(binary.toString()), includeJdk = false)
    }

    private fun writeJar(jar: Path, entries: Map<String, ByteArray>) {
        ZipOutputStream(Files.newOutputStream(jar)).use { zip ->
            entries.entries.sortedBy { it.key }.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
    }

    // -- matched jars stay silent ------------------------------------------------

    @Test
    fun `matched kotlin bodies carry no mismatch warning`(@TempDir home: Path) {
        val kotlinHome = kotlinHome(home)
        val bodies = listOf(
            // Suspend + typealias parameter (the T-081 alias leniency).
            "dev.jdx.fixtures.KotlinMembers#fetch",
            // JVM spelling and Kotlin `@JvmName` spelling alike.
            "dev.jdx.fixtures.KotlinMembers#renamedForJvm(int)",
            "dev.jdx.fixtures.KotlinMembers#originalName(int)",
            // Mangled `internal`, default args, properties.
            "dev.jdx.fixtures.KotlinMembers#internalHelper",
            "dev.jdx.fixtures.KotlinData#nickname",
            "dev.jdx.fixtures.KotlinData#greeting",
        )
        for (ref in bodies) {
            val outcome = JdxService.body(ref, fixtureRoots(), BodyOptions(kotlinUserHome = kotlinHome, kotlinSidecarOs = ktOs, kotlinSidecarEnv = ktEnv))
            outcome.exitCode shouldBe 0
            textOf(outcome) shouldNotContain "SOURCES_VERSION_MISMATCH"
            outcome.toJson("body") shouldNotContain "SOURCES_VERSION_MISMATCH"
        }
    }

    @Test
    fun `matched kotlin sources carry no mismatch warning`(@TempDir home: Path) {
        val kotlinHome = kotlinHome(home)
        val types = listOf(
            "dev.jdx.fixtures.KotlinMembers",
            "dev.jdx.fixtures.KotlinData",
            "dev.jdx.fixtures.KotlinRegistry",
            "dev.jdx.fixtures.UserIdBox",
            "dev.jdx.fixtures.KotlinShapesKt",
        )
        for (ref in types) {
            val outcome = JdxService.source(ref, fixtureRoots(), SourceOptions(kotlinUserHome = kotlinHome, kotlinSidecarOs = ktOs, kotlinSidecarEnv = ktEnv))
            outcome.exitCode shouldBe 0
            textOf(outcome) shouldNotContain "SOURCES_VERSION_MISMATCH"
            outcome.toJson("source") shouldNotContain "SOURCES_VERSION_MISMATCH"
        }
    }

    // -- stale jars warn on success ----------------------------------------------

    @Test
    fun `an added kotlin member warns on body and source`(@TempDir home: Path) {
        val kotlinHome = kotlinHome(home)
        val stale = realKotlinSourceText().replace(
            "    suspend fun fetch(id: UserId): String",
            "    fun brandNew(): Int = 42\n\n    suspend fun fetch(id: UserId): String",
        )
        val roots = staleKotlinPair(home, stale)

        val body = JdxService.body(
            "dev.jdx.fixtures.KotlinMembers#fetch",
            roots,
            BodyOptions(kotlinUserHome = kotlinHome, kotlinSidecarOs = ktOs, kotlinSidecarEnv = ktEnv),
        )
        body.exitCode shouldBe 0
        textOf(body) shouldContain "warning SOURCES_VERSION_MISMATCH"
        textOf(body) shouldContain "declares dev.jdx.fixtures.KotlinMembers#brandNew()"
        body.toJson("body") shouldContain "\"code\":\"SOURCES_VERSION_MISMATCH\""

        val source = JdxService.source(
            "dev.jdx.fixtures.KotlinMembers",
            roots,
            SourceOptions(kotlinUserHome = kotlinHome, kotlinSidecarOs = ktOs, kotlinSidecarEnv = ktEnv),
        )
        source.exitCode shouldBe 0
        textOf(source) shouldContain "warning SOURCES_VERSION_MISMATCH"
        source.toJson("source") shouldContain "\"code\":\"SOURCES_VERSION_MISMATCH\""
    }

    @Test
    fun `a renamed kotlin member warns on both sides`(@TempDir home: Path) {
        val kotlinHome = kotlinHome(home)
        val stale = realKotlinSourceText().replace("fun originalName(value: Int)", "fun renamedOne(value: Int)")
        val roots = staleKotlinPair(home, stale)

        val outcome = JdxService.body(
            "dev.jdx.fixtures.KotlinMembers#fetch",
            roots,
            BodyOptions(kotlinUserHome = kotlinHome, kotlinSidecarOs = ktOs, kotlinSidecarEnv = ktEnv),
        )
        outcome.exitCode shouldBe 0
        val text = textOf(outcome)
        text shouldContain "warning SOURCES_VERSION_MISMATCH"
        text shouldContain "declares dev.jdx.fixtures.KotlinMembers#renamedOne(Int)"
        text shouldContain "omits dev.jdx.fixtures.KotlinMembers#originalName(int)"
    }

    // -- invariants ----------------------------------------------------------------

    @Test
    fun `warned kotlin answers are deterministic with text covered by json`(@TempDir home: Path) {
        val kotlinHome = kotlinHome(home)
        val stale = realKotlinSourceText().replace(
            "    suspend fun fetch(id: UserId): String",
            "    fun brandNew(): Int = 42\n\n    suspend fun fetch(id: UserId): String",
        )
        val roots = staleKotlinPair(home, stale)
        val ref = "dev.jdx.fixtures.KotlinMembers#fetch"
        val options = BodyOptions(kotlinUserHome = kotlinHome, kotlinSidecarOs = ktOs, kotlinSidecarEnv = ktEnv)
        // Two independent runs, each rendered both ways (#244): the Kotlin
        // sidecar parse dominates, so six service calls bought no coverage
        // over two and blew the integration budget under contention.
        val first = JdxService.body(ref, roots, options)
        val second = JdxService.body(ref, roots, options)
        val text = textOf(first)
        val json = first.toJson("body")
        textOf(second) shouldBe text
        second.toJson("body") shouldBe json
        text shouldContain "warning SOURCES_VERSION_MISMATCH"
        json shouldContain "\"code\":\"SOURCES_VERSION_MISMATCH\""
        json shouldContain "brandNew"
    }
}

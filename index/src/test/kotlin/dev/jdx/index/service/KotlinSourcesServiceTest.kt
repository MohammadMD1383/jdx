package dev.jdx.index.service

import dev.jdx.decompile.DecompileCache
import dev.jdx.decompile.DecompileResult
import dev.jdx.decompile.DecompilerEngine
import dev.jdx.decompile.DecompilerId
import dev.jdx.decompile.VineflowerDecompiler
import dev.jdx.sources.KotlinMode
import dev.jdx.index.service.JdxService.BodyOptions
import dev.jdx.index.service.JdxService.DocOptions
import dev.jdx.index.service.JdxService.RootsSpec
import dev.jdx.index.service.JdxService.ServiceOutcome
import dev.jdx.index.service.JdxService.SourceOptions
import dev.jdx.testsupport.fixtures.FixtureJars
import dev.jdx.testsupport.paths.symlinkOrCopy
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * Behaviour of `body`/`source`/`doc` over `.kt` sources (T-039, tier 2):
 * the fixture corpus binary jar with its sibling `-sources.jar` (which
 * ships `KotlinShapes.kt`) plus a temp-home Kotlin sidecar symlinked from
 * the Gradle cache. Skips when the compiler set is absent.
 *
 * Rendering itself is shared with the Java path (pinned by the render
 * goldens); here the assertions are structural — resolution through the
 * Kotlin spellings, exit codes, degradation without a sidecar, and
 * provenance.
 */
@Tag("tier2")
class KotlinSourcesServiceTest {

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

    private fun tempEngine(tempDir: Path): VineflowerDecompiler =
        VineflowerDecompiler(DecompileCache(tempDir.resolve("decompile-cache")))

    // -- body ------------------------------------------------------------------

    @Test
    fun `suspend body slices the Kotlin declaration with sources provenance`(@TempDir home: Path) {
        val roots = fixtureRoots()
        val outcome = JdxService.body(
            "dev.jdx.fixtures.KotlinMembers#fetch",
            roots,
            BodyOptions(kotlinUserHome = kotlinHome(home), kotlinSidecarOs = ktOs, kotlinSidecarEnv = ktEnv),
        )
        outcome.exitCode shouldBe 0
        val text = textOf(outcome)
        // The canonical ref carries the Kotlin arity (the hidden
        // `Continuation` is stripped by the T-077 view).
        text.lines().first() shouldBe "dev.jdx.fixtures.KotlinMembers#fetch(java.lang.String)"
        text shouldContain "user:\$id"
        text shouldContain "-sources.jar · dev/jdx/fixtures/KotlinShapes.kt:"
        text shouldContain "next: jdx show dev.jdx.fixtures.KotlinMembers"
    }

    @Test
    fun `JvmName spellings both reach the Kotlin declaration`(@TempDir home: Path) {
        val kotlinHome = kotlinHome(home)
        val jvm = JdxService.body(
            "dev.jdx.fixtures.KotlinMembers#renamedForJvm(int)",
            fixtureRoots(),
            BodyOptions(kotlinUserHome = kotlinHome, kotlinSidecarOs = ktOs, kotlinSidecarEnv = ktEnv),
        )
        jvm.exitCode shouldBe 0
        textOf(jvm) shouldContain "value * 2"
        val kotlin = JdxService.body(
            "dev.jdx.fixtures.KotlinMembers#originalName(int)",
            fixtureRoots(),
            BodyOptions(kotlinUserHome = kotlinHome, kotlinSidecarOs = ktOs, kotlinSidecarEnv = ktEnv),
        )
        kotlin.exitCode shouldBe 0
        textOf(kotlin) shouldContain "value * 2"
    }

    @Test
    fun `property body slices the property declaration`(@TempDir home: Path) {
        val outcome = JdxService.body(
            "dev.jdx.fixtures.KotlinData#nickname",
            fixtureRoots(),
            BodyOptions(kotlinUserHome = kotlinHome(home), kotlinSidecarOs = ktOs, kotlinSidecarEnv = ktEnv),
        )
        outcome.exitCode shouldBe 0
        textOf(outcome) shouldContain "nickname"
        textOf(outcome) shouldContain "KotlinShapes.kt:"
    }

    @Test
    fun `internal mangled query reaches the Kotlin declaration`(@TempDir home: Path) {
        val outcome = JdxService.body(
            "dev.jdx.fixtures.KotlinMembers#internalHelper",
            fixtureRoots(),
            BodyOptions(kotlinUserHome = kotlinHome(home), kotlinSidecarOs = ktOs, kotlinSidecarEnv = ktEnv),
        )
        outcome.exitCode shouldBe 0
        textOf(outcome) shouldContain "internal fun internalHelper()"
    }

    @Test
    fun `missing member reports no source counterpart`(@TempDir home: Path) {
        val outcome = JdxService.body(
            "dev.jdx.fixtures.KotlinMembers#absent",
            fixtureRoots(),
            BodyOptions(kotlinUserHome = kotlinHome(home), kotlinSidecarOs = ktOs, kotlinSidecarEnv = ktEnv),
        )
        outcome.exitCode shouldBe 1
        textOf(outcome) shouldContain "dev.jdx.fixtures.KotlinMembers#absent"
    }

    // -- doc -------------------------------------------------------------------

    @Test
    fun `facade member KDoc renders with provenance`(@TempDir home: Path) {
        val outcome = JdxService.doc(
            "dev.jdx.fixtures.KotlinShapesKt#extensionGreeting",
            fixtureRoots(),
            DocOptions(kotlinUserHome = kotlinHome(home), kotlinSidecarOs = ktOs, kotlinSidecarEnv = ktEnv),
        )
        outcome.exitCode shouldBe 0
        val text = textOf(outcome)
        text shouldContain "Extension function"
        text shouldContain "KotlinShapes.kt:"
    }

    @Test
    fun `undocumented property names the query without a mismatch`(@TempDir home: Path) {
        val outcome = JdxService.doc(
            "dev.jdx.fixtures.KotlinData#nickname",
            fixtureRoots(),
            DocOptions(kotlinUserHome = kotlinHome(home), kotlinSidecarOs = ktOs, kotlinSidecarEnv = ktEnv),
        )
        outcome.exitCode shouldBe 1
        val text = textOf(outcome)
        text shouldContain "no javadoc comment for 'dev.jdx.fixtures.KotlinData#nickname'"
        text shouldNotContain "SOURCES_VERSION_MISMATCH"
    }

    @Test
    fun `type KDoc renders for documented classes`(@TempDir home: Path) {
        val outcome = JdxService.doc(
            "dev.jdx.fixtures.UserIdBox",
            fixtureRoots(),
            DocOptions(kotlinUserHome = kotlinHome(home), kotlinSidecarOs = ktOs, kotlinSidecarEnv = ktEnv),
        )
        outcome.exitCode shouldBe 0
        textOf(outcome) shouldContain "erased to its underlying type"
    }

    // -- source ------------------------------------------------------------------

    @Test
    fun `whole-file source serves the shared Kotlin file`(@TempDir home: Path) {
        val outcome = JdxService.source(
            "dev.jdx.fixtures.KotlinMembers",
            fixtureRoots(),
            SourceOptions(kotlinUserHome = kotlinHome(home), kotlinSidecarOs = ktOs, kotlinSidecarEnv = ktEnv),
        )
        outcome.exitCode shouldBe 0
        val text = textOf(outcome)
        text shouldContain "class KotlinMembers"
        text shouldContain "suspend fun fetch"
    }

    @Test
    fun `facade source serves its file`(@TempDir home: Path) {
        val outcome = JdxService.source(
            "dev.jdx.fixtures.KotlinShapesKt",
            fixtureRoots(),
            SourceOptions(kotlinUserHome = kotlinHome(home), kotlinSidecarOs = ktOs, kotlinSidecarEnv = ktEnv),
        )
        outcome.exitCode shouldBe 0
        textOf(outcome) shouldContain "fun KotlinMembers.extensionGreeting()"
    }

    @Test
    fun `around centers on the Kotlin member`(@TempDir home: Path) {
        val outcome = JdxService.source(
            "dev.jdx.fixtures.KotlinMembers",
            fixtureRoots(),
            SourceOptions(
                aroundRef = "dev.jdx.fixtures.KotlinMembers#fetch",
                kotlinUserHome = kotlinHome(home), kotlinSidecarOs = ktOs, kotlinSidecarEnv = ktEnv,
            ),
        )
        outcome.exitCode shouldBe 0
        textOf(outcome) shouldContain "user:\$id"
    }

    // -- degradation ---------------------------------------------------------------

    @Test
    fun `body without a sidecar degrades to reconstruction`(
        @TempDir home: Path,
        @TempDir cache: Path,
    ) {
        // `home` has no sidecar: the `.kt` flesh is unavailable, so the
        // ladder reconstructs (Vineflower, else the T-073 javap retry — both
        // read `reconstructed`). The temp engine keeps the real cache clean.
        val outcome = JdxService.body(
            "dev.jdx.fixtures.KotlinMembers#fetch",
            fixtureRoots(),
            BodyOptions(kotlinUserHome = home, kotlinSidecarOs = ktOs, kotlinSidecarEnv = ktEnv, decompiler = tempEngine(cache)),
        )
        outcome.exitCode shouldBe 0
        textOf(outcome) shouldContain "reconstructed"
    }

    @Test
    fun `lexer mode slices a kt body without the sidecar`(
        @TempDir home: Path,
        @TempDir cache: Path,
    ) {
        val outcome = bodyMode(home, cache, KotlinMode.LEXER, "dev.jdx.fixtures.KotlinMembers#originalName(int)")
        outcome.exitCode shouldBe 0
        val text = textOf(outcome)
        text shouldContain "value * 2"
        text shouldContain "lexer scan"
        text shouldNotContain "decompiled by vineflower"
        outcome.toJson("body") shouldContain "\"origin\":\"lexer\""
    }

    @Test
    fun `auto without a sidecar uses the lexer`(
        @TempDir home: Path,
        @TempDir cache: Path,
    ) {
        val outcome = bodyMode(home, cache, KotlinMode.AUTO, "dev.jdx.fixtures.KotlinMembers#originalName(int)")
        outcome.exitCode shouldBe 0
        textOf(outcome) shouldContain "lexer scan"
        outcome.toJson("body") shouldContain "\"origin\":\"lexer\""
    }

    @Test
    fun `auto uses psi when the sidecar parses`(@TempDir home: Path, @TempDir cache: Path) {
        val outcome = JdxService.body(
            "dev.jdx.fixtures.KotlinMembers#originalName(int)",
            fixtureRoots(),
            BodyOptions(
                kotlinUserHome = kotlinHome(home),
                kotlinSidecarOs = ktOs,
                kotlinSidecarEnv = ktEnv,
                kotlinMode = KotlinMode.AUTO,
                decompiler = tempEngine(cache),
            ),
        )
        outcome.exitCode shouldBe 0
        val text = textOf(outcome)
        text shouldContain "-sources.jar ·"
        text shouldNotContain "lexer"
        outcome.toJson("body") shouldContain "\"origin\":\"sources\""
    }

    @Test
    fun `lexer mode stays on the lexer when the sidecar is installed`(
        @TempDir home: Path,
        @TempDir cache: Path,
    ) {
        val outcome = JdxService.body(
            "dev.jdx.fixtures.KotlinMembers#originalName(int)",
            fixtureRoots(),
            BodyOptions(
                kotlinUserHome = kotlinHome(home),
                kotlinSidecarOs = ktOs,
                kotlinSidecarEnv = ktEnv,
                kotlinMode = KotlinMode.LEXER,
                decompiler = tempEngine(cache),
            ),
        )
        outcome.exitCode shouldBe 0
        textOf(outcome) shouldContain "lexer scan"
        textOf(outcome) shouldNotContain "decompiled by vineflower"
        outcome.toJson("body") shouldContain "\"origin\":\"lexer\""
    }

    @Test
    fun `an unbalanced kt file degrades to reconstruction under lexer mode`(
        @TempDir home: Path,
        @TempDir cache: Path,
        @TempDir dir: Path,
    ) {
        val binary = dir.resolve("shapes.jar")
        Files.copy(FixtureJars.binaryJar().toPath(), binary)
        val sources = dir.resolve("shapes-sources.jar")
        JarOutputStream(Files.newOutputStream(sources)).use { jar ->
            jar.putNextEntry(JarEntry("dev/jdx/fixtures/KotlinMembers.kt"))
            jar.write("class KotlinMembers { fun originalName(value: Int): Int = \"".toByteArray())
            jar.closeEntry()
        }
        val outcome = JdxService.body(
            "dev.jdx.fixtures.KotlinMembers#originalName(int)",
            RootsSpec(jarSpecs = listOf(binary.toString()), includeJdk = false),
            BodyOptions(
                kotlinUserHome = home,
                kotlinSidecarOs = ktOs,
                kotlinSidecarEnv = ktEnv,
                kotlinMode = KotlinMode.LEXER,
                decompiler = tempEngine(cache),
            ),
        )
        outcome.exitCode shouldBe 0
        val text = textOf(outcome)
        text shouldContain "reconstructed"
        text shouldNotContain "lexer scan"
        // issue #180: the degrade is loud, naming what the lexer could not scan
        text shouldContain "warning KOTLIN_LEXER_DEGRADED: kotlin lexer could not scan"
        text shouldContain "unclosed string"
        outcome.toJson("body") shouldContain "\"code\":\"KOTLIN_LEXER_DEGRADED\""
    }

    private fun bodyMode(
        home: Path,
        cache: Path,
        mode: KotlinMode,
        ref: String,
    ): ServiceOutcome = JdxService.body(
        ref,
        fixtureRoots(),
        BodyOptions(
            kotlinUserHome = home,
            kotlinSidecarOs = ktOs,
            kotlinSidecarEnv = ktEnv,
            kotlinMode = mode,
            decompiler = tempEngine(cache),
        ),
    )

    @Test
    fun `doc without a sidecar names the install hint`(@TempDir home: Path) {
        // `doc` has no decompiled path (reconstruction carries no KDoc), so
        // the missing sidecar is exit 1 with the `~`-relative hint — never
        // an absolute home path.
        val outcome = JdxService.doc(
            "dev.jdx.fixtures.KotlinShapesKt#extensionGreeting",
            fixtureRoots(),
            DocOptions(kotlinUserHome = home, kotlinSidecarOs = ktOs, kotlinSidecarEnv = ktEnv),
        )
        outcome.exitCode shouldBe 1
        val text = textOf(outcome)
        text shouldContain "kotlin-compiler-embeddable-2.4.20.jar not installed under <cache-dir>/kotlin"
        text shouldNotContain home.toString()
    }
}

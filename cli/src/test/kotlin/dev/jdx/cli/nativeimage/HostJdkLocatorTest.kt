package dev.jdx.cli.nativeimage

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.property.Arb
import io.kotest.property.arbitrary.int
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/**
 * The native binary's JDK lookup (issue #31) must land on the JDK the POSIX launcher
 * would start, or the two builds describe different JDKs. Homes are stubs: a `release`
 * file, `lib/modules` and an executable `bin/java` that is never run.
 */
@DisabledOnOs(OS.WINDOWS, disabledReason = "the native binary is built for Linux and macOS; exec bits need POSIX")
class HostJdkLocatorTest {

    @TempDir
    lateinit var dir: Path

    private fun jdk(name: String, version: String, runtimeVersion: String? = null, modules: Boolean = true): Path {
        val home = dir.resolve(name)
        Files.createDirectories(home.resolve("bin"))
        Files.createDirectories(home.resolve("lib"))
        val java = Files.writeString(home.resolve("bin/java"), "#!/bin/sh\nexit 9\n")
        java.toFile().setExecutable(true)
        if (modules) Files.writeString(home.resolve("lib/modules"), "jimage")
        val runtimeLine = runtimeVersion?.let { "JAVA_RUNTIME_VERSION=\"$it\"\n" }.orEmpty()
        Files.writeString(home.resolve("release"), "IMPLEMENTOR=\"x\"\n${runtimeLine}JAVA_VERSION=\"$version\"\n")
        return home
    }

    /** No tool answers and no machine-wide default leaks in unless a test says so. */
    private fun locate(vararg env: Pair<String, String>, tool: (List<String>) -> String? = { null }): JdkLocation =
        HostJdkLocator(
            mapOf("JDX_JAVA_HOME_HELPER" to "$dir/none", "JDX_JVM_DEFAULT_DIR" to "$dir/none") + env,
            tool,
        ).locate()

    private fun found(location: JdkLocation): LocatedJdk = location.shouldBeInstanceOf<JdkLocation.Found>().jdk

    private fun missing(location: JdkLocation): String = location.shouldBeInstanceOf<JdkLocation.Missing>().message

    @Test
    fun `JAVA_HOME wins over PATH and the default dir`() {
        val home = jdk("a", "21.0.5", "21.0.5+11-LTS")
        val other = jdk("b", "25")
        val jdk = found(locate("JAVA_HOME" to "$home", "PATH" to "$other/bin", "JDX_JVM_DEFAULT_DIR" to "$other"))
        jdk.home shouldBe home
        jdk.version shouldBe Runtime.Version.parse("21.0.5+11-LTS")
    }

    @Test
    fun `a broken JAVA_HOME is an error, never a fall-through`() {
        val other = jdk("b", "25")
        missing(locate("JAVA_HOME" to "$dir/gone", "PATH" to "$other/bin")) shouldContain "JAVA_HOME is set to"
    }

    @Test
    fun `java on PATH is followed through symlinks to its home`() {
        val home = jdk("real", "25.0.1")
        val bin = Files.createDirectories(dir.resolve("links"))
        Files.createSymbolicLink(bin.resolve("java"), home.resolve("bin/java"))
        found(locate("PATH" to "$dir/none:$bin")).home shouldBe home.toRealPath()
    }

    @Test
    fun `a java shim with no home around it is asked where it lives`() {
        val home = jdk("real", "24")
        val shims = jdk("shims", "24", modules = false)
        val location = locate("PATH" to "$shims/bin") { command ->
            command.first() shouldBe "$shims/bin/java"
            "Property settings:\n    java.home = $home\n    java.version = 24\n"
        }
        found(location).home shouldBe home
    }

    @Test
    fun `the default dir is the last resort and nothing at all names --no-jdk`() {
        val home = jdk("default", "21")
        found(locate("JDX_JVM_DEFAULT_DIR" to "$home")).home shouldBe home
        missing(locate()) shouldContain "--no-jdk"
    }

    @Test
    fun `an old JDK and one without lib modules are refused by name`() {
        missing(locate("JAVA_HOME" to "${jdk("old", "17.0.2")}")) shouldContain "requires Java 21+"
        missing(locate("JAVA_HOME" to "${jdk("bare", "21", modules = false)}")) shouldContain "no lib/modules"
    }

    @Test
    fun `any feature release round-trips through the release file`() {
        runBlocking {
            checkAll(50, Arb.int(21..99), Arb.int(0..40)) { feature, update ->
                val version = if (update == 0) "$feature" else "$feature.0.$update"
                val home = jdk("v$feature-$update", version)
                HostJdkLocator.readVersion(home) shouldBe Runtime.Version.parse(version)
            }
        }
    }

    @Test
    fun `only commands that read no class run without a JDK`() {
        NativeMain.needsJdk(arrayOf("members", "a.B")) shouldBe true
        NativeMain.needsJdk(arrayOf("members", "a.B", "--no-jdk")) shouldBe false
        NativeMain.needsJdk(arrayOf("--json", "version")) shouldBe false
        NativeMain.needsJdk(emptyArray()) shouldBe false
    }
}

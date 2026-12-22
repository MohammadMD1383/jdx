package dev.jdx.cli.nativeimage

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/** A JDK the native binary reads classes from: its home, and the version its `release` file states. */
internal data class LocatedJdk(val home: Path, val version: Runtime.Version)

/** Outcome of [HostJdkLocator.locate]; [Missing] carries the launcher's own one-line message. */
internal sealed interface JdkLocation {
    data class Found(val jdk: LocatedJdk) : JdkLocation
    data class Missing(val message: String) : JdkLocation
}

/**
 * Finds the JDK the native binary answers about, in the POSIX launcher's order
 * (`app/src/main/scripts/jdx`): `$JAVA_HOME`, `java` on `PATH`, `/usr/libexec/java_home`
 * on macOS, then `$JDX_JVM_DEFAULT_DIR` (default `/usr/lib/jvm/default`). Following the
 * same order is what makes both builds describe the same JDK.
 *
 * Unlike the launcher it does not start `java`: the version comes from the JDK's
 * `release` file, and a home counts only when it holds `lib/modules`, the file the
 * `jrt:/` filesystem reads. A `java` on `PATH` that is a shim or a stub (jenv, asdf,
 * macOS `/usr/bin/java`) has no home around it, so only that case asks it where it lives.
 */
internal class HostJdkLocator(
    private val env: Map<String, String> = System.getenv(),
    private val runTool: (List<String>) -> String? = ::captureTool,
) {
    fun locate(): JdkLocation {
        val javaHome = env["JAVA_HOME"].orEmpty()
        if (javaHome.isNotEmpty()) {
            // Set but broken is a loud error, never a silent fall-through (D-026).
            if (!Files.isExecutable(Path.of(javaHome, "bin", "java"))) {
                return JdkLocation.Missing(
                    "JAVA_HOME is set to '$javaHome' but \$JAVA_HOME/bin/java is not an executable",
                )
            }
            return inspect(Path.of(javaHome))
        }
        val home = homeFromPath() ?: homeFromMacHelper() ?: homeFromDefaultDir()
            ?: return JdkLocation.Missing(
                "no Java runtime found — set JAVA_HOME, add java to PATH, or point JDX_JVM_DEFAULT_DIR at a JDK " +
                    "(the native jdx needs Java $MINIMUM_JAVA_MAJOR+ only to read JDK classes; " +
                    "pass --no-jdk to query jars without one)",
            )
        return inspect(home)
    }

    private fun inspect(home: Path): JdkLocation {
        if (!Files.isRegularFile(home.resolve(MODULES))) {
            return JdkLocation.Missing("'$home' has no lib/modules — the native jdx reads JDK classes from that file")
        }
        val version = readVersion(home)
            ?: return JdkLocation.Missing("no Java version in '${home.resolve("release")}'")
        if (version.feature() < MINIMUM_JAVA_MAJOR) {
            return JdkLocation.Missing(
                "jdx requires Java $MINIMUM_JAVA_MAJOR+, but '$home' is version '$version' — set JAVA_HOME to a newer JDK",
            )
        }
        return JdkLocation.Found(LocatedJdk(home, version))
    }

    private fun homeFromPath(): Path? {
        val java = env["PATH"].orEmpty().split(java.io.File.pathSeparator)
            .filter { it.isNotEmpty() }
            .map { Path.of(it, "java") }
            .firstOrNull { Files.isRegularFile(it) && Files.isExecutable(it) }
            ?: return null
        val around = runCatching { java.toRealPath().parent?.parent }.getOrNull()
        if (around != null && Files.isRegularFile(around.resolve(MODULES))) return around
        return runTool(listOf("$java", "-XshowSettings:properties", "-version"))
            ?.lineSequence()
            ?.map { it.trim() }
            ?.firstOrNull { it.startsWith("java.home = ") }
            ?.let { Path.of(it.removePrefix("java.home = ")) }
    }

    private fun homeFromMacHelper(): Path? {
        val helper = env["JDX_JAVA_HOME_HELPER"] ?: "/usr/libexec/java_home"
        if (!Files.isExecutable(Path.of(helper))) return null
        val answer = runTool(listOf(helper, "-v", "$MINIMUM_JAVA_MAJOR")) ?: runTool(listOf(helper))
        return answer?.trim()?.takeIf { it.isNotEmpty() }?.let { Path.of(it) }
            ?.takeIf { Files.isExecutable(it.resolve("bin/java")) }
    }

    private fun homeFromDefaultDir(): Path? =
        Path.of(env["JDX_JVM_DEFAULT_DIR"] ?: "/usr/lib/jvm/default")
            .takeIf { Files.isExecutable(it.resolve("bin/java")) }

    internal companion object {
        const val MINIMUM_JAVA_MAJOR: Int = 21
        private const val MODULES = "lib/modules"

        /**
         * `JAVA_RUNTIME_VERSION` (what `java.runtime.version` reports) when the vendor
         * writes it, `JAVA_VERSION` otherwise. Null when neither parses.
         */
        fun readVersion(home: Path): Runtime.Version? {
            val values = runCatching { Files.readAllLines(home.resolve("release")) }.getOrNull().orEmpty()
                .filter { '=' in it }
                .associate { it.substringBefore('=').trim() to it.substringAfter('=').trim().trim('"') }
            return listOf("JAVA_RUNTIME_VERSION", "JAVA_VERSION").firstNotNullOfOrNull { key ->
                values[key]?.let { runCatching { Runtime.Version.parse(it) }.getOrNull() }
            }
        }

        /** Combined output of [command], or null when it cannot start, fails, or takes over 10 s. */
        private fun captureTool(command: List<String>): String? = runCatching {
            val process = ProcessBuilder(command).redirectErrorStream(true).start()
            val text = process.inputStream.bufferedReader().readText()
            text.takeIf { process.waitFor(10, TimeUnit.SECONDS) && process.exitValue() == 0 }
        }.getOrNull()
    }
}

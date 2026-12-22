package dev.jdx.cli.nativeimage

import dev.jdx.cli.runCli
import dev.jdx.index.artifact.HostJdk
import kotlin.system.exitProcess

/**
 * Entry point of the native binary (issue #31). The JVM build starts at `dev.jdx.cli.main`.
 *
 * The launcher script finds a JDK and starts it; here nothing runs on that JDK, but it is
 * still the one being described. So this publishes it where the shared code looks:
 * `java.home` (the `jrt:/` filesystem, `src.zip`, `ct.sym`, `javap`) and its version.
 */
public object NativeMain {
    @JvmStatic
    public fun main(args: Array<String>) {
        when (val location = HostJdkLocator().locate()) {
            is JdkLocation.Found -> publish(location.jdk)
            is JdkLocation.Missing -> if (needsJdk(args)) {
                System.err.println("jdx: ${location.message}")
                exitProcess(6)
            } else {
                // Never null: shared code builds paths from it. Nothing exists there.
                System.setProperty("java.home", "/no-jdk")
            }
        }
        runCli(args)
    }

    private fun publish(jdk: LocatedJdk) {
        // A JVM reports its home with symlinks resolved (`/usr/lib/jvm/default` is one).
        System.setProperty("java.home", runCatching { jdk.home.toRealPath() }.getOrDefault(jdk.home).toString())
        System.setProperty("java.version", jdk.version.toString().substringBefore('+'))
        System.setProperty("java.runtime.version", jdk.version.toString())
        System.setProperty(HostJdk.VERSION_PROPERTY, jdk.version.toString())
    }

    /** Commands that never read a class, and queries that opt out of the JDK, run without one. */
    internal fun needsJdk(args: Array<String>): Boolean {
        if ("--no-jdk" in args) return false
        val first = args.firstOrNull { it != "--json" } ?: return false
        return first !in setOf("version", "help", "--version", "--help", "-h")
    }
}

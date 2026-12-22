package dev.jdx.index.artifact

/**
 * The JDK whose classes this process answers about.
 *
 * On a JVM that is the running JDK. In the native binary (issue #31) there is no
 * running JDK: `Runtime.version()` is then the version of the GraalVM that built the
 * image, while `java.home` is the JDK the binary found on this machine. Every rule that
 * depends on the JDK release (multi-release selection, cache keys, the newest
 * class-file version we accept, `since`) must follow the JDK being read, so it asks
 * here and never `Runtime.version()` directly.
 */
public object HostJdk {
    /** Set by the native entry point to the discovered JDK's version; unset on a JVM. */
    public const val VERSION_PROPERTY: String = "jdx.host.jdk.version"

    /** The version of the JDK being read. An unparseable override falls back to the runtime's own. */
    public fun version(): Runtime.Version = versionFrom(System.getProperty(VERSION_PROPERTY))

    internal fun versionFrom(override: String?): Runtime.Version =
        override?.let { raw -> runCatching { Runtime.Version.parse(raw) }.getOrNull() }
            ?: Runtime.version()

    /** The feature release (`21`, `25`) of [version]. */
    public fun feature(): Int = version().feature()
}

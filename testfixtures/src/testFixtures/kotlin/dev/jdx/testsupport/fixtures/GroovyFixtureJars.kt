package dev.jdx.testsupport.fixtures

import java.io.File

/**
 * The Groovy fixtures (issue #30), built by `:testfixtures:groovyJar` into
 * `build/groovy-fixtures/`. Resolved by walking up, like [MrFixtureJars].
 */
object GroovyFixtureJars {

    /** The compiled Groovy fixture jar. */
    fun jar(): File = jarOrNull() ?: error("Groovy fixture jar not found: build :testfixtures:jar first")

    /** Whether the jar is there; suites skip rather than fail without it (issue #66). */
    fun available(): Boolean = jarOrNull() != null

    private fun jarOrNull(): File? =
        generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }
            .map { File(it, "testfixtures/build/groovy-fixtures") }
            .firstOrNull { it.isDirectory }
            ?.listFiles { file -> file.extension == "jar" && file.name.startsWith("groovy-fixtures-") }
            ?.singleOrNull()
}

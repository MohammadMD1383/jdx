package dev.jdx.testsupport.fixtures

import java.io.File

/**
 * The Scala fixtures (issue #30): `src/scalaShared` compiled by both real compilers,
 * plus each version's own shapes, and the two real `scala-library` jars beside them.
 * Built by `:testfixtures:scala2Jar`, `scala3Jar` and `scalaLibraries`.
 *
 * Same two traps as [DiffFixtureJars]: not `build/libs`, and not a `testfixtures-` name.
 */
object ScalaFixtureJars {

    /** System property carrying `testfixtures/build` into the test JVM, when wired. */
    const val DIR_PROPERTY: String = "jdx.scalaFixturesBuildDir"

    /** The fixtures as Scala [version] (`2` or `3`) compiled them. */
    fun jar(version: Int): File = single("scala-fixtures", "scala-fixtures-$version-")

    /** The `-sources.jar` of [jar]. */
    fun sourcesJar(version: Int): File = File(jar(version).path.removeSuffix(".jar") + "-sources.jar")

    /** `scala-library` 2.13: a few thousand classes with Scala 2 pickles. */
    fun scala2Library(): File = single("scala-libraries", "scala-library-2.")

    /** `scala-library` 3.x: the same library with TASTy. */
    fun scala3Library(): File = single("scala-libraries", "scala-library-3.")

    /** The `-sources.jar` of a [library] jar. */
    fun librarySources(library: File): File = File(library.path.removeSuffix(".jar") + "-sources.jar")

    /** Whether the corpus is there; suites skip rather than fail without it (issue #66). */
    fun available(): Boolean =
        runCatching { listOf(jar(2), jar(3), scala2Library(), scala3Library()) }.isSuccess

    private fun single(directory: String, prefix: String): File {
        val dir = File(buildDir(), directory)
        val jars = dir.listFiles { file -> file.extension == "jar" && file.name.startsWith(prefix) && !file.name.endsWith("-sources.jar") }?.toList().orEmpty()
        require(jars.size == 1) { "expected exactly one $prefix* jar in $dir, found: $jars (build :testfixtures:jar)" }
        return jars.single()
    }

    private fun buildDir(): File {
        System.getProperty(DIR_PROPERTY)?.let { return File(it) }
        return generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }
            .map { File(it, "testfixtures/build") }
            .firstOrNull { File(it, "scala-fixtures").isDirectory }
            ?: error("Scala fixture jars not found: set -D$DIR_PROPERTY=<testfixtures/build> or build :testfixtures:jar first")
    }
}

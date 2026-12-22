package dev.jdx.index.refs

import io.kotest.matchers.collections.shouldBeEmpty
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/**
 * The cache key hashes the class files in [EdgeCache.stampedClassNames]. A native image
 * (issue #31) carries a class file only when its metadata lists it, and a missing one does
 * not fail: the key just stops changing with that class. So the list is checked here.
 * To fix a failure, add `{ "glob": "<path>" }` for each class it names to `resources` there.
 */
class NativeImageMetadataTest {

    @Test
    fun `the native binary carries every class file the edge cache stamp reads`() {
        val root = generateSequence(Path.of("").toAbsolutePath()) { it.parent }
            .first { Files.exists(it.resolve("settings.gradle.kts")) }
        val metadata = Files.readString(root.resolve("app/src/nativeImage/metadata/reachability-metadata.json"))

        EdgeCache.stampedClassNames
            .filterNot { "\"${it.replace('.', '/')}.class\"" in metadata }
            .shouldBeEmpty()
    }
}

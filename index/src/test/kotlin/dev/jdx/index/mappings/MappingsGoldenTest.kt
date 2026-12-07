package dev.jdx.index.mappings

import dev.jdx.testsupport.golden.GoldenFiles
import java.io.File
import java.nio.file.Path
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test

/**
 * Goldens for `jdx mappings` (issue #230) over small hand-written mapping files
 * in `src/test/resources/mappings/` — never a full Minecraft mapping file.
 *
 * Rewrite with `./gradlew :index:tier2Test -Pgolden.update=true`, then read the
 * diff before committing.
 */
@Tag("tier2")
class MappingsGoldenTest {

    private val resources = Path.of("src/test/resources/mappings")

    @Test
    fun `text and json goldens over tiny v1, tiny v2 and proguard samples`() {
        val contents = buildMap {
            fun capture(key: String, file: String, query: String, from: String? = null, to: String? = null, limit: Int = 50) {
                val outcome = MappingService.lookup(query, resources.resolve(file), from, to, limit)
                put("$key.txt", outcome.renderText() + "\nexit ${outcome.exitCode}")
                put("$key.json", outcome.toJson("mappings"))
            }
            capture("v2_class_intermediary", "sample-v2.tiny", "class_1297")
            capture("v2_member_named", "sample-v2.tiny", "net.minecraft.entity.Entity#move")
            capture("v2_bare_obf_to_named", "sample-v2.tiny", "a", from = "official", to = "named")
            capture("v2_unmapped_named", "sample-v2.tiny", "net.minecraft.class_9999#method_1")
            capture("v2_limit", "sample-v2.tiny", "a", limit = 2)
            capture("v2_miss", "sample-v2.tiny", "doesNotExist")
            capture("v1_field", "sample-v1.tiny", "field_6012")
            capture("pg_class_obf", "sample.proguard", "a", from = "obfuscated")
            capture("pg_member_original", "sample.proguard", "com.example.mod.Engine#accepts")
        }
        GoldenFiles.verifyAll(File("src/test/resources/golden/mappings"), contents)
    }
}

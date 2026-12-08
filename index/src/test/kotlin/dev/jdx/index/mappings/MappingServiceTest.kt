package dev.jdx.index.mappings

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** Exit-code contract of `jdx mappings` behind the CLI (issue #230). */
class MappingServiceTest {

    @TempDir
    lateinit var dir: Path

    private fun file(name: String, text: String): Path = dir.resolve(name).also { Files.writeString(it, text) }

    private val tiny = "tiny\t2\t0\tofficial\tnamed\nc\ta\tcom/x/Foo\n\tm\t()V\ta\trun\n"

    @Test
    fun `found is exit 0 and names the file without its directory`() {
        val outcome = MappingService.lookup("Foo", file("m.tiny", tiny))
        outcome.shouldBeInstanceOf<MappingService.Outcome.Found>()
        outcome.exitCode shouldBe 0
        outcome.renderText() shouldBe "mappings matching 'Foo'\n" +
            "class com.x.Foo\n" +
            "  official  a\n" +
            "  named     com.x.Foo\n" +
            "source: m.tiny (tiny v2: official, named)"
        outcome.toJson("mappings") shouldContain "\"file\":\"m.tiny\""
        outcome.toJson("mappings") shouldContain "\"ok\":true"
    }

    @Test
    fun `nothing matched is exit 1`() {
        MappingService.lookup("Bar", file("m.tiny", tiny)).exitCode shouldBe 1
    }

    @Test
    fun `usage errors are exit 3`() {
        val f = file("m.tiny", tiny)
        MappingService.lookup("Foo", dir.resolve("missing.tiny")).let {
            it.exitCode shouldBe 3
            it.renderText() shouldContain "mapping file not found"
        }
        MappingService.lookup("Foo", dir).exitCode shouldBe 3
        MappingService.lookup("Foo", f, limit = -1).renderText() shouldBe "usage error: --limit must be >= 0, got -1"
        MappingService.lookup(" ", f).renderText() shouldBe "usage error: the name to look up is empty"
        MappingService.lookup("Foo", f, from = "yarn").let {
            it.exitCode shouldBe 3
            it.toJson("mappings") shouldContain "\"ok\":false"
            it.renderText() shouldContain "unknown --from namespace 'yarn' (this file has: official, named)"
        }
    }

    @Test
    fun `unreadable or unrecognised files are exit 5`() {
        MappingService.lookup("Foo", file("notes.txt", "hello\n")).let {
            it.exitCode shouldBe 5
            it.renderText() shouldContain "artifact read error: notes.txt: not a Tiny v1, Tiny v2, ProGuard, SRG or TSRG mapping file"
        }
        val binary = dir.resolve("m.bin").also { Files.write(it, byteArrayOf(0x50, 0x4b, 0xff.toByte(), 0xfe.toByte())) }
        MappingService.lookup("Foo", binary).let {
            it.exitCode shouldBe 5
            it.renderText() shouldBe "artifact read error: m.bin is not UTF-8 text"
        }
    }

    @Test
    fun `skipped lines surface as warnings`() {
        val outcome = MappingService.lookup("Foo", file("m.tiny", tiny + "zzz\n"))
        outcome.renderText() shouldContain "warning MAPPING_LINE_SKIPPED: line 4 skipped: unknown row 'zzz'"
        outcome.toJson("mappings") shouldContain "\"code\":\"MAPPING_LINE_SKIPPED\""
    }
}

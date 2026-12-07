package dev.jdx.index.service

import dev.jdx.core.rpc.RpcCommand
import dev.jdx.core.rpc.RpcRequest
import dev.jdx.index.mappings.MappingService
import dev.jdx.index.service.JdxService.RootsSpec
import dev.jdx.index.workspace.InMemoryWorkspaceStore
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** `mappings` on the wire (issue #227): the dispatch is the CLI lookup, byte for byte. */
class MappingsDispatchTest {

    @TempDir
    lateinit var dir: Path

    private val tiny = "tiny\t2\t0\tofficial\tintermediary\tnamed\n" +
        "c\ta\tnet/minecraft/class_1297\tnet/minecraft/entity/Entity\n" +
        "\tm\t()V\tb\tmethod_5773\ttick\n"

    private fun mappingFile(): Path = dir.resolve("mappings.tiny").also { Files.writeString(it, tiny) }

    private val noRoots = RootsSpec(jarSpecs = emptyList(), includeJdk = false)

    private fun dispatch(query: String, params: Map<String, String>): JdxService.ServiceOutcome =
        JdxService.dispatch(RpcRequest(RpcCommand.MAPPINGS, query, params), noRoots)

    @Test
    fun `a found name answers the same envelope as the CLI lookup`() {
        val file = mappingFile()
        val outcome = dispatch("class_1297", mapOf("mappings" to file.toString()))
        outcome.shouldBeInstanceOf<JdxService.ServiceOutcome.Mappings>()
        outcome.exitCode shouldBe 0
        outcome.toJson("mappings") shouldBe MappingService.lookup("class_1297", file).toJson("mappings")
        outcome.renderText() shouldBe MappingService.lookup("class_1297", file).renderText()
        outcome.toJson("mappings") shouldContain "net.minecraft.entity.Entity"
    }

    @Test
    fun `from, to and limit forward like the CLI flags`() {
        val file = mappingFile()
        val params = mapOf("mappings" to file.toString(), "from" to "named", "to" to "official", "limit" to "1")
        dispatch("Entity#tick", params).toJson("mappings") shouldBe
            MappingService.lookup("Entity#tick", file, from = "named", to = "official", limit = 1).toJson("mappings")
        // An empty from/to is the default (every namespace), as when the flag is absent.
        dispatch("Entity", mapOf("mappings" to file.toString(), "from" to "", "to" to " ")).toJson("mappings") shouldBe
            MappingService.lookup("Entity", file).toJson("mappings")
    }

    @Test
    fun `nothing matched is exit 1`() {
        dispatch("NoSuchName", mapOf("mappings" to mappingFile().toString())).exitCode shouldBe 1
    }

    @Test
    fun `usage errors are exit 3`() {
        dispatch("Entity", emptyMap()).let {
            it.exitCode shouldBe 3
            it.renderText() shouldContain "--mappings is required for mappings"
        }
        dispatch("Entity", mapOf("mappings" to " ")).exitCode shouldBe 3
        dispatch("Entity", mapOf("mappings" to dir.resolve("missing.tiny").toString())).let {
            it.exitCode shouldBe 3
            it.renderText() shouldContain "mapping file not found"
        }
        dispatch("Entity", mapOf("mappings" to "bad\u0000path")).let {
            it.exitCode shouldBe 3
            it.renderText() shouldContain "--mappings is not a valid path"
        }
        dispatch("Entity", mapOf("mappings" to mappingFile().toString(), "limit" to "x")).exitCode shouldBe 3
        dispatch("Entity", mapOf("mappings" to mappingFile().toString(), "to" to "yarn")).exitCode shouldBe 3
    }

    @Test
    fun `an unrecognised file is exit 5`() {
        val notes = dir.resolve("notes.txt").also { Files.writeString(it, "hello\n") }
        dispatch("Entity", mapOf("mappings" to notes.toString())).exitCode shouldBe 5
    }

    @Test
    fun `mappings needs no workspace or classpath`() {
        // Like `diff`: a missing workspace would otherwise be exit 4 before the lookup runs.
        val roots = JdxService.daemonRoots("no-such-workspace", "Entity", InMemoryWorkspaceStore(), RpcCommand.MAPPINGS)
        roots.shouldBeInstanceOf<DaemonRoots.Ready>()
        roots.roots shouldBe RootsSpec()
        JdxService.daemonRoots("no-such-workspace", "Entity", InMemoryWorkspaceStore(), RpcCommand.SHOW)
            .shouldBeInstanceOf<DaemonRoots.Failed>()
    }
}

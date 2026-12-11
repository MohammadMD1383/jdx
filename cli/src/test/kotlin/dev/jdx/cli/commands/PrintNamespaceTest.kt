package dev.jdx.cli.commands

import com.github.ajalt.clikt.core.CoreCliktCommand
import com.github.ajalt.clikt.core.parse
import dev.jdx.index.workspace.InMemoryWorkspaceStore
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail
import org.junit.jupiter.api.io.TempDir

/**
 * `--print-namespace NS` (issue #286): with `--mappings`, the answer's names
 * are printed in another namespace of the mapping file, headed by a `names:`
 * line. Runs in-process against the fixture jar with a hand-written Tiny v2
 * file whose `named` namespace renames fixture classes and members.
 */
@Tag("tier2")
class PrintNamespaceTest {

    private class TestExit(val code: Int) : RuntimeException()

    private val noExit: (Int) -> Nothing = { throw TestExit(it) }
    private val noDiscovery: ProjectDiscoveryFn = { _, _, _, _ -> null }
    private val noEnv: (String) -> String? = { null }

    @TempDir
    lateinit var dir: Path

    private fun fixtureJar(): File {
        val fixtures = System.getProperty("jdx.fixturesDir")?.let { File(it) }
            ?: fail("jdx.fixturesDir not set (root build wires it; see build.gradle.kts (#82))")
        return fixtures.listFiles { file ->
            file.isFile && file.name.startsWith("testfixtures-") && !file.name.endsWith("-sources.jar")
        }?.singleOrNull() ?: fail("expected exactly one binary fixture jar in $fixtures")
    }

    private fun mappingFile(): Path {
        val file = dir.resolve("fx.tiny")
        Files.writeString(
            file,
            "tiny\t2\t0\tintermediary\tnamed\n" +
                "c\tdev/jdx/fixtures/Generics\tcom/named/Box\n" +
                "\tm\t(Ljava/lang/Object;)Ljava/lang/Object;\tidentity\twrap\n" +
                "c\tdev/jdx/fixtures/CovariantOverrides\$Child\tcom/named/Kid\n" +
                "\tm\t()Ldev/jdx/fixtures/CovariantOverrides\$Child;\tcopy\tduplicate\n",
        )
        return file
    }

    private data class Run(val output: String, val exit: Int)

    private fun run(command: CoreCliktCommand, args: List<String>, mappings: Boolean = true): Run {
        val original = System.out
        val buffer = ByteArrayOutputStream()
        System.setOut(PrintStream(buffer))
        val exit = try {
            command.parse(
                listOf("--jars", fixtureJar().absolutePath, "--no-jdk", "--no-daemon") + args +
                    (if (mappings) listOf("--mappings", mappingFile().toString()) else emptyList()),
            )
            0
        } catch (e: TestExit) {
            e.code
        } finally {
            System.setOut(original)
        }
        return Run(buffer.toString(Charsets.UTF_8), exit)
    }

    private fun outline() = OutlineCommand(
        terminate = noExit, store = InMemoryWorkspaceStore(), getenv = noEnv, discover = noDiscovery,
        daemonRuntimeDir = null,
    )

    private fun show() = ShowCommand(
        terminate = noExit, store = InMemoryWorkspaceStore(), getenv = noEnv, discover = noDiscovery,
        daemonRuntimeDir = null,
    )

    private fun callers() = CallersCommand(
        terminate = noExit, store = InMemoryWorkspaceStore(), getenv = noEnv, discover = noDiscovery,
        daemonRuntimeDir = null,
    )

    @Test
    fun `outline prints the jar's names in the named namespace`() {
        val run = run(outline(), listOf("dev.jdx.fixtures.Generics", "--print-namespace", "named"))
        run.exit shouldBe 0
        run.output.lines().first() shouldBe
            "names: printed in named (the jar's names are intermediary) via fx.tiny (tiny v2)"
        run.output shouldContain "members of com.named.Box"
        run.output shouldContain "constructor public Box()"
        run.output shouldNotContain "dev.jdx.fixtures.Generics"
        // A bare member name with no digit (identity) is never rewritten out of context;
        // in Owner#member refs it is (see the json test). Intermediary names carry digits.
        run.output shouldContain "identity("
    }

    @Test
    fun `a translated ref keeps its mapped line above the names line`() {
        val run = run(callers(), listOf("com.named.Kid#duplicate()", "--print-namespace", "named"))
        run.exit shouldBe 0
        val lines = run.output.lines()
        lines[0] shouldContain "mapped: com.named.Kid#duplicate() (named) -> dev.jdx.fixtures.CovariantOverrides\$Child#copy"
        lines[1] shouldBe "names: printed in named (the jar's names are intermediary) via fx.tiny (tiny v2)"
        run.output shouldContain "com.named.Kid#duplicate("
    }

    @Test
    fun `json is rewritten and gains a names object`() {
        val run = run(show(), listOf("dev.jdx.fixtures.Generics", "--json", "--print-namespace", "named"))
        run.exit shouldBe 0
        val parsed = Json.parseToJsonElement(run.output).jsonObject
        parsed["names"].toString() shouldBe
            "{\"file\":\"fx.tiny\",\"format\":\"tiny v2\",\"from\":\"intermediary\",\"to\":\"named\"}"
        run.output shouldContain "com.named.Box"
        run.output shouldNotContain "dev.jdx.fixtures.Generics"
    }

    @Test
    fun `owner#member refs in json rows are rewritten member and all`() {
        val run = run(outline(), listOf("dev.jdx.fixtures.Generics", "--json", "--print-namespace", "named"))
        run.exit shouldBe 0
        run.output shouldContain "\"ref\":\"com.named.Box#wrap(java.lang.Object)\""
    }

    @Test
    fun `printing in the jar's own namespace changes nothing but the note`() {
        val plain = run(outline(), listOf("dev.jdx.fixtures.Generics"))
        val same = run(outline(), listOf("dev.jdx.fixtures.Generics", "--print-namespace", "intermediary"))
        same.exit shouldBe 0
        same.output.lines().first() shouldBe
            "names: printed as in the jar (no name in this answer maps to intermediary via fx.tiny)"
        // lines() drops the platform line breaks (CRLF on Windows) on both sides
        same.output.lines().drop(1) shouldBe plain.output.lines()
    }

    @Test
    fun `an unknown namespace and a missing mappings file are usage errors`() {
        val unknown = run(outline(), listOf("dev.jdx.fixtures.Generics", "--print-namespace", "yarn"))
        unknown.exit shouldBe 3
        unknown.output shouldContain "'yarn' is not a namespace of fx.tiny (namespaces: intermediary, named)"
        val alone = run(outline(), listOf("dev.jdx.fixtures.Generics", "--print-namespace", "named"), mappings = false)
        alone.exit shouldBe 3
        alone.output shouldContain "--print-namespace needs --mappings FILE"
    }
}

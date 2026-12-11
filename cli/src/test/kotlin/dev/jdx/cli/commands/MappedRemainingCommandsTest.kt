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
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail
import org.junit.jupiter.api.io.TempDir

/**
 * `--mappings` on the ref commands that lacked it (issue #287): outline,
 * samples, annotated and resolve, run in-process against the fixture jar with
 * a small hand-written Tiny v2 file that gives fixture classes "named" names.
 * Each command answers a named ref as the jar's own answer headed by the
 * `mapped:` line, and a ref the jar knows as typed runs unmapped.
 */
@Tag("tier2")
class MappedRemainingCommandsTest {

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
                "c\tdev/jdx/fixtures/ExpectedMembers\tcom/named/Expect\n" +
                "c\tdev/jdx/fixtures/CovariantOverrides\$Child\tcom/named/Kid\n" +
                "\tm\t()Ldev/jdx/fixtures/CovariantOverrides\$Child;\tcopy\tduplicate\n",
        )
        return file
    }

    private data class Run(val output: String, val exit: Int)

    private fun run(command: CoreCliktCommand, args: List<String>): Run {
        val original = System.out
        val buffer = ByteArrayOutputStream()
        System.setOut(PrintStream(buffer))
        val exit = try {
            command.parse(
                listOf("--jars", fixtureJar().absolutePath, "--no-jdk", "--no-daemon") + args +
                    listOf("--mappings", mappingFile().toString()),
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

    private fun samples() = SamplesCommand(
        terminate = noExit, store = InMemoryWorkspaceStore(), getenv = noEnv, discover = noDiscovery,
        daemonRuntimeDir = null,
    )

    private fun annotated() = AnnotatedCommand(
        terminate = noExit, store = InMemoryWorkspaceStore(), getenv = noEnv, discover = noDiscovery,
        daemonRuntimeDir = null,
    )

    private fun resolve() = ResolveCommand(
        terminate = noExit, store = InMemoryWorkspaceStore(), getenv = noEnv, discover = noDiscovery,
        daemonRuntimeDir = null,
    )

    @Test
    fun `outline answers a named type through the mapping`() {
        val run = run(outline(), listOf("com.named.Box"))
        run.exit shouldBe 0
        run.output shouldContain "mapped: com.named.Box (named) -> dev.jdx.fixtures.Generics (intermediary)"
        run.output shouldContain "identity"
    }

    @Test
    fun `outline json carries the mapping object`() {
        val run = run(outline(), listOf("com.named.Box", "--json"))
        run.exit shouldBe 0
        run.output shouldContain "\"command\":\"outline\""
        run.output shouldContain "\"mapping\":"
    }

    @Test
    fun `samples answers a named member ref through the mapping`() {
        val run = run(samples(), listOf("com.named.Kid#duplicate()"))
        run.exit shouldBe 0
        run.output shouldContain "mapped: com.named.Kid#duplicate() (named) -> dev.jdx.fixtures.CovariantOverrides\$Child#copy (intermediary)"
        run.output shouldContain "example dev.jdx.fixtures.CovariantOverrides\$Child#copy("
    }

    @Test
    fun `annotated answers a named annotation type through the mapping`() {
        val run = run(annotated(), listOf("com.named.Expect", "--limit", "500"))
        run.exit shouldBe 0
        run.output shouldContain "mapped: com.named.Expect (named) -> dev.jdx.fixtures.ExpectedMembers (intermediary)"
        run.output shouldContain "dev.jdx.fixtures.Generics"
    }

    @Test
    fun `resolve answers a named ref through the mapping`() {
        val run = run(resolve(), listOf("com.named.Box"))
        run.exit shouldBe 0
        run.output shouldContain "mapped: com.named.Box (named) -> dev.jdx.fixtures.Generics (intermediary)"
        run.output shouldContain "dev.jdx.fixtures.Generics"
    }

    @Test
    fun `resolve matches a bare simple name in the file`() {
        val run = run(resolve(), listOf("Box"))
        run.exit shouldBe 0
        run.output shouldContain "mapped: Box (named) -> dev.jdx.fixtures.Generics (intermediary)"
    }

    @Test
    fun `a ref the jar knows as typed runs unmapped`() {
        val run = run(outline(), listOf("dev.jdx.fixtures.Generics"))
        run.exit shouldBe 0
        run.output shouldNotContain "mapped:"
    }

    @Test
    fun `a name the file does not know keeps the as-typed failure`() {
        run(outline(), listOf("com.named.Nope")).exit shouldBe 1
    }
}

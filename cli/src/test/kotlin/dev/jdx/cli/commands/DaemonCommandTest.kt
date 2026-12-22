package dev.jdx.cli.commands

import com.github.ajalt.clikt.core.parse
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Path

/** Tier 1: daemon flag handling never touches a real socket — temp runtime dir, stub spawner. */
class DaemonCommandTest {

    @TempDir
    lateinit var tempDir: Path

    private fun env(): DaemonEnv = DaemonEnv(tempDir, "java-stub", "cp-stub")

    /** Runs [block] with stdout captured; returns what it printed. */
    private fun capturedStdout(block: () -> Unit): String {
        val sink = ByteArrayOutputStream()
        val previous = System.out
        System.setOut(PrintStream(sink))
        try {
            block()
        } finally {
            System.setOut(previous)
        }
        return sink.toString(Charsets.UTF_8)
    }

    @Test
    fun `formatUptime stays short`() {
        formatUptime(0) shouldBe "0s"
        formatUptime(12) shouldBe "12s"
        formatUptime(90) shouldBe "1m 30s"
        formatUptime(5 * 60L) shouldBe "5m 00s"
        formatUptime(2 * 3600 + 5 * 60) shouldBe "2h 05m"
        formatUptime(-3) shouldBe "0s"
    }

    @Test
    fun `indexed artifacts zero is labeled live-roots-first`() {
        // Issue #4: bare "0" read as a broken/empty daemon; label it and point at the opt-in cache.
        formatIndexedArtifactsStatus(0) shouldBe
            "indexed artifacts: 0 (live-roots-first — edge cache empty or off; JDX_INDEX_CACHE=1, see #5)"
        formatIndexedArtifactsStatus(0, 0) shouldBe formatIndexedArtifactsStatus(0)
    }

    @Test
    fun `indexed artifacts reports the edge cache count and size`() {
        // Issue #236: a real count from the opt-in edge cache, with its size.
        formatIndexedArtifactsStatus(12, 28L * 1024 * 1024) shouldBe
            "indexed artifacts: 12 (edge cache, 28 MB; queries still read live roots)"
        formatIndexedArtifactsStatus(1, 512) shouldBe
            "indexed artifacts: 1 (edge cache, 512 B; queries still read live roots)"
    }

    @Test
    fun `indexed artifacts names stale cache files`() {
        // Issue #257: files the next query would not serve are named and point at gc.
        formatIndexedArtifactsStatus(12, 28L * 1024 * 1024, 3) shouldBe
            "indexed artifacts: 12 (edge cache, 28 MB; 3 stale, run jdx cache gc; queries still read live roots)"
        formatIndexedArtifactsStatus(0, 0, 2) shouldBe
            "indexed artifacts: 0 (live-roots-first — edge cache empty or off; JDX_INDEX_CACHE=1, see #5; 2 stale, run jdx cache gc)"
        formatIndexedArtifactsStatus(1, 512, 0) shouldBe formatIndexedArtifactsStatus(1, 512)
    }

    @Test
    fun `status on a stopped daemon exits 1`() {
        var code = -1
        val out = capturedStdout {
            try {
                DaemonStatusCommand(env()) { throw DaemonExit(it) }.parse(listOf("--workspace", "ws1"))
            } catch (e: DaemonExit) {
                code = e.code
            }
        }
        code shouldBe 1
        out shouldContain "not running"
        out shouldContain "ws1"
    }

    @Test
    fun `stop on a stopped daemon exits 1`() {
        var code = -1
        val out = capturedStdout {
            try {
                DaemonStopCommand(env()) { throw DaemonExit(it) }.parse(emptyList())
            } catch (e: DaemonExit) {
                code = e.code
            }
        }
        code shouldBe 1
        out shouldContain "not running"
    }

    @Test
    fun `a native binary starts its daemon from itself, a JVM from its classpath (issue 31)`() {
        env().launchPrefix() shouldBe listOf("java-stub", "-cp", "cp-stub", "dev.jdx.cli.JdxCliKt")
        env().copy(nativeExe = "/opt/jdx").launchPrefix() shouldBe listOf("/opt/jdx")
    }

    @Test
    fun `status json on a stopped daemon is an ok-false envelope`() {
        var code = -1
        val out = capturedStdout {
            try {
                DaemonStatusCommand(env()) { throw DaemonExit(it) }.parse(listOf("--json"))
            } catch (e: DaemonExit) {
                code = e.code
            }
        }
        code shouldBe 1
        val root = Json.parseToJsonElement(out.trim()).jsonObject
        root["ok"]!!.jsonPrimitive.content shouldBe "false"
        root["command"]!!.jsonPrimitive.content shouldBe "daemon"
        root["result"]!!.jsonObject["running"]!!.jsonPrimitive.content shouldBe "false"
    }

    @Test
    fun `start without a runtime dir exits 3`() {
        var code = -1
        val out = capturedStdout {
            try {
                val noRuntime = DaemonEnv(null, "java-stub", "cp-stub")
                DaemonStartCommand(noRuntime) { throw DaemonExit(it) }.parse(emptyList())
            } catch (e: DaemonExit) {
                code = e.code
            }
        }
        code shouldBe 3
        out shouldContain "socket directory"
    }

    @Test
    fun `start with a bad idle exits 3`() {
        var code = -1
        val out = capturedStdout {
            try {
                DaemonStartCommand(env()) { throw DaemonExit(it) }
                    .parse(listOf("--idle", "soon"))
            } catch (e: DaemonExit) {
                code = e.code
            }
        }
        code shouldBe 3
        out shouldContain "invalid --idle"
    }

    @Test
    fun `a failed spawn exits 6`() {
        var code = -1
        val out = capturedStdout {
            try {
                // The default test spawner returns null: the spawn always fails.
                testDaemonGroup(tempDir) { throw DaemonExit(it) }
                    .let { group ->
                        group.parse(listOf("start", "--workspace", "ws2", "--idle", "0"))
                    }
            } catch (e: DaemonExit) {
                code = e.code
            }
        }
        code shouldBe 6
        out shouldContain "spawner failed"
    }

    @Test
    fun `the null device is NUL on Windows and dev-null elsewhere`() {
        nullDeviceName("Windows 11") shouldBe "NUL"
        nullDeviceName("Windows 10") shouldBe "NUL"
        nullDeviceName("Linux") shouldBe "/dev/null"
        nullDeviceName("Mac OS X") shouldBe "/dev/null"
    }

    @Test
    fun `control paths exit 3 on an over-long socket dir`() {
        var code = -1
        val longDir = java.nio.file.Paths.get("/" + "a".repeat(200))
        val out = capturedStdout {
            try {
                controlPaths(DaemonEnv(longDir, "java-stub", "cp-stub"), "ws1", false, { throw DaemonExit(it) })
            } catch (e: DaemonExit) {
                code = e.code
            }
        }
        code shouldBe 3
        out shouldContain "JDX_RUNTIME_DIR"
    }

    @Test
    fun `control paths json on an over-long socket dir is an ok-false envelope`() {
        var code = -1
        val longDir = java.nio.file.Paths.get("/" + "a".repeat(200))
        val out = capturedStdout {
            try {
                controlPaths(
                    DaemonEnv(longDir, "java-stub", "cp-stub"), "ws1", true,
                    { throw DaemonExit(it) }, osName = "Linux",
                )
            } catch (e: DaemonExit) {
                code = e.code
            }
        }
        code shouldBe 3
        val root = Json.parseToJsonElement(out.trim()).jsonObject
        root["ok"]!!.jsonPrimitive.content shouldBe "false"
        root["command"]!!.jsonPrimitive.content shouldBe "daemon"
    }

    @Test
    fun `daemon ownership needs the daemon run argv`() {
        isJdxDaemonCommandLine("/usr/lib/jvm/java -cp x dev.jdx.cli.JdxCliKt daemon run --workspace ws", emptyList()) shouldBe true
        isJdxDaemonCommandLine("", listOf("dev.jdx.cli.JdxCliKt", "daemon", "run", "--workspace", "ws")) shouldBe true
        isJdxDaemonCommandLine("", listOf("dev.jdx.cli.JdxCliKt", "daemon", "status")) shouldBe false
        isJdxDaemonCommandLine("/usr/bin/sleep 30", listOf("30")) shouldBe false
        isJdxDaemonCommandLine("", emptyList()) shouldBe false
    }

    @Test
    fun `stop on a missing daemon sweeps stale files and exits 1`() {
        val socket = tempDir.resolve("abcdef0123456789-v1.sock")
        val pidFile = tempDir.resolve("abcdef0123456789-v1.pid")
        java.nio.file.Files.writeString(socket, "stale")
        java.nio.file.Files.writeString(pidFile, "stale")
        val outcome = stopDaemon(dev.jdx.cli.commands.DaemonControl(socket, pidFile, tempDir.resolve("x.log")))
        outcome shouldBe StopOutcome.NOT_RUNNING
        java.nio.file.Files.exists(socket) shouldBe false
        java.nio.file.Files.exists(pidFile) shouldBe false
    }

    @Test
    fun `status help describes the edge cache count, not a permanent zero`() {
        // Issue #311: since 1.8.10 indexed artifacts counts the JDX_INDEX_CACHE edge cache.
        val help = DaemonStatusCommand(env = env()).getFormattedHelp().orEmpty().replace(Regex("\\s+"), " ")
        help shouldContain "JDX_INDEX_CACHE=1"
        help shouldContain "jdx cache gc"
        (help.contains("stays 0") || help.contains("no persistent index yet")) shouldBe false
    }
}

package dev.jdx.cli.service

import dev.jdx.core.rpc.RPC_VERSION
import dev.jdx.server.DaemonStatusSnapshot
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.property.Arb
import io.kotest.property.arbitrary.filter
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions

class DoctorServiceTest {

    private fun runningSnapshot(workspace: String): DaemonStatusSnapshot = DaemonStatusSnapshot(
        workspace = workspace,
        uptimeSeconds = 7,
        queryCount = 3,
        indexedArtifacts = 0,
        rpcVersion = RPC_VERSION,
        appVersion = "test-0.0.0",
        pid = 123,
        memoryUsedMb = 4,
    )

    private val expectedNames = listOf(
        "jdk", "jrt", "javap", "jdk-sources", "cache",
        "config", "index", "kotlin", "appcds", "daemon", "workspace", "setup",
    )

    private fun isPosixFs(): Boolean =
        java.nio.file.FileSystems.getDefault().supportedFileAttributeViews().contains("posix")

    @Test
    fun `a healthy environment reports twelve rows and exits zero`() {
        val service = DoctorService(fakeEnvironment(tempDir("jdx-doctor-test-")))

        val report = service.probe()

        report.checks.map { it.name } shouldBe expectedNames
        report.hasFailures shouldBe false
        exitCodeFor(report) shouldBe 0
        report.checks.first { it.name == "jdk" }.detail shouldContain "26.0.2.1-test"
        report.checks.first { it.name == "javap" }.status shouldBe DoctorStatus.OK
    }

    @Test
    fun `a missing javap is a FAIL naming a full JDK`() {
        val service = DoctorService(
            fakeEnvironment(tempDir("jdx-doctor-test-"), javaHomeBinJavap = false),
        )

        val report = service.probe()

        val javap = report.checks.first { it.name == "javap" }
        javap.status shouldBe DoctorStatus.FAIL
        javap.detail shouldContain "full JDK"
        exitCodeFor(report) shouldBe 6
    }

    @Test
    fun `the javaHome javap wins over the PATH javap`() {
        val root = tempDir("jdx-doctor-test-")
        val service = DoctorService(
            fakeEnvironment(
                root,
                pathBinJavap = true,
                runner = cannedOutcome("17.0.0"),
            ),
        )

        val report = service.probe()

        // The stub runner answers for whichever executable is chosen; the detail names it.
        // javaHome/bin is resolved first, so its path must appear, not pathbin's.
        val javap = report.checks.first { it.name == "javap" }
        javap.detail shouldContain "jdk"
        javap.detail shouldNotContain "pathbin"
    }

    @Test
    fun `an old javap is a WARN about the differential oracle`() {
        val service = DoctorService(
            fakeEnvironment(tempDir("jdx-doctor-test-"), runner = cannedOutcome("1.8.0_292")),
        )

        val report = service.probe()

        val javap = report.checks.first { it.name == "javap" }
        javap.status shouldBe DoctorStatus.WARN
        javap.detail shouldContain "older"
        exitCodeFor(report) shouldBe 0
    }

    @Test
    fun `a crashing javap is a FAIL with its exit code`() {
        val service = DoctorService(
            fakeEnvironment(tempDir("jdx-doctor-test-"), runner = cannedOutcome("boom", exitCode = 1)),
        )

        val report = service.probe()

        val javap = report.checks.first { it.name == "javap" }
        javap.status shouldBe DoctorStatus.FAIL
        javap.detail shouldContain "exits 1"
        exitCodeFor(report) shouldBe 6
    }

    @Test
    fun `a throwing process runner becomes a FAIL row, never a crash`() {
        val service = DoctorService(
            fakeEnvironment(tempDir("jdx-doctor-test-"), runner = throwingRunner("fake explosion")),
        )

        val report = service.probe()

        val javap = report.checks.first { it.name == "javap" }
        javap.status shouldBe DoctorStatus.FAIL
        javap.detail shouldContain "fake explosion"
    }

    @Test
    fun `unparseable javap output is a FAIL naming the output`() {
        val service = DoctorService(
            fakeEnvironment(tempDir("jdx-doctor-test-"), runner = cannedOutcome("banana")),
        )

        val report = service.probe()

        val javap = report.checks.first { it.name == "javap" }
        javap.status shouldBe DoctorStatus.FAIL
        javap.detail shouldContain "banana"
    }

    @Test
    fun `an unreachable jrt is a FAIL with the reason`() {
        val root = tempDir("jdx-doctor-test-")
        val base = fakeEnvironment(root)
        val service = DoctorService(
            base.copy(runtime = RuntimeInfo("26-test", jrtReachable = false, jrtReason = "fake jrt down")),
        )

        val report = service.probe()

        val jrt = report.checks.first { it.name == "jrt" }
        jrt.status shouldBe DoctorStatus.FAIL
        jrt.detail shouldContain "fake jrt down"
        exitCodeFor(report) shouldBe 6
    }

    @Test
    fun `an unwritable cache is a FAIL`() {
        assumeTrue(System.getProperty("user.name") != "root", "root can write anywhere")
        assumeTrue(isPosixFs(), "POSIX permissions need a POSIX filesystem (skipped on Windows, #52)")
        val root = tempDir("jdx-doctor-test-")
        val service = DoctorService(
            fakeEnvironment(root, cacheSetup = {
                Files.setPosixFilePermissions(it, PosixFilePermissions.fromString("r-xr-xr-x"))
            }),
        )

        val report = service.probe()

        val cache = report.checks.first { it.name == "cache" }
        cache.status shouldBe DoctorStatus.FAIL
        cache.detail shouldContain "not writable"
        exitCodeFor(report) shouldBe 6
    }

    @Test
    fun `a missing cache is a WARN pointing at first use`() {
        val root = tempDir("jdx-doctor-test-")
        // fakeEnvironment always creates the cache root; remove it to simulate a fresh machine.
        val cacheRoot = root.resolve("home/.cache/jdx")
        val service = DoctorService(fakeEnvironment(root))
        Files.delete(cacheRoot)

        val report = service.probe()

        val cache = report.checks.first { it.name == "cache" }
        cache.status shouldBe DoctorStatus.WARN
        cache.detail shouldContain "created on first use"
        exitCodeFor(report) shouldBe 0
    }

    @Test
    fun `cache size reflects the files inside`() {
        val service = DoctorService(
            fakeEnvironment(
                tempDir("jdx-doctor-test-"),
                cacheSetup = { writeSizedFiles(it, 1024, 2048, 3072) },
            ),
        )

        val report = service.probe()

        val cache = report.checks.first { it.name == "cache" }
        cache.status shouldBe DoctorStatus.OK
        cache.detail shouldContain "6 KB"
    }

    @Test
    fun `jdk sources found via JAVA_HOME fallback is OK`() {
        val root = tempDir("jdx-doctor-test-")
        val envJdk = root.resolve("envjava").also { Files.createDirectories(it) }
        Files.createDirectories(envJdk.resolve("lib"))
        Files.write(envJdk.resolve("lib/src.zip"), byteArrayOf(0x50, 0x4b))
        val service = DoctorService(
            fakeEnvironment(root, srcZipPresent = false, envJavaHome = envJdk),
        )

        val report = service.probe()

        val sources = report.checks.first { it.name == "jdk-sources" }
        sources.status shouldBe DoctorStatus.OK
        sources.detail shouldContain envJdk.resolve("lib/src.zip").toString()
        exitCodeFor(report) shouldBe 0
    }

    @Test
    fun `javaHome src zip wins over JAVA_HOME`() {
        val root = tempDir("jdx-doctor-test-")
        val envJdk = root.resolve("envjava").also { Files.createDirectories(it) }
        Files.createDirectories(envJdk.resolve("lib"))
        Files.write(envJdk.resolve("lib/src.zip"), byteArrayOf(0x50, 0x4b))
        // srcZipPresent = true puts a src.zip under root/jdk, which must win.
        val service = DoctorService(
            fakeEnvironment(root, srcZipPresent = true, envJavaHome = envJdk),
        )

        val report = service.probe()

        val sources = report.checks.first { it.name == "jdk-sources" }
        sources.status shouldBe DoctorStatus.OK
        sources.detail shouldContain root.resolve("jdk/lib/src.zip").toString()
        sources.detail shouldNotContain "envjava"
    }

    @Test
    fun `missing jdk sources is a WARN naming the searched locations`() {
        val service = DoctorService(
            fakeEnvironment(tempDir("jdx-doctor-test-"), srcZipPresent = false),
        )

        val report = service.probe()

        val sources = report.checks.first { it.name == "jdk-sources" }
        sources.status shouldBe DoctorStatus.WARN
        // Separator-aware: the detail names a real searched path.
        sources.detail shouldContain "lib${java.io.File.separator}src.zip"
        sources.detail shouldContain "JDK sources unavailable"
        exitCodeFor(report) shouldBe 0
    }

    @Test
    fun `workspace detection finds the nearest build file upward`() {
        val root = tempDir("jdx-doctor-test-")
        val outer = root.resolve("outer").also { Files.createDirectories(it) }
        Files.write(outer.resolve("pom.xml"), byteArrayOf(0x3c))
        val cwd = outer.resolve("sub/inner").also { Files.createDirectories(it) }
        val service = DoctorService(fakeEnvironment(root, workingDir = cwd))

        val report = service.probe()

        val workspace = report.checks.first { it.name == "workspace" }
        workspace.status shouldBe DoctorStatus.OK
        workspace.detail shouldContain "project root"
        workspace.detail shouldContain "pom.xml"
        workspace.detail shouldContain outer.toString()
    }

    @Test
    fun `workspace row names the JDX_WORKSPACE selection`() {
        val service = DoctorService(
            fakeEnvironment(tempDir("jdx-doctor-test-"), workspaceEnv = "mc"),
        )

        val report = service.probe()

        val workspace = report.checks.first { it.name == "workspace" }
        workspace.status shouldBe DoctorStatus.OK
        workspace.detail shouldContain "workspace 'mc' (JDX_WORKSPACE)"
    }

    @Test
    fun `workspace row names the use default and counts stored workspaces`() {
        val service = DoctorService(
            fakeEnvironment(
                tempDir("jdx-doctor-test-"),
                workspaces = mapOf("mc" to listOf("a.jar"), "other" to emptyList()),
                activeWorkspace = "other",
            ),
        )

        val report = service.probe()

        val workspace = report.checks.first { it.name == "workspace" }
        workspace.status shouldBe DoctorStatus.OK
        workspace.detail shouldContain "workspace 'other' (default, jdx ws use)"
        workspace.detail shouldContain "2 workspace(s)"
    }

    @Test
    fun `workspace row on a fresh machine reports none and zero`() {
        val service = DoctorService(fakeEnvironment(tempDir("jdx-doctor-test-")))

        val report = service.probe()

        val workspace = report.checks.first { it.name == "workspace" }
        workspace.status shouldBe DoctorStatus.OK
        workspace.detail shouldContain "no named workspace"
        workspace.detail shouldContain "no project files"
        workspace.detail shouldContain "0 workspace(s)"
    }

    @Test
    fun `the setup row warns when opencode is unwired`() {
        val service = DoctorService(fakeEnvironment(tempDir("jdx-doctor-test-")))

        val report = service.probe()

        val setup = report.checks.first { it.name == "setup" }
        setup.status shouldBe DoctorStatus.WARN
        setup.detail shouldContain "opencode"
        setup.detail shouldContain "opencode not found on PATH"
        setup.detail shouldContain "jdx setup --agent opencode --scope project"
        exitCodeFor(report) shouldBe 0
    }

    /** Answers `opencode --version` with [versionOutput], every other tool with the modern javap stub. */
    private fun opencodeDispatchRunner(versionOutput: String): ProcessRunner = ProcessRunner { executable, _ ->
        if (executable.fileName.toString().startsWith("opencode")) {
            ProcessOutcome(0, versionOutput, "")
        } else {
            ProcessOutcome(0, "26.0.2.1", "")
        }
    }

    @Test
    fun `the setup row names the detected opencode v1 line`() {
        val service = DoctorService(
            fakeEnvironment(
                tempDir("jdx-doctor-test-"),
                runner = opencodeDispatchRunner("opencode 1.18.3"),
                opencodeBinaries = listOf("opencode"),
            ),
        )

        val report = service.probe()

        val setup = report.checks.first { it.name == "setup" }
        setup.status shouldBe DoctorStatus.WARN
        setup.detail shouldContain "opencode v1 (opencode 1.18.3)"
    }

    @Test
    fun `the setup row names the detected opencode v2 line`() {
        val root = tempDir("jdx-doctor-test-")
        val environment = fakeEnvironment(
            root,
            runner = opencodeDispatchRunner("opencode v0.0.0-next-17403"),
            opencodeBinaries = listOf("opencode"),
        )
        SetupService(environment.userHome, environment.workingDir).run(
            SetupService.SetupRequest(
                agent = SetupService.Agent.OPENCODE,
                scope = SetupService.Scope.PROJECT,
            ),
        )

        val report = DoctorService(environment).probe()

        val setup = report.checks.first { it.name == "setup" }
        setup.status shouldBe DoctorStatus.OK
        setup.detail shouldContain "opencode v2 (opencode v0.0.0-next-17403)"
        setup.detail shouldContain "installed"
    }

    @Test
    fun `the setup row falls back to the opencode2 shim`() {
        val service = DoctorService(
            fakeEnvironment(
                tempDir("jdx-doctor-test-"),
                runner = opencodeDispatchRunner("opencode2 v0.0.0-next-15806"),
                opencodeBinaries = listOf("opencode2"),
            ),
        )

        val report = service.probe()

        report.checks.first { it.name == "setup" }.detail shouldContain "opencode v2 (opencode2 v0.0.0-next-15806)"
    }

    @Test
    fun `a failing opencode probe reads as version unknown, never a crash`() {
        val runner = ProcessRunner { executable, _ ->
            if (executable.fileName.toString().startsWith("opencode")) {
                throw IOException("fake opencode explosion")
            } else {
                ProcessOutcome(0, "26.0.2.1", "")
            }
        }
        val service = DoctorService(
            fakeEnvironment(
                tempDir("jdx-doctor-test-"),
                runner = runner,
                opencodeBinaries = listOf("opencode"),
            ),
        )

        val report = service.probe()

        val setup = report.checks.first { it.name == "setup" }
        setup.status shouldBe DoctorStatus.WARN
        setup.detail shouldContain "opencode version unknown"
    }

    @Test
    fun `the setup row is OK once the project entry exists`() {
        val root = tempDir("jdx-doctor-test-")
        val environment = fakeEnvironment(root)
        SetupService(environment.userHome, environment.workingDir).run(
            SetupService.SetupRequest(
                agent = SetupService.Agent.OPENCODE,
                scope = SetupService.Scope.PROJECT,
            ),
        )

        val report = DoctorService(environment).probe()

        val setup = report.checks.first { it.name == "setup" }
        setup.status shouldBe DoctorStatus.OK
        setup.detail shouldContain "installed"
    }

    @Test
    fun `the setup row covers claude-code wiring and presence`() {
        val service = DoctorService(fakeEnvironment(tempDir("jdx-doctor-test-")))

        val report = service.probe()

        val setup = report.checks.first { it.name == "setup" }
        setup.status shouldBe DoctorStatus.WARN
        setup.detail shouldContain "claude-code"
        setup.detail shouldContain "claude-code not found on PATH"
        setup.detail shouldContain "jdx setup --agent claude-code --scope project"
    }

    @Test
    fun `the setup row names the detected claude-code binary`() {
        val runner = ProcessRunner { executable, _ ->
            // Extension-aware: on Windows the probe resolves claude.exe (see
            // toolFileNames), so compare the stem, not the raw file name.
            if (executable.fileName.toString().substringBefore(".") == "claude") {
                ProcessOutcome(0, "1.0.33 (Claude Code)", "")
            } else if (executable.fileName.toString().startsWith("opencode")) {
                throw IOException("no opencode here")
            } else {
                ProcessOutcome(0, "26.0.2.1", "")
            }
        }
        val service = DoctorService(
            fakeEnvironment(
                tempDir("jdx-doctor-test-"),
                runner = runner,
                claudeBinaries = listOf("claude"),
            ),
        )

        val report = service.probe()

        val setup = report.checks.first { it.name == "setup" }
        setup.status shouldBe DoctorStatus.WARN
        setup.detail shouldContain "claude-code (1.0.33 (Claude Code))"
    }

    @Test
    fun `the setup row is OK once the claude-code entry exists`() {
        val root = tempDir("jdx-doctor-test-")
        val environment = fakeEnvironment(root)
        SetupService(environment.userHome, environment.workingDir).run(
            SetupService.SetupRequest(
                agent = SetupService.Agent.CLAUDE_CODE,
                scope = SetupService.Scope.PROJECT,
            ),
        )

        val report = DoctorService(environment).probe()

        val setup = report.checks.first { it.name == "setup" }
        setup.status shouldBe DoctorStatus.OK
        setup.detail shouldContain "claude-code"
        setup.detail shouldContain "installed"
    }

    @Test
    fun `the setup row covers cursor wiring and presence`() {
        val service = DoctorService(fakeEnvironment(tempDir("jdx-doctor-test-")))

        val report = service.probe()

        val setup = report.checks.first { it.name == "setup" }
        setup.status shouldBe DoctorStatus.WARN
        setup.detail shouldContain "cursor project"
        setup.detail shouldContain "cursor system"
        setup.detail shouldContain "cursor not found on PATH"
        setup.detail shouldContain "jdx setup --agent cursor --scope project"
    }

    @Test
    fun `the setup row names the detected cursor binary`() {
        val runner = ProcessRunner { executable, _ ->
            // Extension-aware: on Windows the probe resolves cursor-agent.exe
            // (see toolFileNames), so compare the stem, not the raw file name.
            if (executable.fileName.toString().substringBefore(".") == "cursor-agent") {
                ProcessOutcome(0, "2026.09.26-dd393fe", "")
            } else if (executable.fileName.toString().startsWith("opencode")) {
                throw IOException("no opencode here")
            } else {
                ProcessOutcome(0, "26.0.2.1", "")
            }
        }
        val service = DoctorService(
            fakeEnvironment(
                tempDir("jdx-doctor-test-"),
                runner = runner,
                cursorBinaries = listOf("cursor-agent"),
            ),
        )

        val report = service.probe()

        val setup = report.checks.first { it.name == "setup" }
        setup.status shouldBe DoctorStatus.WARN
        setup.detail shouldContain "cursor (2026.09.26-dd393fe)"
    }

    @Test
    fun `the setup row is OK when only cursor is wired`() {
        val root = tempDir("jdx-doctor-test-")
        val environment = fakeEnvironment(root)
        SetupService(environment.userHome, environment.workingDir).run(
            SetupService.SetupRequest(
                agent = SetupService.Agent.CURSOR,
                scope = SetupService.Scope.PROJECT,
            ),
        )

        val report = DoctorService(environment).probe()

        val setup = report.checks.first { it.name == "setup" }
        setup.status shouldBe DoctorStatus.OK
        setup.detail shouldContain "cursor project installed"
        setup.detail shouldContain "cursor system"
    }

    @Test
    fun `the setup row covers kilo when nothing is wired`() {
        val service = DoctorService(fakeEnvironment(tempDir("jdx-doctor-test-")))

        val report = service.probe()

        val setup = report.checks.first { it.name == "setup" }
        setup.status shouldBe DoctorStatus.WARN
        setup.detail shouldContain "kilo project"
        setup.detail shouldContain "kilo system"
        setup.detail shouldContain "jdx setup --agent kilo --scope project"
        setup.detail shouldContain "jdx setup --agent opencode --scope project"
    }

    @Test
    fun `the setup row is OK when only kilo is wired`() {
        val root = tempDir("jdx-doctor-test-")
        val environment = fakeEnvironment(root)
        SetupService(environment.userHome, environment.workingDir).run(
            SetupService.SetupRequest(
                agent = SetupService.Agent.KILO,
                scope = SetupService.Scope.PROJECT,
            ),
        )
        SetupService(environment.userHome, environment.workingDir).run(
            SetupService.SetupRequest(
                agent = SetupService.Agent.KILO,
                scope = SetupService.Scope.SYSTEM,
            ),
        )

        val report = DoctorService(environment).probe()

        val setup = report.checks.first { it.name == "setup" }
        setup.status shouldBe DoctorStatus.OK
        setup.detail shouldContain "kilo project installed"
        setup.detail shouldContain "kilo system installed"
        setup.detail shouldContain "opencode project"
    }

    @Test
    fun `the setup row covers cline wiring when nothing is wired`() {
        val service = DoctorService(fakeEnvironment(tempDir("jdx-doctor-test-")))

        val report = service.probe()

        val setup = report.checks.first { it.name == "setup" }
        setup.status shouldBe DoctorStatus.WARN
        setup.detail shouldContain "cline project"
        setup.detail shouldContain "cline system"
        setup.detail shouldContain "cline_mcp_settings.json"
        setup.detail shouldContain "jdx setup --agent cline --scope system"
        setup.detail shouldContain "jdx setup --agent kilo --scope project"
    }

    @Test
    fun `the setup row covers codex wiring and presence`() {
        val service = DoctorService(fakeEnvironment(tempDir("jdx-doctor-test-")))

        val report = service.probe()

        val setup = report.checks.first { it.name == "setup" }
        setup.status shouldBe DoctorStatus.WARN
        setup.detail shouldContain "codex project"
        setup.detail shouldContain "codex system"
        setup.detail shouldContain "codex not found on PATH"
        setup.detail shouldContain "jdx setup --agent codex --scope project"
    }

    @Test
    fun `the setup row is OK when only cline is wired`() {
        val root = tempDir("jdx-doctor-test-")
        val environment = fakeEnvironment(root)
        SetupService(environment.userHome, environment.workingDir).run(
            SetupService.SetupRequest(
                agent = SetupService.Agent.CLINE,
                scope = SetupService.Scope.SYSTEM,
            ),
        )

        val report = DoctorService(environment).probe()

        val setup = report.checks.first { it.name == "setup" }
        setup.status shouldBe DoctorStatus.OK
        // Both Cline scopes name the same single global file.
        setup.detail shouldContain "cline project installed"
        setup.detail shouldContain "cline system installed"
        setup.detail shouldContain "cline_mcp_settings.json"
    }

    @Test
    fun `the setup row names the detected codex binary`() {
        val runner = ProcessRunner { executable, _ ->
            if (executable.fileName.toString().substringBefore(".") == "codex") {
                ProcessOutcome(0, "codex-cli 0.157.1", "")
            } else if (executable.fileName.toString().startsWith("opencode")) {
                throw IOException("no opencode here")
            } else {
                ProcessOutcome(0, "26.0.2.1", "")
            }
        }
        val service = DoctorService(
            fakeEnvironment(
                tempDir("jdx-doctor-test-"),
                runner = runner,
                codexBinaries = listOf("codex"),
            ),
        )

        val report = service.probe()

        val setup = report.checks.first { it.name == "setup" }
        setup.status shouldBe DoctorStatus.WARN
        setup.detail shouldContain "codex (codex-cli 0.157.1)"
    }

    @Test
    fun `the setup row is OK when only codex is wired`() {
        val root = tempDir("jdx-doctor-test-")
        val environment = fakeEnvironment(root)
        SetupService(
            environment.userHome,
            environment.workingDir,
            environment.userHome.resolve(".codex"),
        ).run(
            SetupService.SetupRequest(
                agent = SetupService.Agent.CODEX,
                scope = SetupService.Scope.PROJECT,
            ),
        )

        val report = DoctorService(environment).probe()

        val setup = report.checks.first { it.name == "setup" }
        setup.status shouldBe DoctorStatus.OK
        setup.detail shouldContain "codex project installed"
        setup.detail shouldContain "codex system"
    }

    @Test
    fun `the setup row honours CODEX_HOME for the codex system scope`() {
        val root = tempDir("jdx-doctor-test-")
        val codexHome = root.resolve("custom-codex-home")
        val environment = fakeEnvironment(root, codexHome = codexHome)
        SetupService(environment.userHome, environment.workingDir, codexHome).run(
            SetupService.SetupRequest(
                agent = SetupService.Agent.CODEX,
                scope = SetupService.Scope.SYSTEM,
            ),
        )

        val report = DoctorService(environment).probe()

        val setup = report.checks.first { it.name == "setup" }
        setup.status shouldBe DoctorStatus.OK
        setup.detail shouldContain "codex system installed"
        setup.detail shouldContain codexHome.resolve("config.toml").toString()
    }

    @Test
    fun `the setup row covers copilot wiring and presence`() {
        val service = DoctorService(fakeEnvironment(tempDir("jdx-doctor-test-")))

        val report = service.probe()

        val setup = report.checks.first { it.name == "setup" }
        setup.status shouldBe DoctorStatus.WARN
        setup.detail shouldContain "copilot project"
        setup.detail shouldContain "copilot system"
        setup.detail shouldContain "copilot not found on PATH"
        setup.detail shouldContain "jdx setup --agent copilot --scope project"
    }

    @Test
    fun `the setup row names the detected copilot binary`() {
        val runner = ProcessRunner { executable, _ ->
            if (executable.fileName.toString().substringBefore(".") == "copilot") {
                ProcessOutcome(0, "GitHub Copilot CLI 1.0.88.", "")
            } else if (executable.fileName.toString().startsWith("opencode")) {
                throw IOException("no opencode here")
            } else {
                ProcessOutcome(0, "26.0.2.1", "")
            }
        }
        val service = DoctorService(
            fakeEnvironment(
                tempDir("jdx-doctor-test-"),
                runner = runner,
                copilotBinaries = listOf("copilot"),
            ),
        )

        val report = service.probe()

        val setup = report.checks.first { it.name == "setup" }
        setup.status shouldBe DoctorStatus.WARN
        setup.detail shouldContain "copilot (GitHub Copilot CLI 1.0.88.)"
    }

    @Test
    fun `the setup row is OK when only copilot is wired`() {
        val root = tempDir("jdx-doctor-test-")
        val environment = fakeEnvironment(root)
        SetupService(
            environment.userHome,
            environment.workingDir,
            null,
            environment.userHome.resolve(".copilot"),
        ).run(
            SetupService.SetupRequest(
                agent = SetupService.Agent.COPILOT,
                scope = SetupService.Scope.PROJECT,
            ),
        )

        val report = DoctorService(environment).probe()

        val setup = report.checks.first { it.name == "setup" }
        setup.status shouldBe DoctorStatus.OK
        setup.detail shouldContain "copilot project installed"
        setup.detail shouldContain "copilot system"
    }

    @Test
    fun `the setup row honours COPILOT_HOME for the copilot system scope`() {
        val root = tempDir("jdx-doctor-test-")
        val copilotHome = root.resolve("custom-copilot-home")
        val environment = fakeEnvironment(root, copilotHome = copilotHome)
        SetupService(environment.userHome, environment.workingDir, null, copilotHome).run(
            SetupService.SetupRequest(
                agent = SetupService.Agent.COPILOT,
                scope = SetupService.Scope.SYSTEM,
            ),
        )

        val report = DoctorService(environment).probe()

        val setup = report.checks.first { it.name == "setup" }
        setup.status shouldBe DoctorStatus.OK
        setup.detail shouldContain "copilot system installed"
        setup.detail shouldContain copilotHome.resolve("mcp-config.json").toString()
    }

    @Test
    fun `the setup row covers antigravity wiring and presence`() {
        val service = DoctorService(fakeEnvironment(tempDir("jdx-doctor-test-")))

        val report = service.probe()

        val setup = report.checks.first { it.name == "setup" }
        setup.status shouldBe DoctorStatus.WARN
        setup.detail shouldContain "antigravity project"
        setup.detail shouldContain "antigravity system"
        setup.detail shouldContain "antigravity not found on PATH"
        setup.detail shouldContain "jdx setup --agent antigravity --scope project"
    }

    @Test
    fun `the setup row names the detected agy binary`() {
        val runner = ProcessRunner { executable, _ ->
            if (executable.fileName.toString().substringBefore(".") == "agy") {
                ProcessOutcome(0, "1.3.0", "")
            } else if (executable.fileName.toString().startsWith("opencode")) {
                throw IOException("no opencode here")
            } else {
                ProcessOutcome(0, "26.0.2.1", "")
            }
        }
        val service = DoctorService(
            fakeEnvironment(
                tempDir("jdx-doctor-test-"),
                runner = runner,
                antigravityBinaries = listOf("agy"),
            ),
        )

        val report = service.probe()

        val setup = report.checks.first { it.name == "setup" }
        setup.status shouldBe DoctorStatus.WARN
        setup.detail shouldContain "antigravity (1.3.0)"
    }

    @Test
    fun `the setup row is OK when only antigravity is wired`() {
        val root = tempDir("jdx-doctor-test-")
        val environment = fakeEnvironment(root)
        SetupService(
            environment.userHome,
            environment.workingDir,
        ).run(
            SetupService.SetupRequest(
                agent = SetupService.Agent.ANTIGRAVITY,
                scope = SetupService.Scope.PROJECT,
            ),
        )

        val report = DoctorService(environment).probe()

        val setup = report.checks.first { it.name == "setup" }
        setup.status shouldBe DoctorStatus.OK
        setup.detail shouldContain "antigravity project installed"
        setup.detail shouldContain "antigravity system"
    }

    @Test
    fun `the setup row covers windsurf wiring and presence`() {
        val service = DoctorService(fakeEnvironment(tempDir("jdx-doctor-test-")))

        val report = service.probe()

        val setup = report.checks.first { it.name == "setup" }
        setup.status shouldBe DoctorStatus.WARN
        setup.detail shouldContain "windsurf project"
        setup.detail shouldContain "windsurf system"
        setup.detail shouldContain "windsurf not found on PATH"
        setup.detail shouldContain "jdx setup --agent windsurf --scope project"
    }

    @Test
    fun `the setup row names the detected devin binary`() {
        val runner = ProcessRunner { executable, _ ->
            if (executable.fileName.toString().substringBefore(".") == "devin") {
                ProcessOutcome(0, "1.2.3", "")
            } else if (executable.fileName.toString().startsWith("opencode")) {
                throw IOException("no opencode here")
            } else {
                ProcessOutcome(0, "26.0.2.1", "")
            }
        }
        val service = DoctorService(
            fakeEnvironment(
                tempDir("jdx-doctor-test-"),
                runner = runner,
                windsurfBinaries = listOf("devin"),
            ),
        )

        val report = service.probe()

        val setup = report.checks.first { it.name == "setup" }
        setup.status shouldBe DoctorStatus.WARN
        setup.detail shouldContain "windsurf (1.2.3)"
    }

    @Test
    fun `the setup row is OK when only windsurf is wired`() {
        val root = tempDir("jdx-doctor-test-")
        val environment = fakeEnvironment(root)
        SetupService(
            environment.userHome,
            environment.workingDir,
        ).run(
            SetupService.SetupRequest(
                agent = SetupService.Agent.WINDSURF,
                scope = SetupService.Scope.PROJECT,
            ),
        )

        val report = DoctorService(environment).probe()

        val setup = report.checks.first { it.name == "setup" }
        setup.status shouldBe DoctorStatus.OK
        setup.detail shouldContain "windsurf project installed"
        setup.detail shouldContain "windsurf system"
    }

    @Test
    fun `the setup row covers aider wiring and presence`() {
        val service = DoctorService(fakeEnvironment(tempDir("jdx-doctor-test-")))

        val report = service.probe()

        val setup = report.checks.first { it.name == "setup" }
        setup.status shouldBe DoctorStatus.WARN
        setup.detail shouldContain "aider project"
        setup.detail shouldContain "aider system"
        setup.detail shouldContain "aider not found on PATH"
        setup.detail shouldContain "jdx setup --agent aider --scope project"
    }

    @Test
    fun `the setup row names the detected aiderdesk binary`() {
        val runner = ProcessRunner { executable, _ ->
            if (executable.fileName.toString().substringBefore(".") == "aiderdesk") {
                ProcessOutcome(0, "0.91.0", "")
            } else if (executable.fileName.toString().startsWith("opencode")) {
                throw IOException("no opencode here")
            } else {
                ProcessOutcome(0, "26.0.2.1", "")
            }
        }
        val service = DoctorService(
            fakeEnvironment(
                tempDir("jdx-doctor-test-"),
                runner = runner,
                aiderBinaries = listOf("aiderdesk"),
            ),
        )

        val report = service.probe()

        val setup = report.checks.first { it.name == "setup" }
        setup.status shouldBe DoctorStatus.WARN
        setup.detail shouldContain "aider (0.91.0)"
    }

    @Test
    fun `the setup row is OK when only aider is wired`() {
        val root = tempDir("jdx-doctor-test-")
        val environment = fakeEnvironment(root)
        SetupService(
            environment.userHome,
            environment.workingDir,
        ).run(
            SetupService.SetupRequest(
                agent = SetupService.Agent.AIDER,
                scope = SetupService.Scope.PROJECT,
            ),
        )

        val report = DoctorService(environment).probe()

        val setup = report.checks.first { it.name == "setup" }
        setup.status shouldBe DoctorStatus.OK
        setup.detail shouldContain "aider project installed"
        setup.detail shouldContain "aider system"
    }

    @Test
    fun `stale sockets are WARN naming the files, never claiming the daemon runs`() {        // Dummy `.sock` files answer nothing, so the real default probe reads them as stale.
        val service = DoctorService(fakeEnvironment(tempDir("jdx-doctor-test-"), socketCount = 2))

        val report = service.probe()

        val daemon = report.checks.first { it.name == "daemon" }
        daemon.status shouldBe DoctorStatus.WARN
        daemon.detail shouldContain "2 stale"
        daemon.detail shouldContain "daemon-0.sock"
        daemon.detail shouldContain "no daemon answers"
        daemon.detail shouldNotContain "running"
        exitCodeFor(report) shouldBe 0
    }

    @Test
    fun `a running daemon is OK naming its workspace`() {
        val service = DoctorService(
            fakeEnvironment(tempDir("jdx-doctor-test-"), socketCount = 1),
            daemonProbe = { runningSnapshot("mc") },
        )

        val report = service.probe()

        val daemon = report.checks.first { it.name == "daemon" }
        daemon.status shouldBe DoctorStatus.OK
        daemon.detail shouldContain "1 running"
        daemon.detail shouldContain "mc"
        exitCodeFor(report) shouldBe 0
    }

    @Test
    fun `mixed running and stale sockets are WARN naming both`() {
        val service = DoctorService(
            fakeEnvironment(tempDir("jdx-doctor-test-"), socketCount = 2),
            daemonProbe = { socket ->
                if (socket.fileName.toString() == "daemon-0.sock") runningSnapshot("live-ws") else null
            },
        )

        val report = service.probe()

        val daemon = report.checks.first { it.name == "daemon" }
        daemon.status shouldBe DoctorStatus.WARN
        daemon.detail shouldContain "1 running"
        daemon.detail shouldContain "live-ws"
        daemon.detail shouldContain "1 stale"
        daemon.detail shouldContain "daemon-1.sock"
        exitCodeFor(report) shouldBe 0
    }

    @Test
    fun `a throwing probe reads as stale, never a crash`() {
        val service = DoctorService(
            fakeEnvironment(tempDir("jdx-doctor-test-"), socketCount = 1),
            daemonProbe = { throw IOException("fake probe explosion") },
        )

        val report = service.probe()

        val daemon = report.checks.first { it.name == "daemon" }
        daemon.status shouldBe DoctorStatus.WARN
        daemon.detail shouldContain "1 stale"
        exitCodeFor(report) shouldBe 0
    }

    @Test
    fun `no sockets is OK not running`() {
        val service = DoctorService(fakeEnvironment(tempDir("jdx-doctor-test-")))

        val report = service.probe()

        val daemon = report.checks.first { it.name == "daemon" }
        daemon.status shouldBe DoctorStatus.OK
        daemon.detail shouldContain "not running"
    }

    @Test
    fun `the daemon row is deterministic and single-line over hostile socket layouts`() = runBlocking<Unit> {
        val root = tempDir("jdx-doctor-daemon-prop-")
        // NUL never forms a file name; on Windows the DOS-illegal set cannot
        // exist either - the OS refuses the path outside the probe contract,
        // so the generator stays within host-spellable names.
        val illegalNames = if (System.getProperty("os.name", "").lowercase().contains("win")) {
            "<>:\"/\\|?*\u0000"
        } else {
            "/\u0000"
        }
        val hostileName = Arb.string(1..12).filter { name -> name.none { it in illegalNames } }
        checkAll(100, Arb.list(hostileName, 0..4), Arb.string(0..20)) { names, workspace ->
            val caseRoot = Files.createDirectory(root.resolve("case-${System.nanoTime()}"))
            val env = fakeEnvironment(caseRoot)
            val socketDir = env.runtimeDir!!.also { Files.createDirectories(it) }
            val files = names.distinct().mapIndexed { index, name -> "$index-$name.sock" }
            files.forEach { Files.createFile(socketDir.resolve(it)) }
            val probe: (Path) -> DaemonStatusSnapshot? = { socket ->
                val index = socket.fileName.toString().substringBefore("-").toIntOrNull() ?: 1
                if (index % 2 == 0) runningSnapshot(workspace) else null
            }
            val first = DoctorService(env, probe).probe().checks.first { it.name == "daemon" }
            val second = DoctorService(env, probe).probe().checks.first { it.name == "daemon" }
            first shouldBe second
            first.detail.lines().size shouldBe 1
            if (files.isEmpty()) {
                first.status shouldBe DoctorStatus.OK
            } else if (files.indices.any { it % 2 == 1 }) {
                first.status shouldBe DoctorStatus.WARN
            } else {
                first.status shouldBe DoctorStatus.OK
            }
        }
    }

    @Test
    fun `a missing kotlin sidecar is a WARN with the install hint`() {
        val service = DoctorService(fakeEnvironment(tempDir("jdx-doctor-test-")))

        val report = service.probe()

        val kotlin = report.checks.first { it.name == "kotlin" }
        kotlin.status shouldBe DoctorStatus.WARN
        kotlin.detail shouldContain "not installed"
        kotlin.detail shouldContain "D-008"
        kotlin.detail shouldContain "jdx kotlin install"
        exitCodeFor(report) shouldBe 0
    }

    @Test
    fun `a present kotlin sidecar is an OK naming the version`() {
        val service = DoctorService(
            fakeEnvironment(tempDir("jdx-doctor-test-"), kotlinSidecarPresent = true),
        )

        val report = service.probe()

        val kotlin = report.checks.first { it.name == "kotlin" }
        kotlin.status shouldBe DoctorStatus.OK
        kotlin.detail shouldContain dev.jdx.sources.KOTLIN_COMPILER_VERSION
        exitCodeFor(report) shouldBe 0
    }

    @Test
    fun `a present AppCDS archive is an OK naming its size`() {
        val service = DoctorService(
            fakeEnvironment(tempDir("jdx-doctor-test-"), cdsState = CdsState.PRESENT),
        )

        val report = service.probe()

        val appcds = report.checks.first { it.name == "appcds" }
        appcds.status shouldBe DoctorStatus.OK
        appcds.detail shouldContain "present"
        appcds.detail shouldContain "2 KB"
        exitCodeFor(report) shouldBe 0
    }

    @Test
    fun `a missing AppCDS archive is a WARN with the rebuild hint`() {
        val service = DoctorService(
            fakeEnvironment(tempDir("jdx-doctor-test-"), cdsState = CdsState.ABSENT),
        )

        val report = service.probe()

        val appcds = report.checks.first { it.name == "appcds" }
        appcds.status shouldBe DoctorStatus.WARN
        appcds.detail shouldContain "absent"
        appcds.detail shouldContain ":app:installDist"
        exitCodeFor(report) shouldBe 0
    }

    @Test
    fun `a stale AppCDS archive is a WARN naming the fat jar`() {
        val service = DoctorService(
            fakeEnvironment(tempDir("jdx-doctor-test-"), cdsState = CdsState.STALE),
        )

        val report = service.probe()

        val appcds = report.checks.first { it.name == "appcds" }
        appcds.status shouldBe DoctorStatus.WARN
        appcds.detail shouldContain "stale"
        appcds.detail shouldContain "jdx-test-all.jar"
        exitCodeFor(report) shouldBe 0
    }

    @Test
    fun `an empty AppCDS archive is a WARN`() {
        val service = DoctorService(
            fakeEnvironment(tempDir("jdx-doctor-test-"), cdsState = CdsState.EMPTY),
        )

        val report = service.probe()

        val appcds = report.checks.first { it.name == "appcds" }
        appcds.status shouldBe DoctorStatus.WARN
        appcds.detail shouldContain "empty"
        exitCodeFor(report) shouldBe 0
    }

    @Test
    fun `an unresolvable AppCDS layout is a WARN, never a crash`() {
        val service = DoctorService(
            fakeEnvironment(tempDir("jdx-doctor-test-"), cdsState = CdsState.UNRESOLVABLE),
        )

        val report = service.probe()

        val appcds = report.checks.first { it.name == "appcds" }
        appcds.status shouldBe DoctorStatus.WARN
        appcds.detail shouldContain "dev layout"
        exitCodeFor(report) shouldBe 0
    }

    @Test
    fun `exitCodeFor is 0 without failures and 6 with any FAIL`() {
        exitCodeFor(DoctorReport(emptyList())) shouldBe 0
        val warnOnly = DoctorReport(listOf(DoctorCheck("x", DoctorStatus.WARN, "w")))
        exitCodeFor(warnOnly) shouldBe 0
        val failed = DoctorReport(
            listOf(
                DoctorCheck("a", DoctorStatus.OK, "ok"),
                DoctorCheck("b", DoctorStatus.FAIL, "bad"),
            ),
        )
        exitCodeFor(failed) shouldBe 6
    }

    @Test
    fun `formatBytes uses whole units`() {
        formatBytes(0) shouldBe "0 B"
        formatBytes(512) shouldBe "512 B"
        formatBytes(1023) shouldBe "1023 B"
        formatBytes(1024) shouldBe "1 KB"
        formatBytes(1536) shouldBe "1 KB"
        formatBytes(5 * 1024 * 1024) shouldBe "5 MB"
        formatBytes(3L * 1024 * 1024 * 1024) shouldBe "3 GB"
    }

    @Test
    fun `the native binary says what it reads and what it cannot load (issue 31)`() {
        val environment = fakeEnvironment(tempDir("jdx-doctor-test-")).copy(nativeBuild = true)

        val rows = DoctorService(environment).probe().checks.associateBy { it.name }

        rows.getValue("jdk").detail shouldContain "read by the native jdx binary"
        rows.getValue("kotlin").status shouldBe DoctorStatus.WARN
        rows.getValue("kotlin").detail shouldContain "cannot load the Kotlin compiler"
        rows.getValue("appcds").detail shouldBe "not used by the native binary"
    }

    @Test
    fun `details never span lines`() {
        val service = DoctorService(
            fakeEnvironment(tempDir("jdx-doctor-test-"), runner = cannedOutcome("line1\nline2\nline3")),
        )

        val report = service.probe()

        for (check in report.checks) {
            check.detail.lines().size shouldBe 1
        }
        // The javap detail leads with the executable path; the folded version follows it.
        report.checks.first { it.name == "javap" }.detail shouldContain "line1 line2 line3"
    }

    @Test
    fun `system environment prefers HOME over the JVM user home property`() {
        // Issue #85: doctor must probe agent configs under $HOME when it differs
        // from user.home (OpenJDK getpwuid), same root setup writes into.
        val sandbox = tempDir("jdx-doctor-home-")
        val env = DoctorEnvironment.system(
            env = mapOf("HOME" to sandbox.toString(), "PATH" to ""),
            userHomeProperty = "/home/passwd-must-not-win",
        )

        env.userHome shouldBe sandbox
    }

    @Test
    fun `system environment prefers JDX_SETUP_HOME over HOME`() {
        val override = tempDir("jdx-doctor-setup-home-")
        val sandbox = tempDir("jdx-doctor-sandbox-")
        val env = DoctorEnvironment.system(
            env = mapOf(
                "JDX_SETUP_HOME" to override.toString(),
                "HOME" to sandbox.toString(),
                "PATH" to "",
            ),
            userHomeProperty = "/home/passwd-must-not-win",
        )

        env.userHome shouldBe override
    }
}

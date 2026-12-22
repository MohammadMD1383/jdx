package dev.jdx.cli.service

import dev.jdx.core.paths.JdxOs
import dev.jdx.core.paths.JdxPaths
import dev.jdx.core.paths.NativeImage
import dev.jdx.index.artifact.JdkLayout
import dev.jdx.server.DaemonPaths
import dev.jdx.server.DaemonProbe
import dev.jdx.server.DaemonStatusSnapshot
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException
import java.net.URI
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * The `jdx doctor` result model. One row per check; severities follow D-027:
 * FAIL means jdx cannot do its core job in this environment, WARN means degraded or
 * not-yet-available, OK means fine (including correctly-absent: no daemon, no workspace).
 */
@Serializable
enum class DoctorStatus {
    @SerialName("ok")
    OK,

    @SerialName("warn")
    WARN,

    @SerialName("fail")
    FAIL,
}

/** One `jdx doctor` row. Details are single-line by construction (see [DoctorService]). */
@Serializable
data class DoctorCheck(val name: String, val status: DoctorStatus, val detail: String)

/** The full `jdx doctor` report: the one model both renderers read (D-007). */
@Serializable
data class DoctorReport(val checks: List<DoctorCheck>) {
    val hasFailures: Boolean get() = checks.any { it.status == DoctorStatus.FAIL }
}

/** Outcome of running an external tool, e.g. `javap -version`. */
data class ProcessOutcome(val exitCode: Int, val stdout: String, val stderr: String)

/**
 * Runs an external tool. A `fun interface` so tests inject fakes (absent/crashing/garbage
 * `javap`); production uses [RealProcessRunner]. May throw [IOException] — the service turns
 * that into a FAIL row, never a crash (T-005 acceptance).
 */
fun interface ProcessRunner {
    @Throws(IOException::class)
    fun run(executable: Path, args: List<String>): ProcessOutcome
}

/** [ProcessRunner] over [ProcessBuilder]. Tool output is tiny; sequential reads are safe. */
val RealProcessRunner: ProcessRunner = ProcessRunner { executable, args ->
    val process = ProcessBuilder(listOf(executable.toString()) + args).start()
    val stdout = process.inputStream.bufferedReader().readText()
    val stderr = process.errorStream.bufferedReader().readText()
    ProcessOutcome(process.waitFor(), stdout, stderr)
}

/** Facts about the running JVM that tests must be able to fake (notably jrt-fs). */
data class RuntimeInfo(val version: String, val jrtReachable: Boolean, val jrtReason: String? = null) {
    companion object {
        /** Probes the real runtime. Never throws: an unreachable jrt becomes data. */
        fun current(): RuntimeInfo {
            val version = System.getProperty("java.version", "unknown")
            return try {
                FileSystems.getFileSystem(URI.create("jrt:/"))
                RuntimeInfo(version, jrtReachable = true)
            } catch (e: Exception) {
                RuntimeInfo(version, jrtReachable = false, jrtReason = e.message ?: e.javaClass.simpleName)
            } catch (e: InternalError) {
                // What the jrt provider throws when it cannot open `lib/modules` at all.
                RuntimeInfo(version, jrtReachable = false, jrtReason = e.message ?: e.javaClass.simpleName)
            }
        }
    }
}

/**
 * Everything `doctor` reads from the outside world, in one injectable value. Production uses
 * [system]; tests construct arbitrary environments (missing/unreadable dirs, fake `javap`,
 * unreachable jrt) — that is what makes the never-throws and severity contracts testable.
 */
data class DoctorEnvironment(
    val userHome: Path,
    val javaHome: Path,
    /** `$JAVA_HOME` when set — the second `src.zip` candidate (T-012). Null means unset. */
    val javaHomeEnv: Path? = null,
    val pathDirs: List<Path>,
    val runtimeDir: Path?,
    val workingDir: Path,
    val runtime: RuntimeInfo,
    val processRunner: ProcessRunner,
    /** `$JDX_WORKSPACE` when set — the named-workspace override (T-015). Null means unset. */
    val workspaceEnv: String? = null,
    /** OS name for `.exe` tool probing (tests inject `"Windows 11"`). */
    val osName: String = System.getProperty("os.name", ""),
    /**
     * Platform env for per-OS dirs (D-044): `XDG_*`, `JDX_*`, `LOCALAPPDATA`,
     * `APPDATA`, `TMPDIR`. Tests inject fakes; production passes
     * `System.getenv()`. Empty means OS defaults.
     */
    val envVars: Map<String, String> = emptyMap(),
    /** Explicit cache/config overrides (tests pin resolved roots without env). */
    val cacheRootOverride: Path? = null,
    val configRootOverride: Path? = null,
    /**
     * AppCDS archive next to the fat jar (`libs/jdx.jsa`) and the fat jar itself.
     * Null means unresolvable (dev layout — running from classes, not a jar).
     * Tests inject fixture paths; production resolves from the code source.
     */
    val cdsArchive: Path? = null,
    val cdsFatJar: Path? = null,
    /** The native binary (issue #31): no running JVM, no AppCDS, no loadable Kotlin sidecar. */
    val nativeBuild: Boolean = false,
) {
    /** The OS family for per-OS dirs — the single `os.name` branch lives in [JdxPaths]. */
    val os: JdxOs get() = JdxPaths.detectOs(osName)

    /** Resolved cache root (D-044): explicit > `JDX_CACHE_DIR` > platform env > OS default. */
    fun resolvedCacheRoot(): Path =
        cacheRootOverride ?: JdxPaths.cacheRoot(userHome, os, envVars)

    /** Resolved config root (D-044): explicit > `JDX_CONFIG_DIR` > platform env > OS default. */
    fun resolvedConfigRoot(): Path =
        configRootOverride ?: JdxPaths.configRoot(userHome, os, envVars)

    companion object {
        /**
         * The real environment. Cache/config roots resolve per OS (D-044,
         * `docs/PROPOSAL.md` §17.1) — honouring `JDX_*` / `XDG_*` /
         * `LOCALAPPDATA` / `APPDATA`. The user-home base prefers
         * `$JDX_SETUP_HOME` / `$HOME` / `$USERPROFILE` over the JVM
         * `user.home` (issue #85). [env] / [userHomeProperty] are injectable
         * so tests pin a sandboxed home without environment surgery.
         */
        fun system(
            env: Map<String, String> = System.getenv(),
            userHomeProperty: String = System.getProperty("user.home", ""),
        ): DoctorEnvironment {
            // Prefer $HOME / JDX_SETUP_HOME over the JVM user.home (issue #85):
            // OpenJDK on Linux resolves user.home from getpwuid and ignores $HOME.
            val userHome = JdxPaths.userHome(env, userHomeProperty)
            val javaHome = Paths.get(System.getProperty("java.home"))
            val pathDirs = env["PATH"]
                ?.split(File.pathSeparator)
                ?.filter { it.isNotEmpty() }
                ?.map { Paths.get(it) }
                ?: emptyList()
            val runtimeDir = DaemonPaths.systemSocketDir()
            val workingDir = Paths.get("").toAbsolutePath()
            val (cdsArchive, cdsFatJar) = locateCdsPaths()
            return DoctorEnvironment(
                userHome = userHome,
                javaHome = javaHome,
                javaHomeEnv = JdkLayout.envJavaHome { env[it] },
                pathDirs = pathDirs,
                runtimeDir = runtimeDir,
                workingDir = workingDir,
                runtime = RuntimeInfo.current(),
                processRunner = RealProcessRunner,
                workspaceEnv = env["JDX_WORKSPACE"],
                envVars = env,
                cdsArchive = cdsArchive,
                cdsFatJar = cdsFatJar,
                nativeBuild = NativeImage.isNative(),
            )
        }
    }
}

/**
 * Runs every `jdx doctor` check and returns the report. Read-only by construction — no check
 * writes anything. Never throws: each check is isolated, and any exception becomes a FAIL
 * row naming the check (T-005 acceptance).
 *
 * @param daemonProbe answers `health` for one socket path, or null when no daemon answers.
 * Defaults to the real [DaemonProbe.health]; tests inject fakes (running/stale/throwing).
 * A throwing probe reads as stale, never as a crash (T-084).
 */
class DoctorService(
    private val environment: DoctorEnvironment,
    private val daemonProbe: (Path) -> DaemonStatusSnapshot? = { socket -> DaemonProbe.health(socket) },
) {

    fun probe(): DoctorReport {
        val checks = listOf(
            "jdk" to ::jdkCheck,
            "jrt" to ::jrtCheck,
            "javap" to ::javapCheck,
            "jdk-sources" to ::jdkSourcesCheck,
            "cache" to ::cacheCheck,
            "config" to ::configCheck,
            "index" to ::indexCheck,
            "kotlin" to ::kotlinCheck,
            "appcds" to ::appcdsCheck,
            "daemon" to ::daemonCheck,
            "workspace" to ::workspaceCheck,
            "setup" to ::setupCheck,
        )
        return DoctorReport(checks.map { (name, check) ->
            try {
                check()
            } catch (e: Exception) {
                check(name, DoctorStatus.FAIL, "check failed: ${e.message ?: e.javaClass.simpleName}")
            }
        })
    }

    private fun jdkCheck(): DoctorCheck {
        val environment = environment
        val role = if (environment.nativeBuild) ", read by the native jdx binary, not running it" else ""
        return check("jdk", DoctorStatus.OK, "${environment.runtime.version} (${environment.javaHome})$role")
    }

    private fun jrtCheck(): DoctorCheck {
        val runtime = environment.runtime
        return if (runtime.jrtReachable) {
            check("jrt", DoctorStatus.OK, "jrt:/ filesystem reachable")
        } else {
            check("jrt", DoctorStatus.FAIL, "jrt:/ filesystem unreachable: ${runtime.jrtReason ?: "unknown reason"}")
        }
    }

    private fun javapCheck(): DoctorCheck {
        val environment = environment
        // `$JAVA_HOME/bin` participates like `java.home/bin` (a JRE-bundled
        // launcher's `java.home` may lack tools while `JAVA_HOME` names the
        // full JDK); on Windows each dir probes `javap.exe`/`.cmd`/`.bat`.
        val baseDirs = listOfNotNull(
            environment.javaHomeEnv?.resolve("bin"),
            environment.javaHome.resolve("bin"),
        ) + environment.pathDirs
        val executable = baseDirs.firstNotNullOfOrNull { dir ->
            toolFileNames("javap", environment.osName)
                .map { dir.resolve(it) }
                .firstOrNull { Files.isRegularFile(it) && Files.isExecutable(it) }
        }
            ?: return check(
                "javap",
                DoctorStatus.FAIL,
                "not found (looked in ${environment.javaHome.resolve("bin")} and on PATH) — install a full JDK",
            )
        val outcome = environment.processRunner.run(executable, listOf("-version"))
        if (outcome.exitCode != 0) {
            return check(
                "javap",
                DoctorStatus.FAIL,
                "$executable exits ${outcome.exitCode}: ${(outcome.stdout + "\n" + outcome.stderr).oneLine()}",
            )
        }
        val versionText = (outcome.stdout + "\n" + outcome.stderr).trim()
        val major = parseToolVersion(versionText)
            ?: return check("javap", DoctorStatus.FAIL, "unparseable -version output: ${versionText.oneLine()}")
        return if (major < MINIMUM_JAVAP_MAJOR) {
            check(
                "javap",
                DoctorStatus.WARN,
                "$executable is version $versionText, older than $MINIMUM_JAVAP_MAJOR — " +
                    "the javap differential oracle needs $MINIMUM_JAVAP_MAJOR+",
            )
        } else {
            check("javap", DoctorStatus.OK, "$versionText ($executable)")
        }
    }

    private fun jdkSourcesCheck(): DoctorCheck {
        // One shared lookup with the `jrt:/` root (T-012): found sources read OK, a
        // missing src.zip is a WARN — some distributions omit it — never an error.
        val found = JdkLayout.findSrcZip(environment.javaHome, environment.javaHomeEnv)
        return if (found != null) {
            check("jdk-sources", DoctorStatus.OK, "present ($found)")
        } else {
            val searched = listOfNotNull(
                environment.javaHome.resolve("lib/src.zip"),
                environment.javaHomeEnv?.resolve("lib/src.zip"),
            ).distinct().joinToString(" and ")
            check("jdk-sources", DoctorStatus.WARN, "absent ($searched) — JDK sources unavailable")
        }
    }

    private fun cacheCheck(): DoctorCheck {
        val root = environment.resolvedCacheRoot()
        if (!Files.exists(root)) {
            return check("cache", DoctorStatus.WARN, "absent ($root) — created on first use")
        }
        if (!Files.isWritable(root)) {
            return check("cache", DoctorStatus.FAIL, "$root is not writable")
        }
        val size = Files.walk(root).use { stream ->
            stream.filter { Files.isRegularFile(it) }.mapToLong { Files.size(it) }.sum()
        }
        val migration = migrationNote(
            JdxPaths.legacyCacheRoot(environment.userHome), root, "cache",
        )
        return check("cache", DoctorStatus.OK, "present ($root, ${formatBytes(size)}, writable)$migration")
    }

    private fun configCheck(): DoctorCheck {
        val root = environment.resolvedConfigRoot()
        val migration = migrationNote(
            JdxPaths.legacyConfigRoot(environment.userHome), root, "config",
        )
        return if (Files.exists(root)) {
            check("config", DoctorStatus.OK, "present ($root)$migration")
        } else {
            check("config", DoctorStatus.WARN, "absent ($root) — created on first use$migration")
        }
    }

    private fun indexCheck(): DoctorCheck {
        // The index itself lands in M2 (T-013); until then this row only reports presence.
        val db = environment.resolvedCacheRoot().resolve("index/v1.db")
        return if (Files.isRegularFile(db)) {
            check("index", DoctorStatus.WARN, "present ($db) — schema check lands with the index (M2)")
        } else {
            check("index", DoctorStatus.WARN, "no database ($db) — the index lands in M2")
        }
    }

    private fun kotlinCheck(): DoctorCheck {
        if (environment.nativeBuild) {
            return check("kotlin", DoctorStatus.WARN, dev.jdx.sources.NATIVE_KOTLIN_LIMIT)
        }
        // T-038: the side-loaded compiler (D-008) is a versioned sidecar under the cache
        // root. Present reads OK; absent is a WARN — Kotlin binaries still render via
        // @Metadata (T-035), only `.kt` sources need the sidecar (T-039).
        // Probed under the resolved (possibly injected) cache root — never the
        // ambient home — so tests exercise the fixture, not the real machine.
        val jar = dev.jdx.sources.kotlinSidecarDirForCache(environment.resolvedCacheRoot())
            .resolve(dev.jdx.sources.KOTLIN_COMPILER_JAR)
        return when (val status = dev.jdx.sources.probeKotlinToolchainAt(jar)) {
            is dev.jdx.sources.KotlinToolchainStatus.Installed -> check(
                "kotlin",
                DoctorStatus.OK,
                "kotlin-compiler-embeddable ${dev.jdx.sources.KOTLIN_COMPILER_VERSION} " +
                    "present (${status.jar})",
            )
            is dev.jdx.sources.KotlinToolchainStatus.Missing -> check(
                "kotlin",
                DoctorStatus.WARN,
                "side-loaded compiler not installed (${status.jar}) — " +
                    "run `jdx kotlin install` to fetch it; Kotlin sources unavailable (D-008)",
            )
        }
    }

    private fun appcdsCheck(): DoctorCheck {
        if (environment.nativeBuild) {
            return check("appcds", DoctorStatus.OK, "not used by the native binary")
        }
        // AppCDS archive (T-048): shipped by `:app:installDist` next to the fat jar,
        // engaged presence-only via `-Xshare:auto` (missing/stale degrades, never fails).
        // Cheap stat-only checks — present/absent/stale via size + mtime vs the fat jar —
        // so `doctor` stays fast and offline. Absent/stale is a WARN (degraded cold start),
        // never a FAIL; only the generic probe wrapper turns a thrown exception into FAIL.
        val archive = environment.cdsArchive
        val fatJar = environment.cdsFatJar
        if (archive == null || fatJar == null) {
            return check(
                "appcds",
                DoctorStatus.WARN,
                "unavailable (dev layout — no AppCDS archive next to classes; ship with :app:installDist)",
            )
        }
        try {
            if (!Files.isRegularFile(archive)) {
                return check(
                    "appcds",
                    DoctorStatus.WARN,
                    "absent ($archive) — cold start without AppCDS; rebuild with ./gradlew :app:installDist",
                )
            }
            val size = Files.size(archive)
            if (size == 0L) {
                return check(
                    "appcds",
                    DoctorStatus.WARN,
                    "empty ($archive) — archive corrupt or truncated; rebuild with ./gradlew :app:installDist",
                )
            }
            if (Files.isRegularFile(fatJar)) {
                val jarTime = Files.getLastModifiedTime(fatJar)
                val archiveTime = Files.getLastModifiedTime(archive)
                if (archiveTime < jarTime) {
                    return check(
                        "appcds",
                        DoctorStatus.WARN,
                        "stale ($archive older than $fatJar — rebuild with ./gradlew :app:installDist)",
                    )
                }
            }
            return check("appcds", DoctorStatus.OK, "present ($archive, ${formatBytes(size)})")
        } catch (e: Exception) {
            return check(
                "appcds",
                DoctorStatus.WARN,
                "unreadable ($archive — ${e.message ?: e.javaClass.simpleName})",
            )
        }
    }

    private fun daemonCheck(): DoctorCheck {
        // T-084: every `.sock` file is probed with `health` (T-041). An answering socket is
        // a running daemon (OK); a silent one is stale (WARN — housekeeping, never FAIL:
        // a stale file blocks no query). Details name file names for stale sockets (the
        // hash carries no workspace name back) and workspace names for running ones.
        // The socket dir always resolves per OS (D-044 fallback); null only when a
        // test injects no environment.
        val runtimeDir = environment.runtimeDir
            ?: return check("daemon", DoctorStatus.OK, "not running (daemon socket directory unresolvable)")
        val socketDir = runtimeDir
        if (!Files.isDirectory(socketDir)) {
            return check("daemon", DoctorStatus.OK, "not running (socket dir $socketDir)")
        }
        val sockets = Files.list(socketDir).use { stream ->
            stream.filter { it.fileName.toString().endsWith(".sock") }.sorted().toList()
        }
        if (sockets.isEmpty()) {
            return check("daemon", DoctorStatus.OK, "not running")
        }
        val running = mutableListOf<String>()
        val stale = mutableListOf<String>()
        for (socket in sockets) {
            val snapshot = try {
                daemonProbe(socket)
            } catch (_: Exception) {
                null
            }
            if (snapshot != null) {
                running.add(snapshot.workspace)
            } else {
                stale.add(socket.fileName.toString())
            }
        }
        running.sort()
        stale.sort()
        return when {
            stale.isEmpty() -> check(
                "daemon",
                DoctorStatus.OK,
                "${running.size} running (${running.joinToString(", ")})",
            )
            running.isEmpty() -> check(
                "daemon",
                DoctorStatus.WARN,
                "${stale.size} stale socket(s) (${stale.joinToString(", ")}) " +
                    "— no daemon answers (delete the file(s) or restart the daemon)",
            )
            else -> check(
                "daemon",
                DoctorStatus.WARN,
                "${running.size} running (${running.joinToString(", ")}); " +
                    "${stale.size} stale (${stale.joinToString(", ")}) " +
                    "— no daemon answers on the stale socket(s) (delete or restart)",
            )
        }
    }

    private fun workspaceCheck(): DoctorCheck {
        // Named workspaces (T-015) plus project auto-discovery (T-016): one line, three
        // facts — the §13 selection, the project root, the stored count. Read-only: a
        // garbage active file reads as none, a missing dir as zero, and discovery never
        // writes the auto-cache from here (queries own that).
        val store = dev.jdx.index.workspace.FileWorkspaceStore(environment.resolvedConfigRoot())
        val envName = environment.workspaceEnv?.trim().orEmpty().ifEmpty { null }
        val activeName = try {
            store.activeName()
        } catch (e: Exception) {
            null
        }
        val count = try {
            store.listNames().size
        } catch (e: Exception) {
            null
        }
        val selection = when {
            envName != null -> "workspace '$envName' (JDX_WORKSPACE)"
            activeName != null -> "workspace '$activeName' (default, jdx ws use)"
            else -> "no named workspace"
        }
        val hit = try {
            dev.jdx.index.workspace.ProjectDiscovery.findProjectRoot(environment.workingDir)
        } catch (e: Exception) {
            null
        }
        val project = if (hit != null) {
            "project root: ${hit.root} (nearest build file: ${hit.marker})"
        } else {
            "no project files"
        }
        val stored = if (count == null) "workspaces: unreadable" else "$count workspace(s)"
        return check("workspace", DoctorStatus.OK, "$selection; $project; $stored")
    }

    private fun setupCheck(): DoctorCheck {
        // Agent wiring (issue #33 family): reports whether the `jdx mcp`
        // entries are present in the OpenCode (v1/v2 entries), Claude Code
        // (`.mcp.json` / `~/.claude.json`), Cursor
        // (`.cursor/mcp.json` / `~/.cursor/mcp.json`), Kilo Code, Codex CLI
        // (`.codex/config.toml` / `~/.codex/config.toml`), GitHub Copilot
        // CLI (`.mcp.json` / `~/.copilot/mcp-config.json`), Antigravity
        // (`.agents/mcp_config.json` / `~/.gemini/config/mcp_config.json`,
        // verified against the real `agy` install), Windsurf / Devin Local
        // (`.devin/mcp_config.json` / `~/.config/devin/mcp_config.json`),
        // and the single global Cline file (both Cline scopes name it —
        // Cline keeps no project-level MCP file, verified against the real
        // install), plus which lines are installed for use (OpenCode v1 vs
        // v2 beta — the install covers both, but the operator must know
        // which binary reads it). Read-only — the same lenient probe as
        // `jdx setup --check`, plus best-effort `--version` classifications
        // that never throw. Missing on every scope is a WARN (setup is
        // optional), never a FAIL; an unreadable file names itself.
        val opencodeProject = SetupService.projectConfigPath(environment.workingDir)
        val opencodeSystem = SetupService.systemConfigPath(environment.userHome)
        val claudeProject = SetupService.claudeProjectConfigPath(environment.workingDir)
        val claudeSystem = SetupService.claudeSystemConfigPath(environment.userHome)
        val cursorProject = SetupService.cursorProjectConfigPath(environment.workingDir)
        val cursorSystem = SetupService.cursorSystemConfigPath(environment.userHome)
        val kiloProjectPath = SetupService.kiloProjectConfigPath(environment.workingDir)
        val kiloSystemPath = SetupService.kiloSystemConfigPath(environment.userHome)
        val clinePath = SetupService.clineConfigPath(environment.userHome)
        val codexHome = environment.envVars["CODEX_HOME"]
            ?.takeIf { it.isNotBlank() }
            ?.let { Paths.get(it) }
        val codexProject = SetupService.codexProjectConfigPath(environment.workingDir)
        val codexSystem = SetupService.codexSystemConfigPath(environment.userHome, codexHome)
        val copilotHome = environment.envVars["COPILOT_HOME"]
            ?.takeIf { it.isNotBlank() }
            ?.let { Paths.get(it) }
        val copilotProject = SetupService.copilotProjectConfigPath(environment.workingDir)
        val copilotSystem = SetupService.copilotSystemConfigPath(environment.userHome, copilotHome)
        val antigravityProject = SetupService.antigravityProjectConfigPath(environment.workingDir)
        val antigravitySystem = SetupService.antigravitySystemConfigPath(environment.userHome)
        val windsurfProject = SetupService.windsurfProjectConfigPath(environment.workingDir)
        val windsurfSystem = SetupService.windsurfSystemConfigPath(environment.userHome)
        val aiderDeskHome = environment.envVars["AIDER_DESK_HOME_DIR"]
            ?.takeIf { it.isNotBlank() }
            ?.let { Paths.get(it) }
        val aiderProject = SetupService.aiderProjectConfigPath(environment.workingDir)
        val aiderSystem = SetupService.aiderSystemConfigPath(environment.userHome, aiderDeskHome)
        val opencodeDetected = try {
            SetupService.describeVersion(
                SetupService.probeOpencodeVersion(
                    environment.pathDirs,
                    environment.processRunner,
                    environment.osName,
                ),
            )
        } catch (e: Exception) {
            "opencode version unknown (${e.message ?: e.javaClass.simpleName})"
        }
        val claudeDetected = try {
            SetupService.describeClaudeVersion(
                SetupService.probeClaudeVersion(
                    environment.pathDirs,
                    environment.processRunner,
                    environment.osName,
                ),
            )
        } catch (e: Exception) {
            "claude-code version unknown (${e.message ?: e.javaClass.simpleName})"
        }
        val codexDetected = try {
            SetupService.describeCodexVersion(
                SetupService.probeCodexVersion(
                    environment.pathDirs,
                    environment.processRunner,
                    environment.osName,
                ),
            )
        } catch (e: Exception) {
            "codex version unknown (${e.message ?: e.javaClass.simpleName})"
        }
        val cursorDetected = try {
            SetupService.describeCursorVersion(
                SetupService.probeCursorVersion(
                    environment.pathDirs,
                    environment.processRunner,
                    environment.osName,
                ),
            )
        } catch (e: Exception) {
            "cursor version unknown (${e.message ?: e.javaClass.simpleName})"
        }
        val copilotDetected = try {
            SetupService.describeCopilotVersion(
                SetupService.probeCopilotVersion(
                    environment.pathDirs,
                    environment.processRunner,
                    environment.osName,
                ),
            )
        } catch (e: Exception) {
            "copilot version unknown (${e.message ?: e.javaClass.simpleName})"
        }
        val antigravityDetected = try {
            SetupService.describeAntigravityVersion(
                SetupService.probeAntigravityVersion(
                    environment.pathDirs,
                    environment.processRunner,
                    environment.osName,
                ),
            )
        } catch (e: Exception) {
            "antigravity version unknown (${e.message ?: e.javaClass.simpleName})"
        }
        val windsurfDetected = try {
            SetupService.describeWindsurfVersion(
                SetupService.probeWindsurfVersion(
                    environment.pathDirs,
                    environment.processRunner,
                    environment.osName,
                ),
            )
        } catch (e: Exception) {
            "windsurf version unknown (${e.message ?: e.javaClass.simpleName})"
        }
        val aiderDetected = try {
            SetupService.describeAiderVersion(
                SetupService.probeAiderVersion(
                    environment.pathDirs,
                    environment.processRunner,
                    environment.osName,
                ),
            )
        } catch (e: Exception) {
            "aider version unknown (${e.message ?: e.javaClass.simpleName})"
        }
        fun stateOf(path: Path, agent: SetupService.Agent): String? = try {
            when {
                !Files.exists(path) -> null
                SetupService.isInstalledAt(path, agent) -> "installed ($path)"
                else -> "not installed ($path)"
            }
        } catch (e: Exception) {
            "unreadable ($path)"
        }
        val opencodeProjectState =
            stateOf(opencodeProject, SetupService.Agent.OPENCODE) ?: "no project config (${opencodeProject.fileName})"
        val opencodeSystemState =
            stateOf(opencodeSystem, SetupService.Agent.OPENCODE) ?: "no system config ($opencodeSystem)"
        val claudeProjectState =
            stateOf(claudeProject, SetupService.Agent.CLAUDE_CODE) ?: "no project config (${claudeProject.fileName})"
        val claudeSystemState =
            stateOf(claudeSystem, SetupService.Agent.CLAUDE_CODE) ?: "no system config ($claudeSystem)"
        val cursorProjectState =
            stateOf(cursorProject, SetupService.Agent.CURSOR) ?: "no project config (${cursorProject.fileName})"
        val cursorSystemState =
            stateOf(cursorSystem, SetupService.Agent.CURSOR) ?: "no system config ($cursorSystem)"
        val kiloProjectState = stateOf(kiloProjectPath, SetupService.Agent.KILO)
            ?: "no project config (${kiloProjectPath.fileName})"
        val kiloSystemState = stateOf(kiloSystemPath, SetupService.Agent.KILO)
            ?: "no system config ($kiloSystemPath)"
        // Both Cline scopes resolve to the same global file (verified Cline
        // layout): one state string per scope keeps the row shape uniform,
        // and both name the file.
        val clineProjectState = stateOf(clinePath, SetupService.Agent.CLINE)
            ?: "no project config (${clinePath.fileName}, global file)"
        val clineSystemState = stateOf(clinePath, SetupService.Agent.CLINE)
            ?: "no system config ($clinePath)"
        val codexProjectState = stateOf(codexProject, SetupService.Agent.CODEX)
            ?: "no project config (${codexProject.fileName})"
        val codexSystemState = stateOf(codexSystem, SetupService.Agent.CODEX)
            ?: "no system config ($codexSystem)"
        val copilotProjectState = stateOf(copilotProject, SetupService.Agent.COPILOT)
            ?: "no project config (${copilotProject.fileName})"
        val copilotSystemState = stateOf(copilotSystem, SetupService.Agent.COPILOT)
            ?: "no system config ($copilotSystem)"
        val antigravityProjectState = stateOf(antigravityProject, SetupService.Agent.ANTIGRAVITY)
            ?: "no project config (${antigravityProject.fileName})"
        val antigravitySystemState = stateOf(antigravitySystem, SetupService.Agent.ANTIGRAVITY)
            ?: "no system config ($antigravitySystem)"
        val windsurfProjectState = stateOf(windsurfProject, SetupService.Agent.WINDSURF)
            ?: "no project config (${windsurfProject.fileName})"
        val windsurfSystemState = stateOf(windsurfSystem, SetupService.Agent.WINDSURF)
            ?: "no system config ($windsurfSystem)"
        val aiderProjectState = stateOf(aiderProject, SetupService.Agent.AIDER)
            ?: "no project config (${aiderProject.fileName})"
        val aiderSystemState = stateOf(aiderSystem, SetupService.Agent.AIDER)
            ?: "no system config ($aiderSystem)"
        val status = if (
            opencodeProjectState.startsWith("installed") || opencodeSystemState.startsWith("installed") ||
            claudeProjectState.startsWith("installed") || claudeSystemState.startsWith("installed") ||
            cursorProjectState.startsWith("installed") || cursorSystemState.startsWith("installed") ||
            kiloProjectState.startsWith("installed") || kiloSystemState.startsWith("installed") ||
            clineProjectState.startsWith("installed") || clineSystemState.startsWith("installed") ||
            codexProjectState.startsWith("installed") || codexSystemState.startsWith("installed") ||
            copilotProjectState.startsWith("installed") || copilotSystemState.startsWith("installed") ||
            antigravityProjectState.startsWith("installed") || antigravitySystemState.startsWith("installed") ||
            windsurfProjectState.startsWith("installed") || windsurfSystemState.startsWith("installed") ||
            aiderProjectState.startsWith("installed") || aiderSystemState.startsWith("installed")
        ) {
            DoctorStatus.OK
        } else {
            DoctorStatus.WARN
        }
        val hint = if (status == DoctorStatus.OK) "" else
            " — run `jdx setup --agent opencode --scope project`, " +
                "`jdx setup --agent claude-code --scope project`, " +
                "`jdx setup --agent cursor --scope project`, " +
                "`jdx setup --agent kilo --scope project`, " +
                "`jdx setup --agent cline --scope system`, " +
                "`jdx setup --agent codex --scope project`, " +
                "`jdx setup --agent copilot --scope project`, " +
                "`jdx setup --agent antigravity --scope project`, " +
                "`jdx setup --agent windsurf --scope project` or " +
                "`jdx setup --agent aider --scope project`"
        return check(
            "setup",
            status,
            "opencode project $opencodeProjectState ($opencodeDetected); " +
                "opencode system $opencodeSystemState; " +
                "claude-code project $claudeProjectState ($claudeDetected); " +
                "claude-code system $claudeSystemState; " +
                "cursor project $cursorProjectState ($cursorDetected); " +
                "cursor system $cursorSystemState; " +
                "kilo project $kiloProjectState; kilo system $kiloSystemState; " +
                "cline project $clineProjectState; cline system $clineSystemState; " +
                "codex project $codexProjectState ($codexDetected); " +
                "codex system $codexSystemState; " +
                "copilot project $copilotProjectState ($copilotDetected); " +
                "copilot system $copilotSystemState; " +
                "antigravity project $antigravityProjectState ($antigravityDetected); " +
                "antigravity system $antigravitySystemState; " +
                "windsurf project $windsurfProjectState ($windsurfDetected); " +
                "windsurf system $windsurfSystemState; " +
                "aider project $aiderProjectState ($aiderDetected); " +
                "aider system $aiderSystemState$hint",
        )
    }

    private fun check(name: String, status: DoctorStatus, detail: String): DoctorCheck =
        DoctorCheck(name, status, detail.oneLine())

    /**
     * Names the legacy dot-dir when it still exists alongside a different
     * resolved root (D-044 migration): `; old location <legacy> exists`.
     * Empty when no migration applies (same path, or legacy absent).
     */
    private fun migrationNote(legacy: Path, resolved: Path, kind: String): String {
        if (!JdxPaths.needsMigration(legacy, resolved)) return ""
        return try {
            if (Files.exists(legacy)) "; old $kind location $legacy exists (D-044 move pending)" else ""
        } catch (e: Exception) {
            ""
        }
    }

    companion object {
        /** `javap` must read our fixture classes (bytecode 65): older is a WARN, absent is a FAIL. */
        const val MINIMUM_JAVAP_MAJOR: Int = 21
    }
}

/**
 * Locates the AppCDS archive (`libs/jdx.jsa`) and its fat jar from the running
 * code source. Returns `(null, null)` in dev layout (classes directory, not a
 * jar) or when the location is unresolvable — the `appcds` row reports that as
 * unavailable (WARN), never a crash. Pure-IO helper, tested via injected paths.
 */
internal fun locateCdsPaths(): Pair<Path?, Path?> {
    return try {
        val location = DoctorService::class.java.protectionDomain?.codeSource?.location
            ?: return null to null
        val file = Paths.get(location.toURI())
        if (!file.toString().endsWith(".jar")) return null to null
        val libs = file.parent ?: return null to null
        libs.resolve("jdx.jsa") to file
    } catch (_: Exception) {
        null to null
    }
}

/** Candidate file names for a JDK tool probe (`javap`): `PATHEXT` shims on
 * Windows, the bare name elsewhere. Pure — unit-tested. */
internal fun toolFileNames(base: String, osName: String): List<String> =
    if (osName.lowercase().contains("win")) {
        listOf("$base.exe", "$base.cmd", "$base.bat", base)
    } else {
        listOf(base)
    }

/** D-015 mapping for doctor: 0 when no check failed, 6 on any FAIL. Pure — tested directly. */
internal fun exitCodeFor(report: DoctorReport): Int = if (report.hasFailures) 6 else 0

/**
 * First dotted number group of a `*-version` tool output (`26.0.2.1` → 26,
 * `1.8.0_292` → 8). Null when the output contains no digits at all. Pure — property-tested.
 */
internal fun parseToolVersion(output: String): Int? {
    val match = Regex("\\d+(\\.\\d+)*").find(output) ?: return null
    val parts = match.value.split(".")
    return if (parts[0] == "1" && parts.size > 1) parts[1].toIntOrNull() else parts[0].toIntOrNull()
}

/** Whole-unit human sizes for the cache row (`0 B`, `4 KB`, `12 MB`). Pure — example-tested. */
internal fun formatBytes(bytes: Long): String {
    require(bytes >= 0) { "negative size: $bytes" }
    if (bytes < 1024) {
        return "$bytes B"
    }
    val units = arrayOf("KB", "MB", "GB", "TB")
    var value = bytes / 1024
    var unit = 0
    while (value >= 1024 && unit < units.lastIndex) {
        value /= 1024
        unit++
    }
    return "$value ${units[unit]}"
}

private fun String.oneLine(): String = replace(Regex("\\s+"), " ").trim()

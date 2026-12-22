// # Assembly (T-004)
import org.gradle.api.tasks.testing.Test
//
// `:app` produces the runnable distribution: one self-contained fat jar plus the `jdx`
// launcher script (src/main/scripts/jdx) that resolves a JDK and starts it. The launcher,
// not Gradle, owns JDK resolution — JAVA_HOME is unset on the maintainer's machine and the
// build must never assume otherwise (AGENTS.md).
//
// Why no shadow/application plugin: the fat jar is a plain `Jar` over the runtime classpath.
// Today's dependencies (our modules, kotlin-stdlib, clikt, kotlinx-serialization, ASM,
// sqlite-jdbc, JavaParser, Vineflower) ship at most ONE META-INF/services provider each and
// no relocated classes, so `duplicatesStrategy = EXCLUDE` is lossless. Revisit — and reach
// for shadow's service-file merging — the moment two dependencies claim the same service
// file or a dependency needs relocation (known gap; see the T-004 session entry).

// The fat jar: `cli` + every runtime dependency, one Main-Class.
val fatJar = tasks.register<Jar>("fatJar") {
    dependsOn(configurations.runtimeClasspath)
    archiveBaseName.set("jdx")
    archiveClassifier.set("all")
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    manifest {
        attributes(
            "Main-Class" to "dev.jdx.cli.JdxCliKt",
            "Implementation-Title" to "jdx",
            "Implementation-Version" to project.version,
        )
    }
    from(sourceSets.main.get().output)
    from(configurations.runtimeClasspath.map { classpath ->
        classpath.map { entry -> if (entry.isDirectory) entry else zipTree(entry) }
    }) {
        exclude(
            "META-INF/MANIFEST.MF",
            "META-INF/*.SF",
            "META-INF/*.DSA",
            "META-INF/*.RSA",
            "module-info.class",
            "META-INF/versions/**/module-info.class",
        )
    }
    // Determinism (AGENTS.md): same inputs -> same bytes.
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
    // Stale-jar eviction: a versioned `-PjdxVersion` build on top of a default
    // one used to leave both `jdx-0.1.0-SNAPSHOT-all.jar` and `jdx-1.3.0-all.jar`
    // behind, and the launcher globbed the older first — silently reporting the
    // wrong version (and misleading `jdx upgrade`). After writing its own jar,
    // delete any superseded sibling so `libs` holds exactly one `jdx-*-all.jar`.
    // A stale jar can only appear when this task runs (the name changes with
    // the version), so evicting here covers `:app:installDist` too.
    // Config-cache rule (T-067): plain values only cross into the action — the
    // libs dir and this task's own jar name are captured below as locals.
    val libsDir = layout.buildDirectory.dir("libs").get().asFile
    val myJarName = archiveFileName.get()
    doLast {
        libsDir.listFiles { file ->
            file.isFile && file.name.startsWith("jdx-") && file.name.endsWith("-all.jar") &&
                file.name != myJarName
        }?.forEach { stale ->
            if (!stale.delete()) logger.warn("jdx: could not delete superseded fat jar ${stale.name}")
        }
    }
}

// --- AppCDS archive (T-048) ---
//
// The launcher passes `-Xshare:auto` but CDS never engages without an archive.
// These tasks train one from the fat jar with the *build* JVM's `java` and ship
// `build/libs/jdx.jsa` next to the fat jar, where the launcher picks it up when
// present. The archive is keyed to the exact JDK build that created it; a stale
// or mismatched archive is ignored via `-Xshare:auto`, never a hard failure
// (probed: corrupt archive warns `Not a valid shared archive file` and runs
// normally, exit 0). Measured on this machine: `--version` 187 ms cold vs
// 90 ms warm — the PROPOSAL.md §15 ≤ 250 ms budget with room to spare.
//
// Training command: `members java.util.HashMap --limit 5 --no-daemon` loads the
// broadest single-run class set measured (CLI tree + ASM + resolver +
// renderers, ~3.3k classes — wider than `help` or `doctor`), needs no
// workspace, no network, and is read-only. One run only: merging multiple
// `DumpLoadedClassList` outputs breaks `-Xshare:dump` (conflicting lambda
// `id:` lines → `class list format error`), so the single broadest run wins.
//
// Config-cache rule (T-067): only plain values cross into task actions — the
// java executable path and file locations are captured below as locals.
//
// The `.exe` branch is the Windows half of Phase 2a (#46): java.home layouts
// are `bin/java` on POSIX and `bin/java.exe` on Windows, so CDS training must
// probe the `.exe` name first or :app:installDist fails on a Windows host.
val buildJavaExe: String = run {
    val home = File(System.getProperty("java.home"))
    val windowsExe = File(home, "bin/java.exe")
    if (windowsExe.isFile) windowsExe.absolutePath else File(home, "bin/java").absolutePath
}
val cdsClassList = layout.buildDirectory.file("cds/jdx.lst")
val cdsArchive = layout.buildDirectory.file("libs/jdx.jsa")

val generateCdsClassList = tasks.register<Exec>("generateCdsClassList") {
    group = "distribution"
    description = "Trains the AppCDS class list from the fat jar (T-048)."
    dependsOn(fatJar)
    val fatJarFile = fatJar.flatMap { it.archiveFile }
    inputs.file(fatJarFile)
    outputs.file(cdsClassList)
    commandLine(
        buildJavaExe,
        "-Xshare:off",
        "-XX:DumpLoadedClassList=${cdsClassList.get().asFile.absolutePath}",
        "-jar",
        fatJarFile.get().asFile.absolutePath,
        "members",
        "java.util.HashMap",
        "--limit",
        "5",
        "--no-daemon",
    )
}

val createCdsArchive = tasks.register<Exec>("createCdsArchive") {
    group = "distribution"
    description = "Dumps the AppCDS shared archive (jdx.jsa) next to the fat jar (T-048)."
    dependsOn(generateCdsClassList)
    val fatJarFile = fatJar.flatMap { it.archiveFile }
    inputs.file(fatJarFile)
    inputs.file(cdsClassList)
    outputs.file(cdsArchive)
    commandLine(
        buildJavaExe,
        "-Xshare:dump",
        "-XX:SharedClassListFile=${cdsClassList.get().asFile.absolutePath}",
        "-XX:SharedArchiveFile=${cdsArchive.get().asFile.absolutePath}",
        "-cp",
        fatJarFile.get().asFile.absolutePath,
    )
}

// `./gradlew :app:installDist` -> app/build/jdx (+ jdx.bat/jdx.ps1 on every
// host) + app/build/libs/jdx-*-all.jar.
// The POSIX launcher finds the jar by glob relative to its own resolved path,
// and the Windows launchers via %~dp0 / $MyInvocation, so the trio can be
// symlinked anywhere (install.sh) and keeps working.
//
// Deliberately NOT a `Copy` task: `Copy` into the build-directory root declares the whole
// directory as its output, which collides with `:app:jar`'s outputs under Gradle's
// implicit-dependency validation. A one-file task with an explicit output keeps `build/jdx`
// (the path named in T-004's acceptance) without claiming anything else.
val launcherScript = layout.projectDirectory.file("src/main/scripts/jdx")
val launcherBat = layout.projectDirectory.file("src/main/scripts/jdx.bat")
val launcherPs1 = layout.projectDirectory.file("src/main/scripts/jdx.ps1")
val installDist = tasks.register("installDist") {
    group = "distribution"
    description = "Installs the jdx launchers (POSIX jdx + Windows jdx.bat/jdx.ps1) next to the fat jar in app/build."
    dependsOn(fatJar)
    dependsOn(createCdsArchive)
    inputs.file(launcherScript)
    inputs.file(launcherBat)
    inputs.file(launcherPs1)
    outputs.file(layout.buildDirectory.file("jdx"))
    outputs.file(layout.buildDirectory.file("jdx.bat"))
    outputs.file(layout.buildDirectory.file("jdx.ps1"))
    // Resolved here, at configuration time: touching `layout` (i.e. the project)
    // from `doLast` captures the project in the action and breaks the
    // configuration cache (T-067). Plain Files serialize fine.
    val launcherFile = launcherScript.asFile
    val launcherBatFile = launcherBat.asFile
    val launcherPs1File = launcherPs1.asFile
    val installedFile = layout.buildDirectory.file("jdx").get().asFile
    val installedBatFile = layout.buildDirectory.file("jdx.bat").get().asFile
    val installedPs1File = layout.buildDirectory.file("jdx.ps1").get().asFile
    doLast {
        installedFile.parentFile.mkdirs()
        installedFile.writeText(launcherFile.readText())
        installedFile.setExecutable(true, false)
        // setExecutable stays POSIX-only: the bit is meaningless for .bat/.ps1
        // and a no-op on NTFS, so the Windows launchers are copied without it.
        installedBatFile.writeText(launcherBatFile.readText())
        installedPs1File.writeText(launcherPs1File.readText())
    }
}

// --- Native image (issue #31, opt-in) ---
//
// `./gradlew :app:nativeCompile` needs `GRAALVM_HOME` and about 8 GB of memory; nothing
// depends on it, so an ordinary build never notices. The class path is the separate jars,
// not the fat jar: sqlite-jdbc's image support lives under `META-INF/versions/9`, which
// the fat jar (no `Multi-Release` attribute) hides.
// `src/nativeImage/java` holds what only the image builder reads (substitutions); it is not
// in the fat jar.
val nativeImageSources = sourceSets.create("nativeImage")
val nativeBinary = layout.buildDirectory.file(
    if (System.getProperty("os.name").startsWith("Windows")) "native/jdx.exe" else "native/jdx",
)
val nativeMetadata = providers.gradleProperty("nativeMetadata")
    .map { layout.projectDirectory.dir(it) }
    .orElse(layout.projectDirectory.dir("src/nativeImage/metadata"))

// Vineflower class-loads its bundled plugins (Kotlin output, `@NotNull` cleanup, variable
// renaming) from jars inside its own jar, which an image cannot do. It also asks
// `ServiceLoader`, so the same jars on the image's class path give the same plugins. The
// name order is the order Vineflower itself registers them in.
val vineflowerPlugins = tasks.register<Sync>("vineflowerPlugins") {
    val vineflowerJar = configurations.runtimeClasspath.map { classpath ->
        classpath.filter { it.name.startsWith("vineflower-") }
    }
    from(vineflowerJar.map { jars -> jars.map { zipTree(it) } }) {
        include("META-INF/plugins/*.jar")
        eachFile { path = name }
        includeEmptyDirs = false
    }
    into(layout.buildDirectory.dir("vineflower-plugins"))
}
tasks.register<Exec>("nativeCompile") {
    group = "distribution"
    description = "Builds the opt-in GraalVM native binary app/build/native/jdx (needs GRAALVM_HOME)."
    val classpathFiles = files(
        sourceSets.main.get().output, nativeImageSources.output, configurations.runtimeClasspath,
    )
    val plugins = files(vineflowerPlugins).asFileTree
    val output = nativeBinary.get().asFile
    val home = System.getenv("GRAALVM_HOME").orEmpty()
    val tool = if (output.name.endsWith(".exe")) "$home/bin/native-image.cmd" else "$home/bin/native-image"
    inputs.files(classpathFiles, plugins)
    inputs.dir(nativeMetadata)
    inputs.property("graalvmHome", home)
    outputs.file(nativeBinary)
    executable = tool
    val metadata = nativeMetadata.get().asFile
    argumentProviders.add(
        CommandLineArgumentProvider {
            val pluginPath = plugins.files.sortedBy { it.name }.joinToString(File.pathSeparator)
            check(pluginPath.isNotEmpty()) { "the Vineflower jar bundles no plugins: see vineflowerPlugins" }
            listOf(
                "-cp", classpathFiles.asPath + File.pathSeparator + pluginPath,
                "--no-fallback",
                // Reads `lib/modules` of the JDK found at run time (`java.home`).
                "-H:+UnlockExperimentalVMOptions", "-H:+AllowJRTFileSystem",
                // Its static initialiser records the JDK home. GraalVM 25.0 runs it while building
                // the image, so the binary would read the *build* machine's JDK at that path.
                // `SystemImageSubstitution` is the other half.
                "--initialize-at-run-time=jdk.internal.jrtfs.SystemImage,jdk.internal.jimage.ImageReaderFactory",
                "-H:ConfigurationFileDirectories=$metadata",
                // `jdx -D...` is a usage error in the JVM CLI and must stay one here.
                "-H:-ParseRuntimeOptions",
                // `serve` and `daemon run` clean up in shutdown hooks on SIGINT/SIGTERM.
                "--install-exit-handlers",
                "--enable-url-protocols=http,https",
                "-march=compatibility",
                "-o", output.path.removeSuffix(".exe"),
                "dev.jdx.cli.nativeimage.NativeMain",
            )
        },
    )
    doFirst {
        check(home.isNotEmpty()) { "GRAALVM_HOME is not set: nativeCompile needs a GraalVM JDK 25" }
        output.parentFile.mkdirs()
    }
}

// The launcher and install.sh tests run the real built artifacts. Both tiers that run
// them (`test` for the stub-JDK suites, `tier2Test` for the real-JVM end-to-end tests)
// need the distribution built first.
listOf("test", "integrationTest").forEach { taskName ->
    tasks.named<Test>(taskName) { dependsOn(installDist) }
}

dependencies {
    implementation(project(":cli"))
    "nativeImageCompileOnly"(libs.graalvm.nativeimage)
    testImplementation(libs.kotest.property)
}

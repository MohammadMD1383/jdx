import org.gradle.api.tasks.bundling.AbstractArchiveTask
import org.gradle.api.tasks.compile.JavaCompile
import org.gradle.jvm.tasks.Jar
import org.gradle.jvm.toolchain.JavaLanguageVersion

plugins {
    // Shared golden-file helpers (T-054) live in `src/testFixtures`: a separate
    // jar that test modules consume via `testFixtures(project(":testfixtures"))`.
    // They must NOT live in `src/main` — every class there becomes a fixture the
    // corpus scans would treat as expected API.
    `java-test-fixtures`
}

// The plugin's jar defaults to `build/libs`, where it would sit next to the
// fixture jars and break every "exactly one binary fixture jar" assertion
// (`Fixtures.binaryJar` and friends). It lives in its own directory instead;
// variant-aware resolution follows the task output wherever it points.
tasks.named<Jar>("testFixturesJar") {
    destinationDirectory.set(layout.buildDirectory.dir("test-fixtures-libs"))
}

// # `:testfixtures`
//
// Deliberately nasty Java and Kotlin classes, compiled by Gradle into **both** a binary jar
// and a `-sources.jar`. Nine of the ten test families in `docs/TESTING.md` lean on this corpus
// (differential-vs-`javap`, metamorphic, fault injection, soak, …), so it is built early and
// built well. See `docs/TESTING.md` §11 for the required contents and how to add a fixture.
//
// ## Boundary rules a newcomer would otherwise break
//
// - There is deliberately **no `ModuleInfo.kt` here**: every `.java`/`.kt` file under `src/`
//   becomes a fixture that the differential and corpus tests scan. A documentation file would
//   pollute the corpus it describes. This build file comment is the module documentation.
// - Fixture classes must **never be loaded into a test JVM** — only read as bytes/jar entries
//   (D-017). `StaticInitMarker` has a static initialiser that writes a marker file; a test
//   that loads it (reflection, `Class.forName`, even reading an annotation) proves nothing and
//   ruins the D-017 proof. Use `Fixtures.classBytes(...)` (binary scan) instead.
// - Both jars must be **byte-deterministic** (AGENTS.md): fixed entry timestamps and
//   sorted entry order, or golden tests go flaky. Verified by `FixtureCorpusTest` (entry
//   timestamps) and by building twice and comparing sha256 (see the session log for T-006).

// Same toolchain as every other module; the version lives in the catalog (single source).
java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(libs.versions.java.get().toInt()))
    }
}

// The Kotlin module name leaks into bytecode (`internal` members are mangled as
// `name$module`). Pin it explicitly so a group/project rename cannot silently rewrite every
// `internal` expectation in the corpus.
kotlin {
    compilerOptions {
        moduleName.set("testfixtures")
    }
}

// A second Java source set compiled with `-g:none` (TESTING.md §7, §11): one fixture class
// must carry no debug info, so readers learn to fall back — and say so — when parameter names
// and line numbers are absent.
val noDebug = sourceSets.create("noDebug") {
    java.srcDir("src/nodebug/java")
}

configurations.named("noDebugCompileClasspath") {
    extendsFrom(configurations.getByName("implementation"))
}

tasks.named<JavaCompile>("compileNoDebugJava") {
    // `-g:none`: no LineNumberTable, no LocalVariableTable, no SourceFile contents beyond
    // the bare minimum. Asserted (without loading the class) in `FixtureCorpusTest`.
    // NOTE: Kotlin keeps the `is` prefix on Java boolean getters — `options.debug` does not
    // resolve; it is `options.isDebug` (L-017).
    options.isDebug = false
    // The annotation lives in main output; reuse it so NoDebug stays self-describing.
    val main = sourceSets.getByName("main")
    classpath = files(main.output) + (classpath ?: files())
}

// Two more source sets, compiled into a **pair** of jars for `jdx diff`
// (issue #23, TESTING.md §11.2). Unlike the main corpus these are two genuinely
// different versions of the same package, so a diff has something to compare.
//
// Both jars go to `build/diff-fixtures/`, NOT `build/libs`, and their base name does
// not start with `testfixtures-`: `FixtureJars.singleJar`, core's `Fixtures.singleJar`
// and `ArtifactTestJars.binaryJar` all `require(size == 1)` over `build/libs` filtering
// names that do, so a second jar there turns three unrelated assertions into exceptions.
// The separate directory is the same trick `testFixturesJar` uses above.
//
// No `-sources.jar` for the pair: a diff reads bytecode only, so a sources jar for it
// would be an artifact no test can use.
// `setSrcDirs`, never `srcDir`, and the directory names spelled **exactly** as the
// source sets. Both matter, and a case-insensitive filesystem is what proves it: the
// Kotlin plugin already contributes a default `src/diffV1/kotlin`, so an *added*
// `src/diffv1/kotlin` is a second entry on Linux (harmless — the paths differ) and the
// *same* directory on macOS and Windows, where the compiler then sees every fixture file
// twice and fails with `CLASSIFIER_REDECLARATION` (issue #66). `setSrcDirs` replaces the
// default instead of stacking on it, and matching the source-set name means the two
// agree even if a future edit gets the spelling wrong. Cost of getting this wrong: a
// green Linux build and a red macOS and Windows build that only mentions one fixture
// class, with no Linux test able to see it coming.
val diffV1 = sourceSets.create("diffV1") {
    java.setSrcDirs(listOf("src/diffV1/java"))
    kotlin.setSrcDirs(listOf("src/diffV1/kotlin"))
}
val diffV2 = sourceSets.create("diffV2") {
    java.setSrcDirs(listOf("src/diffV2/java"))
    kotlin.setSrcDirs(listOf("src/diffV2/kotlin"))
}

// A supertype that both `Orphaned` classes extend and that is in **neither** diff jar.
// `javac` will not compile a class whose supertype is missing, so the type has to exist
// to compile and then be kept out of the artifacts — which is exactly the situation the
// differ's "inheritance not checked" path exists for: a real superclass living in
// *another dependency*. Its output is a compile classpath entry and nothing else; no
// `Jar` task here reads it.
val diffAbsent = sourceSets.create("diffAbsent") {
    java.setSrcDirs(listOf("src/diffAbsent/java"))
    // The Kotlin source set of a Java source set *inherits* the Java srcDirs, so without
    // this the Kotlin compiler would read `src/diffAbsent/java` too. Harmless while it
    // holds no `.kt` file, and a `CLASSIFIER_REDECLARATION` waiting for the day one
    // lands. The set is deliberately Java-only, so say so.
    kotlin.setSrcDirs(emptyList<String>())
}

listOf(
    Triple("diffV1", "compileDiffV1Java", diffV1),
    Triple("diffV2", "compileDiffV2Java", diffV2),
).forEach { (sourceSetName, javaTaskName, _) ->
    configurations.named("${sourceSetName}CompileClasspath") {
        extendsFrom(configurations.getByName("implementation"))
    }
    // The main output carries `ExpectedMembers`; the diff fixtures live in their own
    // packages and do not annotate (the rule-coverage test in `:index` is what
    // self-describes them), so the classpath is only the JDK plus this module's deps.
    tasks.named<JavaCompile>(javaTaskName) {
        val main = sourceSets.getByName("main")
        classpath = files(main.output) + (classpath ?: files())
    }
    // The absent supertype compiles but is never packaged. Putting its output on the
    // compile classpath is also what orders `compileDiffAbsentJava` before this compile.
    tasks.named<JavaCompile>(javaTaskName) {
        val absent = sourceSets.getByName("diffAbsent")
        classpath = files(absent.output) + (classpath ?: files())
    }
}

// Every archive this module produces is reproducible: fixed timestamps, sorted entries.
tasks.withType<AbstractArchiveTask>().configureEach {
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

val diffV1Jar = tasks.register<Jar>("diffV1Jar") {
    archiveBaseName.set("diff-fixtures-v1")
    destinationDirectory.set(layout.buildDirectory.dir("diff-fixtures"))
    from(diffV1.output)
}

val diffV2Jar = tasks.register<Jar>("diffV2Jar") {
    archiveBaseName.set("diff-fixtures-v2")
    destinationDirectory.set(layout.buildDirectory.dir("diff-fixtures"))
    from(diffV2.output)
}

tasks.named<Jar>("jar") {
    from(noDebug.output)
}

// The `-sources.jar`: the exact sources every fixture class was compiled from, so
// sources-pairing (T-007/T-020) has a ground-truth corpus from day one.
val sourcesJar = tasks.register<Jar>("sourcesJar") {
    archiveClassifier.set("sources")
    from("src/main/java", "src/main/kotlin", "src/nodebug/java")
}

// `build` (and therefore `check`) always produces both jars; nobody should discover a stale
// or missing `-sources.jar` halfway through a differential test run.
tasks.named("build") {
    dependsOn(sourcesJar, diffV1Jar, diffV2Jar)
}

// A small multi-release jar (issue #29). Not the main corpus and not the diff
// pair: its own directory and base name, so FixtureJars.singleJar still sees
// exactly one testfixtures-*.jar. Four source sets, one archive:
// base classes at the root, and the same names (plus version-only classes)
// under META-INF/versions/11|17|21. Compiled with the module toolchain, so the
// class-file major stays one this JDK's javap can read.
val mrBase = sourceSets.create("mrBase") {
    java.setSrcDirs(listOf("src/mrBase/java"))
    kotlin.setSrcDirs(emptyList<String>())
}
val mr11 = sourceSets.create("mr11") {
    java.setSrcDirs(listOf("src/mr11/java"))
    kotlin.setSrcDirs(emptyList<String>())
}
val mr17 = sourceSets.create("mr17") {
    java.setSrcDirs(listOf("src/mr17/java"))
    kotlin.setSrcDirs(emptyList<String>())
}
val mr21 = sourceSets.create("mr21") {
    java.setSrcDirs(listOf("src/mr21/java"))
    kotlin.setSrcDirs(emptyList<String>())
}

val mrJar = tasks.register<Jar>("mrJar") {
    archiveBaseName.set("mr-fixtures")
    destinationDirectory.set(layout.buildDirectory.dir("mr-fixtures"))
    from(mrBase.output)
    into("META-INF/versions/11") {
        from(mr11.output)
    }
    into("META-INF/versions/17") {
        from(mr17.output)
    }
    into("META-INF/versions/21") {
        from(mr21.output)
    }
    manifest {
        attributes("Multi-Release" to "true")
    }
}

// The Scala pair (issue #30): `src/scalaShared` compiled by the real Scala 2 and the real
// Scala 3 compiler, each with the shapes only that version can write. The compilers come
// from Maven Central and are **build-only**: they sit in their own configurations, no
// product module can see them, and nothing here reaches the fat jar.
//
// Same naming trap as the diff pair: own directory, own base name, never `build/libs`.
// `scala-library` is copied beside the pair as a read-only corpus of real pickles (2.13)
// and real TASTy (3.x), so the soak-style tests need no network of their own.
val scala2Compiler = configurations.create("scala2Compiler")
val scala3Compiler = configurations.create("scala3Compiler")
// One configuration each: in a shared one the higher version would win and hide the other.
val scala2LibrarySources = configurations.create("scala2LibrarySources") { isTransitive = false }
val scala3LibrarySources = configurations.create("scala3LibrarySources") { isTransitive = false }

fun registerScalaJar(version: String, compiler: Configuration, mainClassName: String): TaskProvider<Jar> {
    val classesDir = layout.buildDirectory.dir("classes/scala$version")
    val sources = fileTree("src/scalaShared") + fileTree("src/scala$version")
    // A plain file collection: a `Configuration` cannot enter the configuration cache.
    val compilerClasspath = files(compiler)
    val compile = tasks.register<JavaExec>("compileScala$version") {
        description = "Compiles the Scala $version fixtures with the real compiler."
        inputs.files(sources).withPropertyName("scalaSources").withPathSensitivity(PathSensitivity.RELATIVE)
        outputs.dir(classesDir)
        outputs.cacheIf { true }
        classpath = compilerClasspath
        mainClass.set(mainClassName)
        javaLauncher.set(javaToolchains.launcherFor(java.toolchain))
        // Sorted: the compiler's own output order must not depend on the filesystem.
        argumentProviders.add(
            CommandLineArgumentProvider {
                listOf(
                    "-d", classesDir.get().asFile.path,
                    "-classpath", compilerClasspath.files.joinToString(File.pathSeparator),
                    "-nowarn",
                ) + sources.files.map { it.path }.sorted()
            },
        )
        doFirst {
            classesDir.get().asFile.deleteRecursively()
            classesDir.get().asFile.mkdirs()
        }
    }
    return tasks.register<Jar>("scala${version}Jar") {
        archiveBaseName.set("scala-fixtures-$version")
        destinationDirectory.set(layout.buildDirectory.dir("scala-fixtures"))
        from(compile)
    }
}

val scala2Jar = registerScalaJar("2", scala2Compiler, "scala.tools.nsc.Main")
val scala3Jar = registerScalaJar("3", scala3Compiler, "dotty.tools.dotc.Main")

// Each jar's `-sources.jar` beside it, which is where source pairing looks (issue #351).
val scalaSourceJars = listOf("2", "3").map { version ->
    tasks.register<Jar>("scala${version}SourcesJar") {
        archiveBaseName.set("scala-fixtures-$version")
        archiveClassifier.set("sources")
        destinationDirectory.set(layout.buildDirectory.dir("scala-fixtures"))
        from("src/scalaShared", "src/scala$version")
        into("dev/jdx/scalafix")
    }
}

val scalaLibraries = tasks.register<Sync>("scalaLibraries") {
    description = "Copies both scala-library jars beside the fixtures as a real-world corpus."
    into(layout.buildDirectory.dir("scala-libraries"))
    // Both libraries' sources: the exact Scala 3 positions check the Scala 2 lexer (issue #351).
    from(scala2LibrarySources, scala3LibrarySources)
    from(scala2Compiler) { include("scala-library-*.jar") }
    from(scala3Compiler) { include("scala-library-*.jar", "scala3-library_3-*.jar") }
}

// The Groovy fixtures (issue #30), compiled by the real groovyc. Same rules as the Scala
// pair: a build-only compiler in its own configuration, its own directory and base name.
val groovyCompiler = configurations.create("groovyCompiler")
val compileGroovyFixtures = tasks.register<JavaExec>("compileGroovyFixtures") {
    description = "Compiles the Groovy fixtures with the real compiler."
    val compilerClasspath = files(groovyCompiler)
    val sources = fileTree("src/groovy")
    val classesDir = layout.buildDirectory.dir("classes/groovy-fixtures")
    inputs.files(sources).withPropertyName("groovySources").withPathSensitivity(PathSensitivity.RELATIVE)
    outputs.dir(classesDir)
    outputs.cacheIf { true }
    classpath = compilerClasspath
    mainClass.set("org.codehaus.groovy.tools.FileSystemCompiler")
    javaLauncher.set(javaToolchains.launcherFor(java.toolchain))
    argumentProviders.add(
        CommandLineArgumentProvider { listOf("-d", classesDir.get().asFile.path) + sources.files.map { it.path }.sorted() },
    )
    doFirst {
        classesDir.get().asFile.deleteRecursively()
        classesDir.get().asFile.mkdirs()
    }
}
val groovyJar = tasks.register<Jar>("groovyJar") {
    archiveBaseName.set("groovy-fixtures")
    destinationDirectory.set(layout.buildDirectory.dir("groovy-fixtures"))
    from(compileGroovyFixtures)
}

// The corpus wiring depends on :testfixtures:jar. Hanging the MR jar off that
// task produces it on a clean check without a fifth jar property
// (verifyFixtureCorpusWiring asserts exactly jar, sourcesJar, diffV1Jar, diffV2Jar).
tasks.named<Jar>("jar") {
    dependsOn(mrJar, scala2Jar, scala3Jar, scalaLibraries, scalaSourceJars, groovyJar)
}
tasks.named("build") {
    dependsOn(mrJar)
}

dependencies {
    // Property tests for the shared test helpers (T-054/T-055). Versions live
    // only in the catalog — never inline (T-001 rule).
    testImplementation(libs.kotest.property)
    scala2Compiler(libs.scala2.compiler)
    scala3Compiler(libs.scala3.compiler)
    scala2LibrarySources(variantOf(libs.scala2.library) { classifier("sources") })
    scala3LibrarySources(variantOf(libs.scala3.library) { classifier("sources") })
    groovyCompiler(libs.groovy)
}

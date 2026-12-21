# Classpath & workspaces

jdx answers from a classpath made of jars, class directories, source directories, Maven coordinates and the JDK. This guide covers every way to supply one — per command, as a named workspace, or by letting jdx discover your project.

## The JDK is always there

The running JDK's standard library is on every classpath (through `jrt:/`), paired with its
`src.zip` when the JDK ships one. Pass `--no-jdk` to leave it out.

## Per-command flags

| Flag | Adds |
|---|---|
| `--jars <path\|glob\|dir>` | jar files, class directories, folders of jars or globs (repeatable) |
| `--coord g:a:v` | a Maven artifact, plus its `-sources.jar` when available (repeatable) |
| `--fetch` | permission to download `--coord` artifacts; without it, only local caches are used |
| `--repo <url>` | an extra Maven repository, tried before Maven Central (repeatable) |
| `--no-jdk` | removes the JDK |
| `--release N` | multi-release feature to serve (`--multi-release` is the same flag). Omitted, the running JDK feature is used. `8` serves base entries only. Below 8 is a usage error. An explicit value stays in-process |

`jdx usages` additionally takes `--src <dir>` for project source directories.

**Quote globs.** `--jars` and `--src` each take one value per occurrence (jdx expands
the glob). An unquoted `lib/*.jar` is expanded by the shell into many argv tokens and
exits 3 with a hint to quote it — or repeat the flag per path:

```bash
jdx outline PluginUtils --jars "$HOME/.../lib/*.jar"
jdx outline PluginUtils --jars a.jar --jars b.jar
```

**A folder of jars.** A folder that holds jars (`.jar`/`.zip`) and no `.class`
files, such as a Minecraft `mods/` folder or a `libs/` folder, reads as those jars,
including jars in subfolders (`mods/client/`, `mods/1.21/`). Symlinked folders are
not followed. To read only the top level, use the glob `--jars 'mods/*.jar'`. A
folder with `.class` files anywhere below it is still one class directory. Jars
nested *inside* a jar are opened too, see below.

**Jar-in-jar libraries.** A jar that bundles libraries as `META-INF/jars/<lib>.jar`
(Fabric) or `META-INF/jarjar/<lib>.jar` (Forge, NeoForge) is read together with those
nested jars. Each nested jar is its own root, so its classes, lang files and other
resources are searched like any other jar, and every hit is attributed to the outer jar
plus the nested path: `mod.jar!META-INF/jars/lib.jar`. Nested jars may nest again, to
three levels. They are read in memory and never extracted to disk. A ZIP64 nested jar is read like any other. A nested file that is
not a zip, or whose records are damaged, is skipped with a `NESTED_JAR_SKIPPED` warning that names
the outer jar and the nested path (`skipped nested jar mod.jar!META-INF/jars/lib.jar: is not a zip`);
the query still runs. When two mods bundle the same library, it appears once per
mod, which is what shows a duplicate. Use `--in 'META-INF/jars'` to look only at nested
jars, and `--exclude 'META-INF/jars'` (on commands that have `--exclude`) to leave them out. A Spring Boot fat jar's `BOOT-INF/lib/<lib>.jar` and a WAR's
`WEB-INF/lib/<lib>.jar` are read the same way (issue #186), and a hit reads
`app.jar!BOOT-INF/lib/lib.jar`. Use `--in 'BOOT-INF/lib'` or `--exclude 'BOOT-INF/lib'`
to narrow. The app's own classes under `BOOT-INF/classes/` (`WEB-INF/classes/` in a WAR)
keep their real names, so `jdx show com.acme.App --jars app.jar` finds them (issue #204).
The prefix is stripped only when the jar has `BOOT-INF/lib/`, `WEB-INF/lib/` or a
`Spring-Boot-Classes` manifest attribute; resource paths are listed as stored.

**A pasted classpath.** One `--jars` value may be a classpath string, the parts joined
by `:` (`;` on Windows), as Gradle, `mvn dependency:build-classpath` or a launcher's
`-cp` prints it. It is split only when the whole value names no file and every part
exists, so a typo still exits 5 with `no such artifact`:

```bash
jdx search ModInitializer --jars "$(cat classpath.txt)"
```

```console exec max-lines=8
$ jdx ls com.google.gson.stream --coord com.google.code.gson:gson:2.14.0
```

Finding which jar in that set contains a class is [Find class in jar](find-class-in-jar.md).
Passing the Loom-mapped Minecraft jar with the same `--jars` flag is
[Inspect a Minecraft mod jar](minecraft-mods.md).

### Maven coordinates

Coordinates resolve from `~/.gradle/caches` and `~/.m2` first — usually no download is
needed. With `--fetch`, a missing artifact is downloaded from Maven Central (or your `--repo`
mirrors) into the jdx cache, with checksum verification. Network access is opt-in per
invocation: jdx never downloads anything you did not ask for. The daemon, MCP server, and
HTTP API never fetch either — prime caches once cold with `--fetch`, or store explicit
`--jars`, before warm queries against stored `--coord` roots. MCP classpath tools also
accept `jars` and `coord` on the call (the same values as `--jars` and `--coord`, still
without a download) and `discover` for project auto-discovery when no stored workspace
is available. A stored workspace that exists still wins.

## Named workspaces

A workspace is a named, ordered classpath stored once and reused everywhere — the CLI, the MCP
server, the daemon, the HTTP API and `jdx batch`:

```bash
jdx ws create myapp --jars 'libs/*.jar' --src ./src --coord com.google.code.gson:gson:2.14.0
jdx ws add myapp build/classes/java/main
jdx ws list
jdx ws info myapp
```

Select one per command with `-w`, per shell with `JDX_WORKSPACE`, or per machine with
`jdx ws use`:

```bash
jdx -w myapp usages 'com.example.Service#run()'
export JDX_WORKSPACE=myapp
jdx ws use myapp            # default when neither -w nor JDX_WORKSPACE is set
jdx ws use --clear
```

Reference: [Project and library configuration](https://mohammadmd1383.github.io/jdx/docs/reference/ws/).

Explicit `--jars` / `--coord` flags always merge in front of the selected workspace.

## Project auto-discovery

With no workspace selected, jdx walks up from the working directory looking for
`settings.gradle(.kts)`, `build.gradle(.kts)`, `pom.xml` or `.idea/`. On a hit it assembles a
classpath from the project's own sources and build output plus the dependency jars it can find
in the Gradle and Maven caches. jdx never runs Gradle or Maven to do this; when it cannot pin
down the exact dependency set it says so with a `PROJECT_DISCOVERY_FALLBACK` warning.
Versions written as Gradle properties (`${project.property("loader_version")}`,
`${property("x")}`, `${x}`, `$x`, `${project.x}`) are read from the project's `gradle.properties`.

In a Fabric Loom project (one that applies `fabric-loom` or `net.fabricmc.fabric-loom`), jdx
also adds the Minecraft jar Loom built for the project's version (the `com.mojang:minecraft:<v>`
coordinate, or the `minecraft_version` property). It looks in the project's
`.gradle/loom-cache/minecraftMaven`, then `~/.gradle/caches/fabric-loom/minecraftMaven`, then
`~/.gradle/caches/fabric-loom/<v>/`. If Loom has not built that version yet, a
`PROJECT_DISCOVERY_FALLBACK` warning names the version and tells you to run `./gradlew build`
once. A not-found answer for a `net.minecraft` class repeats that. jdx does not remap: older
versions with several mapping variants in the cache are skipped, so pass that jar with `--jars`.
Reading one class or method of a dependency on that classpath is
[View source code of a Maven dependency](dependency-source.md).

## Resolution order

1. Explicit flags (`--jars`, `--src`, `--coord`).
2. `-w <name>`.
3. `JDX_WORKSPACE`, then the `jdx ws use` default.
4. Project auto-discovery.
5. The JDK — always appended unless `--no-jdk`.

When nothing resolves for a command that needs a classpath, jdx exits `4`.

## The index cache

jdx keeps a persistent index keyed by content hash, so an unchanged jar is never re-read.
Everything in it can be regenerated:

```bash
jdx cache info     # location, size, artifact and class counts
jdx cache gc       # evict artifacts no workspace references, plus stale edge files
jdx cache clear    # wipe it; re-indexed on demand
```

With `JDX_INDEX_CACHE=1`, the graph queries (`usages`, `callers`, `calls`, `samples`)
also cache each jar's extracted reference edges under `index/edges/` (and `hierarchy --down`
caches supertype edges there as `.supers` files). `jdx cache gc`
removes the stale ones (jar gone or changed, other jdx build, corrupt), and `jdx cache clear`
removes them all. See
[Edge cache for graph queries](serving.md#edge-cache-for-graph-queries-opt-in).

Cache, config and runtime directories follow each OS's conventions (`~/.cache/jdx` and
`$XDG_*` on Linux, `~/Library/Caches` on macOS, `%LOCALAPPDATA%` on Windows) and can be
overridden with `JDX_*` variables — the full table is in the
[design specification](../PROPOSAL.md#17-security-and-safety).

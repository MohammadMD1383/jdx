# Changelog

## Unreleased

## v1.8.18 (2026-12-24)

- Scala classes print as Scala, for Scala 2 and Scala 3 (issues #30, #351,
  #352, #354): `def curried(a: Int)(b: Int): Int`, read from the signature the
  compiler leaves in the jar, with inherited and mixed-in members in the
  class's own types. `body`, `source` and `doc` read `.scala` files from a
  paired sources jar, and for Scala 3 `doc` needs only the binary jar.
  `--view jvm` still shows the class file.
- Groovy classes print without what groovyc added (issue #30): properties fold
  into one row, default arguments show as `= ...`, and a trait's implemented
  methods are no longer called abstract. `.groovy` sources are not read.
- Optional native binary for Linux x64 and macOS arm64 (issue #31):
  `jdx-native-<version>-<platform>.tar.gz` starts without a JVM. The
  installation guide lists what it cannot do.
- `jdx body` and `jdx source --around` show readable code for a Kotlin class
  without sources (issue #358). They always fell back to `javap` before. The
  source line says `as Kotlin` or `as Java`, and `--json` provenance has
  `reconstruction`.
- One place in decompiled text that does not parse no longer costs the other
  members of the class their readable body (issue #373). In
  `kotlinx.coroutines.flow.FlowKt` alone that was every member.
- A parameter list names exactly one overload (issues #353, #366, #367, #368):
  `put(int)` is not `put(int[])`, `m(java.util.Date)` is not
  `m(java.sql.Date)`, and `Sub#put(int)` finds the inherited method instead of
  a declared `put(int[])`. A qualified type that no overload takes now exits
  1 and lists the real overloads. `body` no longer exits 6 on a parameter such
  as `Map.Entry<K, V>`.
- A type is found by its exact name when its package starts with an underscore
  or a capital, for example `_COROUTINE.ArtificialStackFrames` (issue #372).
- `javap` output no longer contains the JVM's `Picked up JAVA_TOOL_OPTIONS`
  notice, which hid the first member of a class from `body` (issue #374).
- With the opt-in index cache (`JDX_INDEX_CACHE=1`), warm `search` and
  `hierarchy` read far fewer classes (issue #356), and `hierarchy` keeps its
  warnings about classes that cannot be loaded (issue #355). A jar entry that
  cannot be unpacked is a warning instead of a crash.

## v1.8.17 (2026-12-22)

- `jdx diff --used-by <jar|dir|glob>` answers "which of these changes hit my
  mod?" (issue #338). Only findings the consumer's bytecode touches are kept,
  each with where it is used:
  `  used by mod.Uses#put(...) (call)  Uses.java:6`. Matching is on the JVM
  identity, not names. A call or field access matches when the name and
  erased descriptor match and the owner is the finding's type or inherits
  from it (a call through `ServerPlayer` reaches a `Player` member), so a
  same-name member of an unrelated type never matches. Overrides, supertypes,
  annotations and types in the consumer's own signatures count too, as do
  classes and lambdas left without an implementation of a newly abstract
  method, and so do
  Mixins: `@Mixin` targets act as supertypes, and `method = "..."` selectors and
  `@At(target = "...")` strings match. Text mode shows up to 3 sites per finding;
  `--json` lists all of them in `findings[].usedBy`.
- `jdx diff --package P` / `--exclude-package P` (repeatable) limit the
  comparison to some packages, for example `--exclude-package '*.mixin'` for
  packages that are not API (issue #338). Like `--used-by`, they narrow the
  tally and the `--fail-on` gate. A line under the tally says how many
  findings were left out, and `--json` has the same count as `result.scope`.
  When both sides share a file name, the header now tells them apart:
  `26.3/minecraft-common.jar -> 26.4/minecraft-common.jar`.
- Fabric Loom projects auto-discover with no flags (issue #336). Script
  versions written as Gradle properties (`${project.property("x")}`,
  `${property("x")}`, `${x}`, `$x`, …) are read from `gradle.properties`, and
  jdx adds the Minecraft jar Loom built for the project's version (the
  project's loom cache, then `~/.gradle/caches/fabric-loom`). If Loom has not
  built that version yet, a warning and the `net.minecraft` not-found hint
  name the version and `./gradlew build`.
- `jdx body` and `jdx source --around` now read Vineflower output that uses
  numeric anonymous-class names (`import ...Player.1;`, `return new 1(this);`).
  `Player#giveExperiencePoints` returns its decompiled body again (issue
  #335). When the default ladder still has to fall back to `javap`, a new
  `DECOMPILER_FALLBACK` warning says why Vineflower could not serve it.
- Quieter warnings (issue #337): `PROJECT_DISCOVERY_FALLBACK` ("pass --jars
  for dependencies") is no longer printed when `--jars` or `--coord` was
  passed, and `members --no-jdk` no longer warns that `java.lang.Object` is
  unresolved.
- `jdx diff` reports an abstract method added to a class that others can extend
  as breaking, with the new rule `ABSTRACT_METHOD_ADDED` (issue #346). It was
  informational before, so `--fail-on breaking` passed although compiled
  subclasses would throw `AbstractMethodError`.
- Warm `usages` with the opt-in index cache (`JDX_INDEX_CACHE=1`) is much
  faster (issue #269): cache files are now indexed, so a query decodes only
  the references it needs. On the Minecraft 1.21.1 client jar it measured
  181 ms on a GitHub runner (140 ms with `--no-jdk`). Existing cache files are
  rebuilt once on the next query.
- Arch Linux package `jdx-bin` (issue #316): build and install it from
  `packaging/aur` with `makepkg -si`. It is not on the AUR yet. `jdx upgrade`
  on such an install names the right way to upgrade.

## v1.8.16 (2026-12-11)

- `jdx since` covers the rest of issue #27. `--history JAR` (repeat it, oldest
  version first, or name a directory of jars) answers for a library: the first
  listed version with the type or member, labelled from the file name, plus the
  versions that deprecated and removed it:
  `com.google.gson.JsonParser#parseString(java.lang.String)  since 2.8.6`. The
  wire `since` command takes the same list as a `history` parameter. A JDK API
  the running JDK no longer has now says when it went:
  `java.lang.Compiler  since 8 (or earlier) (deprecated for removal in 9) (removed in 21)`
  (`--json`: `removedIn`). `jdx members --since` and `jdx outline --since`
  (MCP `since: true`) put the JDK release on every row:
  `method public boolean isEmpty()  [since 11]`.

- `--print-namespace NS` prints an answer's names in another namespace of the
  `--mappings` file (issue #286, follow-up to #24), for example an
  intermediary jar answered in Yarn names:
  `jdx body 'net.minecraft.entity.Entity#baseTick' --jars minecraft-intermediary.jar --mappings yarn.tiny --print-namespace named`
  prints `this.getWorld()`, `this.stopRiding()` and so on in place of `method_*` names.
  The answer is headed by `names: printed in named (the jar's names are intermediary) via …`,
  and `--json` gains a top-level `names` object. It works on every command
  that takes `--mappings`, as `printNamespace` over MCP, HTTP, batch lines
  and the daemon. Qualified class names and `Owner#member` refs are always
  rewritten. A bare name is rewritten only when it maps to exactly one
  name and either contains a digit (`class_1297`, `method_5773`, SRG
  `func_*`) or is a capitalized class name. Source file names and paths
  are never rewritten. Nothing is remapped, and the default output is
  unchanged.

- `jdx body --kotlin-mode lexer` is checked against the compiler (issue #180).
  A corpus of the shapes that confuse brace matching (templates holding
  braces, lambdas and nested strings; multi-line raw strings; trailing
  lambdas; expression bodies continued by `.`, `?:`, `&&` and `||`) must
  slice every function and property to the same end offset as PSI. Fixes
  along the way:
  - a raw string ending in extra quotes (`"""a""""`) no longer opens a new string;
  - Kotlin 2.1 multi-dollar strings (`$$"""…${…"""`) treat a single `$` as text;
  - `@file:` annotations, including `@file:[A B]`, no longer make the whole
    file "unconfident";
  - a comment at the end of a declaration's last line is part of the slice, as in PSI.

  When the lexer cannot scan a file, the reconstructed body now carries a
  `KOTLIN_LEXER_DEGRADED` warning saying what could not be scanned. Before,
  the fallback was silent.

- `--mappings FILE` now works on `jdx outline`, `samples`, `annotated` and
  `resolve` too (issue #287, follow-up to #24), so every ref-taking command
  takes a mapping file. The ref (the annotation type for `annotated`) is
  tried as typed, then under its other-namespace names, and the answer is
  headed by the `mapped:` line. The same four take the `mappings` parameter
  over MCP (`jdx_outline`, `jdx_samples`, `jdx_annotated`, `jdx_resolve`),
  on `GET /v1/<command>`, on batch lines and through a running daemon.

- Homebrew formula CI (issue #292, follow-up to #289). A new `homebrew`
  workflow runs `brew audit --strict`, `brew install` and `brew test` on
  macOS for every pull request that touches `Formula/` or
  `scripts/update-homebrew-formula.sh`. The release workflow gains a
  `homebrew` job: once a release is published it renders `Formula/jdx.rb`
  for the new tag, pushes the bump to `main` and dispatches the formula
  check, so `brew upgrade jdx` follows releases with no manual step.

- `jdx usages --src <dir>` classifies source-directory hits best-effort
  instead of always reporting `ref` (issue #182): a member followed by `(`
  is `call`, an assigned member (`=`, `+=`, `++`, `--`) is `write`, another
  member mention is `read`, `new Type` is `new`, and anything uncertain
  stays `ref`. `--kind call|read|write|new|ref` now keeps the source rows
  of that kind, so a project's own call sites are no longer dropped by
  `--kind call`. Comments and string literals do not decide the kind.

- `jdx usages` no longer answers "no usages of 'X' in the workspace" when the
  target resolved and `--exclude` dropped every row (issue #326). It re-scans
  just the excluded artifacts and says where the rows are:
  `no usages of 'net.minecraft.class_148' outside excluded artifacts: N rows in --exclude 'minecraft-*' (minecraft-1.21.1-intermediary.jar) (drop --exclude to list them; --kind throw --sites lists athrow sites instead)`.
  The exit stays 1 (empty answer), and the re-scan only runs when the
  answer is already empty.
- `jdx since` reports when the running JDK deprecated an API and when it marked
  it for removal (issue #324, slice of #27), read from the `@Deprecated` /
  `forRemoval` data already in `ct.sym`:
  `java.util.Observable  since 8 (or earlier) (deprecated in 9)`,
  `java.lang.Integer#<init>(int)  since 8 (or earlier) (deprecated in 9, for removal in 16)`.
  The release is the first of the unbroken deprecated run that ends at the
  running JDK. `--json` hits gain `deprecatedSince`, `forRemoval` and
  `removalSince` only when deprecated, so other output is unchanged. The same
  answer reaches MCP `jdx_since`, `GET /v1/since` and batch `since` lines.

## v1.8.15 (2026-12-10)

- `jdx flow` takes `--mappings FILE` (issue #308, slice of #24): a method
  ref named in another namespace (Yarn, Mojang, SRG/TSRG) is tried as typed,
  then under its other-namespace names, and the answer is headed by the
  `mapped:` line (`mapping` object in `--json`). Same on MCP `jdx_flow`
  (`mappings` param), `GET /v1/flow?mappings=`, `flow` batch lines and a
  running daemon. Producers (`call Owner#m`, `field Owner#f`) and thrown
  types stay in the jar's namespace.

- `jdx usages X --kind throw --sites` lists the real `athrow` sites of an
  exception type (issue #313, follow-up to #28). It is built on the
  `jdx flow` analyzer: one `File.java:line` row per throw whose traced
  producer is statically `X`, with `via new X`, `caught X`, `param …` or
  `checkcast …`. A call result is attributed by its declared return type
  and marked `(declared return type)`; `unknown` producers are never
  attributed. Opt-in, because it analyzes every method that holds an
  `athrow` (narrow with `--in`); plain `--kind throw` still reads `throws`
  declarations. On the wire as `sites` on MCP `jdx_usages`,
  `GET /v1/usages?sites=true`, batch lines and the daemon.

- `jdx daemon status --help` no longer says `indexed artifacts` stays 0 with
  no persistent index (issue #311): since 1.8.10 the row counts the opt-in
  edge cache (`JDX_INDEX_CACHE=1`), with size and stale files. The help now
  says so; queries still read live roots.

## v1.8.14 (2026-12-09)

- `jdx since` is on the wire (issue #310, part of #27): MCP tool
  `jdx_since` (query, workspace), `GET /v1/since` on `jdx serve`, `since`
  lines in `POST /v1/batch` and `jdx batch`, and the `since` RPC command.
  Same text and `--json` as `jdx since`. Like `diff` and `mappings`, it reads
  no classpath, so it answers with no stored workspace. Over MCP and HTTP the
  answer comes from the server's JDK; the `jdx since` CLI still answers
  in-process from the JDK that runs it.

- Homebrew install docs add `brew trust mohammadmd1383/jdx` (issue #305):
  Homebrew 7 refuses to load a formula from an untrusted third-party tap, so
  `brew install mohammadmd1383/jdx/jdx` failed right after `brew tap`.

- `jdx flow` is on the wire (issue #291, follow-up to #288): MCP tool
  `jdx_flow` (query, workspace, jars/coord/discover, limit), `GET /v1/flow`
  on `jdx serve`, `flow` lines in `POST /v1/batch` and `jdx batch`, and the
  `flow` RPC command, so a running daemon now answers `jdx flow` warm
  (`--no-daemon` forces in-process, as on the other read commands). Same
  answer, text and `--json`, cold, warm, over MCP and over HTTP.
  `--mappings` on `flow` is still open (issue #308).

- `jdx since` no longer lets a later override hide that a member was
  inherited earlier (issue #301, part of #27): `jdx since
  java.util.ArrayList#hashCode` answered `since 11`, the release ArrayList
  added its own override, although `ArrayList.hashCode()` resolved through
  `AbstractList` since Java 1.2. When a declared member's release is later
  than the type's, each earlier release is checked by JVM resolution (the
  superclass chain, then superinterfaces; constructors and static interface
  methods are not inherited) and the earliest release wins: `since 8 (or
  earlier) (inherited from java.util.AbstractList before 11)`. `--json` hits
  gain `declaredSince` and `inheritedFrom` only in that case.

- `--mappings` no longer hides an empty answer behind `not found: <typed
  ref>` (issue #294): when the translated target exists but has no calls
  (or callers, or usages), e.g. `jdx calls` on a Yarn-named getter against an
  intermediary jar, the answer is `no calls from '<jar name>' in the
  workspace` under the `mapped:` line (still exit 1; `--json` keeps the error
  envelope and gains the `mapping` object). A real answer from a later
  candidate still wins. Same on MCP, HTTP, batch lines and the daemon.

- `jdx since` finds members a type inherits (issue #295, part of #27): when
  the type does not declare the member, its superclasses and interfaces are
  searched breadth first, as the JVM resolves it, and the answer names the
  declaring type under an `inherited:` line with the queried type's own
  release, e.g. `jdx since 'java.lang.Thread$Builder$OfVirtual#unstarted'`
  answers `java.lang.Thread$Builder#unstarted(java.lang.Runnable)`. `--json`
  gains an `inheritedBy` object on such answers. Before, this was exit 1.

- `jdx since` flags APIs that first shipped as a preview (issue #296, part of
  #27): `java.lang.Record  since 14 (preview; final in 16)`,
  `java.lang.Thread#ofVirtual()  since 19 (preview; final in 21)`, and
  `(preview; not final in JDK N)` while still preview. Read from ct.sym's
  preview markers (JDK 14+), the runtime image's `@PreviewFeature`, and the
  `@Deprecated(forRemoval=true)` marking JDK 13 used for text-block methods
  such as `String#formatted`. `--json` hits gain `"preview":true` and
  `"finalSince"` only when preview; other hits are unchanged.

## v1.8.13 (2026-12-08)

- New `jdx flow <method>` (issue #288, first slice of #28 dataflow-lite):
  for one method, read from bytecode only, it lists the declared `throws`,
  every `throw` site with the type that reaches it (`new`, a caught
  exception, a parameter, a call result, ...), every value `return` with
  what can reach it (`null`, `const "zero"`, `param s`, `field Owner#f`,
  `call java.lang.String#trim()`, ...; `|`-joined when paths merge), and the
  `try`/`catch` regions, each with `File.java:line`. One method only: values
  are traced through locals, `dup` and `checkcast`, with no inter-procedural
  reasoning and no aliasing. Text and `--json`, `--limit`, the usual
  classpath flags. CLI only for now (runs in-process).

- Homebrew install (issue #289, part of #31): this repository is now its own
  tap. `brew tap mohammadmd1383/jdx https://github.com/MohammadMD1383/jdx`
  then `brew install mohammadmd1383/jdx/jdx` installs the release
  bundle (`jdx-<version>.tar.gz`) on macOS and Linux, pinned to Homebrew's
  `openjdk@21`.
  `Formula/jdx.rb` is generated by `scripts/update-homebrew-formula.sh`
  from a release's published `.sha256` assets, and is bumped on `main`
  after each release. `jdx upgrade` on a Homebrew install now says to run
  `brew upgrade jdx` (exit 3, as before).

- `--mappings FILE` now works on `jdx hierarchy`, `implementors`,
  `signature`, `doc` and `source` too (issue #284, part of #24): the ref is
  tried as typed, then under its other-namespace names from the file, and
  the answer is headed by the `mapped:` line. The same five commands take
  the `mappings` parameter over MCP (`jdx_hierarchy`, ...), on
  `GET /v1/<command>`, on `POST /v1/batch` / `jdx batch` lines, and when
  the CLI forwards to a running daemon. `source --around` is not translated.

- NDJSON batch lines honour a `mappings` param (issue #282, part of #24): on
  `show`, `members`, `body`, `usages`, `callers` and `calls`, a line sent to
  `POST /v1/batch` or `jdx batch` with `"params":{"mappings":"FILE"}`
  translates its ref exactly like CLI `--mappings` and `GET ?mappings=`.
  Both adapters share one helper; a missing or unreadable file fails only
  its own line, never the stream. `mappings` lines are unchanged.

- `--mappings FILE` on `jdx show`, `members`, `body`, `usages`, `callers` and
  `calls` no longer forces the query in-process (issue #280, part of #24):
  with a daemon running for the workspace, the CLI forwards the file's
  absolute path and the daemon translates the ref server-side, so the warm
  answer (text and `--json`) matches the in-process one. A path that is not
  a readable file, or a warm exit 1 (e.g. an older daemon that ignores the
  parameter), runs in-process as before.

- `jdx serve` takes an optional `mappings` query parameter on
  `GET /v1/show`, `/v1/members`, `/v1/body`, `/v1/usages`, `/v1/callers` and
  `/v1/calls` (issue #278, part of #24): a mapping-file path on the server's
  machine, used exactly like CLI `--mappings` and the MCP `mappings`
  parameter — a translated hit's envelope gains the `mapping` object, and a
  missing file is HTTP 400 before any lookup. `/v1/mappings` keeps its own
  `mappings` parameter.

- The MCP tools `jdx_show`, `jdx_members`, `jdx_body`, `jdx_usages`,
  `jdx_callers` and `jdx_calls` take an optional `mappings` parameter
  (issue #276, part of #24): a mapping-file path on the server's machine,
  used exactly like CLI `--mappings` — a ref typed in another namespace is
  translated to the jar's names and the envelope gains the `mapping` object.
  `jdx_mappings` keeps its own `mappings` parameter.

## v1.8.12 (2026-12-08)

- `--mappings FILE` now works on `jdx usages`, `jdx callers` and `jdx calls`
  (issue #272, part of #24): a type or `Type#member` typed in another
  namespace of the mapping file is translated to the jar's names, e.g.
  `jdx callers 'net.minecraft.entity.Entity#tick' --mappings mappings.tiny`
  against an intermediary jar, with the same `mapped:` provenance line and
  `--json` `mapping` object as `show`/`body`. All other flags apply to the
  translated query. In-process only.

- `--mappings FILE` now translates member refs (issue #270, part of #24):
  `jdx show` and the new `jdx body --mappings` accept a `Type#member` typed in
  another namespace, mapping both the class and the member name, e.g.
  `net.minecraft.entity.Entity#tick` -> `net.minecraft.class_1297#method_5773`
  in an intermediary jar. An overloaded target name carries its exact JVM
  descriptor in the target namespace (`a#a(La;)Z`) so the answer stays
  unambiguous; a typed parameter list filters by arity. In-process only.

- New `jdx since <ref>` (issue #266, part of #27): which JDK release
  introduced a type or member, e.g. `jdx since java.lang.String#isBlank` →
  `since 11`. A member name lists every overload with its own release; a
  parameter list picks one. The data is the running JDK's own `lib/ct.sym`
  (releases 8 to N-1 on JDK N) plus its runtime image for release N, read
  with ASM, never loaded; no network. `since 8 (or earlier)` marks the oldest
  release ct.sym covers. `--json` gives `results[] {ref, kind, since,
  orEarlier}` and `source`. Exits 1 when the JDK has no such type or public
  member, 5 when `ct.sym` is missing. CLI only for now (no MCP tool yet).

- `jdx show` and `jdx members` take `--mappings FILE` (issue #264, part of
  #24). A type typed in another namespace of a Tiny, ProGuard or SRG/TSRG
  file is found in the jar you pass. For example, `net.minecraft.entity.Entity`
  finds `net.minecraft.class_1297` in an intermediary jar. The ref is tried as
  typed first, then the file's other names in file order. The answer uses the
  jar's own names, under a `mapped: <typed> (<ns>) -> <jar name> (<ns>) via
  <file>` line, and `--json` gains a `mapping` object. Queries with
  `--mappings` run in-process and are not sent to the daemon.

- Docs: `docs/guide/serving.md` now lists measured Minecraft-scale numbers
  (issue #263, part of #5): `jdx bench --include-usages` on the vanilla 1.21.1
  client jar (8,269 classes) with and without the JDK, and `usages` /
  `callers` wall times with `JDX_INDEX_CACHE` off, cold and warm (warm
  `usages` about 4× faster, still over the §15 targets).

- `jdx mappings` (and MCP `jdx_mappings`, `GET /v1/mappings`) now reads the
  Forge/MCP formats too (issue #261, part of #24): SRG (`PK:` / `CL:` /
  `FD:` / `MD:` rows, including XSRG typed fields) and TSRG v1 with
  namespaces `obf` and `srg`, and TSRG v2 (`tsrg2 obf srg id`) with the
  namespaces its header declares. Format detection stays on the first line.
  A field with no type in the file has `descriptor: null` in `--json`, never
  a guess; TSRG v2 matches are headed by the last namespace other than `id`.
  Bad rows are `MAPPING_LINE_SKIPPED` warnings, as for Tiny and ProGuard.

- New invalidation property tests for the opt-in edge cache (issue #259,
  part of #5): random sequences of edits to a cached jar (touch, resize,
  replace) or class directory (touch, add, remove, modify a class) must each
  be a miss that rewrites the cache file, an unedited artifact must be served
  from the file without a rewrite, every answer must equal the live
  extractor, and there is one cache file per artifact throughout. Test-only;
  no behavior change.

- `jdx daemon status` now counts only edge-cache files the next query would
  actually serve (issue #257, part of #5). Before, `indexed artifacts`
  counted every `*.edges` file, including ones for a deleted or rebuilt jar,
  an upgraded JDK or an older jdx build, until `jdx cache gc` ran. Each
  file's header is checked (format, extractor stamp, and the jar, JDK,
  nested jar's outer jar or class directory behind it); the rest are shown
  as `indexed artifacts: 12 (edge cache, 28 MB; 3 stale, run jdx cache gc;
  …)`. The health payload of the daemon, `jdx serve`, MCP `jdx_health` and
  `jdx batch` gains `indexedStale`.

- With `JDX_INDEX_CACHE=1`, an `.edges` file that passes its CRC but is
  malformed inside (cut short in the body or carrying trailing bytes) is now
  treated as a miss and rescanned (issue #255, part of #5). Before, such a
  file could fail a query half-way through or be served and never rewritten.
  New generative differential tests check `usages`, `callers` and `calls`
  over seeded random call graphs cache-off, cold and warm. New
  fault-injection tests cover damaged `.edges` and `.supers` files, a jar
  replaced after caching, and a broken jar.

## v1.8.11 (2026-12-08)

- With `JDX_INDEX_CACHE=1`, class directories passed as roots (e.g.
  `build/classes/java/main`) now get an edge and supertype cache file too
  (issue #251, part of #5), instead of being rescanned on every `usages`,
  `callers`, `calls`, `samples` and `hierarchy --down` query. The file is
  keyed by the directory's real path plus the release and stamped by a hash
  over every class file's relative path, size and mtime, so adding,
  removing or changing a class is a miss. Output is byte-identical to the
  live scan. `jdx cache gc` drops a class directory's file once the
  directory is gone.

- `jdx batch` answers `diff` and `mappings` lines even when the batch's
  roots fail to resolve (e.g. `-w nope`), the way MCP, HTTP and the daemon
  already did (issue #241). Before, they failed with exit 4 like every
  other line. Lines that do need roots still get the resolution error, and
  its envelope now echoes the line's own `query` instead of `""`.

- The opt-in edge cache (`JDX_INDEX_CACHE=1`) now covers nested jar-in-jar
  libraries too (issue #249, part of #5): Fabric `META-INF/jars/`, Forge
  `META-INF/jarjar/`, Spring Boot `BOOT-INF/lib/` and WAR `WEB-INF/lib/`
  jars get their own `.edges` / `.supers` files instead of being
  re-inflated and re-parsed on every `usages`, `callers` and `hierarchy
  --down` query. Files are keyed by outer jar, nested path and release, and
  stamped by the nested jar's content (SHA-256), so changing one library is
  a miss for that library only. Output is byte-identical to the live scan.
  `jdx cache gc` sweeps them once the outer jar is gone.

- `jdx cache gc` now also sweeps stale `.supers` supertype files (issue
  #246, part of #5), the `hierarchy --down` cache from #242 that lives next
  to the edge files under `<cache-dir>/index/edges/`. Same rules as the
  `.edges` files: jar or JDK gone or changed, another format version, a
  name that does not match the file's identity, corrupt, or an abandoned
  temp file. They show up in the same `edgeFilesDeleted` list, and
  `--dry-run` lists them without deleting. `jdx cache clear` already
  removed them.

- `jdx mappings` is now on the wire too (issue #227): the MCP tool
  `jdx_mappings`, `GET /v1/mappings?query=…&mappings=FILE` on `jdx serve`,
  the daemon socket and `jdx batch` take the mapping file in a `mappings`
  param plus `from`, `to` and `limit`, and answer byte-identical to
  `jdx mappings --json`. Like `jdx_diff` it needs no workspace and takes no
  `jars`/`coord`/`discover`. The path is read on the server's machine, so
  pass an absolute one. Nothing else remaps names yet (#24).

- `jdx hierarchy --down` uses the opt-in index cache (`JDX_INDEX_CACHE=1`)
  too (issue #242, part of #5). Each jar's and the JDK's direct supertype
  edges are read from the class headers once and kept in
  `<cache-dir>/index/edges/<id>.supers`, with the same key, size/mtime
  invalidation and CRC check as the edge cache. Only classes that can reach
  the target through those edges are fully parsed. Output is identical with
  the cache on or off. `jdx hierarchy java.util.AbstractList --down` went
  from about 3.4 s live to 1.1 s on the first cached run and 0.6 s warm.
  Class directories, nested jars and classes with an unreadable header stay
  on the live path. `jdx cache clear` removes the files.

- `jdx daemon status` now reports a real `indexed artifacts` count instead
  of a fixed 0 (issue #236, part of #5): how many jars the opt-in edge cache
  (`JDX_INDEX_CACHE=1`) holds and their size, for example
  `indexed artifacts: 12 (edge cache, 28 MB; queries still read live roots)`.
  The health payload of the daemon, `jdx serve` (`GET /v1/health`), MCP
  `jdx_health` and `jdx batch` carries the count as `indexedArtifacts` plus a
  new `indexedBytes` field. The count is a directory listing, so a stale
  file counts until `jdx cache gc` sweeps it. With the cache off or empty it
  is still `0` with the `live-roots-first` label.

## v1.8.10 (2026-12-07)

- `jdx bench --include-usages` now times usages for real (issue #234, part of
  #5). `usages-cold` runs the live scan against a 3000 ms budget, and `usages`
  runs the same query through a throwaway edge cache primed once (the
  `JDX_INDEX_CACHE=1` path) against the §15 150 ms budget. The old single row
  labelled "no indexed path yet (live scan)" is gone. Your own cache is never
  touched, and the default table is unchanged.

- `jdx mappings` looks a name up in a mapping file (issue #230, part 1 of
  #227). Give it a Tiny v2, Tiny v1 or ProGuard file (Yarn `mappings.tiny`,
  Fabric intermediary, Mojang `client.txt`) and a class, `Class#member` or bare
  name in any namespace, and it prints the name in every namespace, with
  parameter types rewritten per namespace:
  `jdx mappings class_1297 --mappings mappings.tiny` shows `bsr`,
  `net.minecraft.class_1297` and `net.minecraft.entity.Entity`.
  `--from` matches in one namespace, `--to` prints one, `--json` adds JVM
  descriptors. A name the file does not give prints `-` / `null`, never a
  guess. A line that cannot be read is a `MAPPING_LINE_SKIPPED` warning with
  its line number. It reads the file only: no classpath, no network, and no
  other command remaps yet. Tiny parameter/local rows, ProGuard inline frames
  and SRG/TSRG are not read. The MCP tool and HTTP endpoint are tracked on #227.

- `jdx cache gc` now also deletes stale edge-cache files under
  `<cache-dir>/index/edges/` (issue #232, slice of #5): files whose jar
  (or the JDK's `lib/modules`) is gone or has a different size or mtime,
  files written with another format version or extractor, corrupt files,
  and temp files left by a write that died. Valid files are kept. Text and
  `--json` (`edgeFilesDeleted`, `edgeFileBytesFreed`) name each file, why
  it was stale and the bytes freed; `--dry-run` deletes nothing.

## v1.8.9 (2026-12-07)

- Opt-in edge cache for graph queries (issue #225, slice 1 of #5). With
  `JDX_INDEX_CACHE=1`, `usages`, `callers`, `calls` and `samples` save each
  jar's (and the JDK's) extracted reference edges to
  `<cache-dir>/index/edges/` on the first query and read them back on later
  ones, so unchanged jars are not inflated and parsed again. On a test
  machine, `jdx usages 'java.lang.String#isBlank'` with the JDK went from
  about 2.6 s to 0.95 s once the cache was warm (the first run was about
  3.3 s). Output is byte-identical with the cache on or off.
  A cache file is ignored and rewritten when the jar's size or mtime
  changes, when `--release` or the JDK differs, or when a jdx build
  extracts edges differently. A corrupt or truncated file is CRC-checked
  and rescanned, and cache IO problems fall back to the live scan.
  `jdx cache clear` removes the edge files. Off by default. Class
  directories, nested jars and `hierarchy` are not cached yet.

- `verifyPerTestBudget` no longer fails a green suite for a few tenths of a
  second of machine variance (issue #2). The published unit-test budget stays
  2.5 s and the integration budget stays 120 s; the gate still prints every
  test that goes over, but it only fails the build when a test exceeds the
  budget plus a documented slack (0.5 s for unit tests, 10 s for integration;
  `-Punit.test.budget.slack` / `-Pintegration.test.budget.slack`).
  `BodyBlockPropertyTest` and `SourceBlockPropertyTest` "every shown text
  line is covered by the json" were also tightened so the 1,000-case
  properties stay well under 2.5 s — the body test had been the one that
  occasionally took 2.55 s and tripped the old hard cut.

- `resources --check` reports mods that break each other (issue #222). A
  mod can declare that it cannot run next to another mod, and the loader
  refuses to start when both are installed, but `--check` used to report
  the folder clean. Now, when an opened jar (or nested jar) declares the
  named mod in a version the range accepts, `--check` says so:
  `error: breaks 'sodium' "<0.5.0" but the opened jars provide version 0.4.10`.
  Fabric `breaks` is an error and `conflicts` a warning; Quilt
  `quilt_loader.breaks` is an error; NeoForge `type = "incompatible"` is an
  error and `type = "discouraged"` a warning, with `versionRange` (default:
  every version) and `reason` read. A mod that is not opened is never
  flagged. A Quilt `unless` entry is not checked, and an unreadable range or
  an opened mod with no version is a warning, never a guess. The exit code
  is unchanged, and `--json` carries the new findings in the existing
  `findings` rows. MCP `jdx_resources` too.

## v1.8.8 (2026-12-06)

- `resources --check` checks version ranges (issue #199). A mod could name
  the right dependency id and still fail to load because the opened jar was
  too old or too new, while `--check` reported it clean. Now, when an opened
  jar (or nested jar) declares the dependency's mod id or `provides` it with
  a version, the declared range must accept one of those versions, or it is
  an error:
  `error: dependency 'libmod' needs version ">=2.0 <3" but the opened jars provide version 1.5.0`.
  Fabric `depends` and Quilt `versions` use Fabric predicates (`>=`, `<`,
  `=`, `~`, `^`, `1.20.x`, `*`, space-separated terms, arrays of
  alternatives, Quilt `any`/`all`); Forge and NeoForge `versionRange` on a
  required dependency is a Maven range (`[47,)`, `[1.20.1,1.21)`, `[1.0]`),
  and a `${file.jarVersion}` version is read from the jar's
  `Implementation-Version`. `minecraft`, `java` and the loaders are checked
  only when a jar declaring them is open. A range or version that cannot be
  read (such as snapshot `23w13a`) is a warning that says so, never a guess.
  Nothing is downloaded, the exit code is unchanged, and `--json` carries the
  new findings in the existing `findings` rows. MCP `jdx_resources` too.

- `literals` finds strings that are concatenated with a variable (issue
  #217). javac 9+ compiles `"http://" + host + "/p"` to an `invokedynamic`
  `StringConcatFactory.makeConcatWithConstants` call whose recipe
  (`"http://\u0001/p"`) lives in the bootstrap arguments, not in an `ldc`, so
  `jdx literals 'http://'` used to miss it. Those recipes are now reported as
  `concat` rows with the method and line, like `ldc` rows:
  `concat net.shady.hud.Telemetry#ping()  "http://\u0001/p"  Telemetry.java:8`.
  Each `\u0001` marks where a runtime value goes; a substring query matches
  the text around it, and `--regex` can span it. Constants that javac passes
  separately (`\u0002` slots) are filled in, and a `String` constant that
  could not be inlined gets its own `concat` row. `--json` carries
  `"kind":"concat"`; existing kinds and fields are unchanged.

## v1.8.7 (2026-12-05)

- `callers` and `usages` find calls to inherited members made through a
  subtype (issue #212). NeoForge's `event.setCanceled(true)` compiles to
  `invokevirtual LivingDeathEvent.setCanceled`, while the method is a default
  on `ICancellableEvent`. `jdx callers` and `jdx usages` on
  `ICancellableEvent#setCanceled(boolean)` used to miss that call; now they
  list it. The same goes for superclass methods and fields reached through a
  subclass. You can also ask through the subtype:
  `LivingDeathEvent#setCanceled(boolean)` used to exit 1 even though
  `members` lists it as inherited, and now resolves to the inherited method.
  `usages` matches the way the JVM resolves the call, so a call through a
  subtype that overrides the method is not counted. `callers --exact` still
  matches the named owner only, and `calls` on an inherited member walks the
  declaring type's body.

- `annotated` and `usages --kind annotation` match enum values the way Java
  source writes them (issue #211). `--where priority=HIGHEST` and
  `--where priority=EventPriority.HIGHEST` now match a stored
  `net.neoforged.bus.api.EventPriority.HIGHEST`, as does the
  `'SubscribeEvent(priority=HIGHEST)'` spelling. The value must be whole
  trailing segments of the constant, `$` and `.` are interchangeable for
  nested enum types, and arrays of constants match element by element.
  The fully qualified form still works.

- When `--where` filters out every use of an annotation that is used, the
  exit-1 message now says so: `2 annotated elements carry
  '@net.neoforged.bus.api.SubscribeEvent' but none match --where
  priority=NORMAL (drop --where to list them with their values)`. Before, it
  said "no usages of ... in the workspace", which was wrong. The exit code
  is still 1. An annotation that is not used at all keeps the old message.

## v1.8.6 (2026-12-03)

- `resources --check` checks `quilt.mod.json` as deeply as `fabric.mod.json`
  (issue #200). It now reports a missing `schema_version` or
  `quilt_loader.group`, an invalid `quilt_loader.id`, nested jars listed in
  `quilt_loader.jars` that are not in the jar, and `mixin`, `jars`,
  `depends` or `quilt_loader` of the wrong shape. A `depends` entry written
  as `group:id` is matched by its mod id, so `org.quiltmc:quilt_loader` is no
  longer flagged. Mixin plugins and refmaps in the configs `mixin` names were
  already checked and now have tests. No Quilt-only fields were added.

- Spring Boot fat jars and WARs index the app's own classes by their real
  name (issue #204). Classes under `BOOT-INF/classes/` (or `WEB-INF/classes/`)
  read as `com.acme.App`, not `BOOT-INF.classes.com.acme.App`, so
  `jdx show com.acme.App --jars app.jar` works. The prefix is stripped only
  when the jar has the layout: `BOOT-INF/lib/` or a `Spring-Boot-Classes`
  manifest attribute, or `WEB-INF/lib/`. An ordinary jar with such a folder
  is read as before. Resource paths are listed as stored.

- `resources --check` counts a dependency that lives only inside a nested
  jar-in-jar (issue #201). Fabric `META-INF/jars`, Forge `META-INF/jarjar`,
  Spring Boot `BOOT-INF/lib` and WAR `WEB-INF/lib` are already opened as their
  own roots; `--check` reads their mod ids and `provides` when matching a
  declared dependency, so a library bundled with the mod is not flagged as
  missing. A dependency that is still absent, or whose nested jar could not
  be opened, keeps the warning. `--in` / `--exclude` still filter which
  files are listed, not which ids count.

## v1.8.5 (2026-12-02)

- `resources --check` validates mod metadata (issue #179). `resources --cat`
  prints `fabric.mod.json`, `mods.toml` and the rest as stored, and that does
  not change. The new opt-in `--check` reads `fabric.mod.json`,
  `quilt.mod.json`, `META-INF/mods.toml`, `META-INF/neoforge.mods.toml` and
  mixin configs (plus the configs those files name) and reports malformed JSON
  or TOML with a line, missing required fields, entrypoint, mixin and
  mixin-plugin classes absent from the opened jars, mixin configs absent from
  the jar, and declared dependencies that no jar in `--jars` provides. Each
  finding is an `error` or a `warning`; findings do not change the exit code
  (0 when a metadata file was checked, 1 when none matched, 3 with `--cat`).
  Nothing is downloaded and no class is loaded; version ranges are not checked.
  `--json` carries every finding; `--limit` caps listed files. MCP
  `jdx_resources` takes `check`.
- `implementors` and `hierarchy --down` also list lambdas and method references
  (issue #178). A callback registered as a lambda or a method reference is not a
  named subtype, so a mod that only hooks in that way was missing from the list.
  jdx now reads `invokedynamic` / `LambdaMetafactory` call sites and, when the
  queried interface is the callback's type (or a functional sub-interface, shown
  as `(as pkg.Sub)`), adds a second section after the class rows:
  `lambda in pkg.Hooks#init()  mod.jar` or
  `method reference pkg.Handlers#onTick() in pkg.Wiring#wire()  mod.jar`. The
  class list is unchanged. Several identical rows from one method collapse to
  one row with `x2`. `--json` adds `lambdas` and `lambdaTotal`, only when
  there are any; `--limit` caps the rows, `--in` / `--exclude` filter them.
  The JDK's own lambdas are not listed, and `--direct` keeps only callbacks
  typed as the interface itself. MCP `jdx_implementors` and `jdx_hierarchy` too.

## v1.8.4 (2026-12-02)

- ZIP64 nested jars are read (issue #187). A jar-in-jar library that uses ZIP64
  (more than 65,535 entries, or sizes and offsets past 4 GiB) was skipped; now
  its ZIP64 end record and extra fields are read in memory like any other
  nested jar, never extracted to disk, so its classes, lang files and resources
  show up in `resolve`, `literals`, `resources` and the rest. The entry-count
  and size caps still apply, and a nested jar whose ZIP64 records are damaged
  is skipped with the `NESTED_JAR_SKIPPED` warning (issue #188).
- A skipped nested jar now warns (issue #188). When a jar-in-jar library
  (`META-INF/jars`, `META-INF/jarjar`, `BOOT-INF/lib`, `WEB-INF/lib`) is not a
  readable zip, jdx adds a `NESTED_JAR_SKIPPED`
  warning, `skipped nested jar mod.jar!META-INF/jars/lib.jar: is not a zip`,
  naming the outer jar and the nested path and the reason. Before, the skip was
  silent and the result looked as if the library was never there. The query
  does not fail and the outer jar reads as before. It is a new warning code, so
  `--json` consumers that switch on `warnings[].code` see one more value.
- Spring Boot and WAR nested jars are opened (issue #186). A fat jar's
  `BOOT-INF/lib/<lib>.jar` and a WAR's `WEB-INF/lib/<lib>.jar` are read like
  the Fabric `META-INF/jars` and Forge `META-INF/jarjar` libraries: each nested
  jar is its own root after the outer jar, in memory and never extracted, and
  a hit reads `app.jar!BOOT-INF/lib/lib.jar`. `resolve`, `search`,
  `implementors`, `usages`, `literals`, `resources` and the MCP tools see them;
  narrow with `--in 'BOOT-INF/lib'` or drop them with `--exclude`. The app's
  own `BOOT-INF/classes` are read as before.

## v1.8.3 (2026-12-02)

- Jar-in-jar libraries are opened (issue #176). A jar that bundles its libraries
  as `META-INF/jars/<lib>.jar` (Fabric) or `META-INF/jarjar/<lib>.jar` (Forge,
  NeoForge) now reads each nested jar as its own root, right after the outer
  jar: `resolve`, `search`, `implementors`, `usages`, `literals`, `resources`
  and the rest see its classes, lang files and resources. Every hit names the
  outer jar and the nested path, `mod.jar!META-INF/jars/lib.jar`; nested jars
  may nest again, three levels deep. Nested jars are read in memory and never
  extracted to disk; one that is not a plain zip is skipped, not an error. A
  library bundled by two mods shows once per mod, so duplicate libraries are
  visible. Narrow with `--in 'META-INF/jars'` or, on commands that
  have `--exclude`, drop them with `--exclude 'META-INF/jars'`. Spring Boot `BOOT-INF/lib` is not read. MCP
  tools take the same roots.
- `--jars` on a folder of jars also reads the jars in its subfolders (issue
  #177). `--jars mods` used to skip `mods/client/`, `mods/1.21/` and other
  nested folders, so `literals`, `implementors` and `resolve` searched an
  incomplete pack. A folder with no `.class` file anywhere below it now reads
  every `.jar`/`.zip` at any depth, string sorted; symlinked folders are not
  followed. A class directory reads as before, and `--jars 'mods/*.jar'` still
  reads only the top level. Jars nested inside a jar are issue #176 (below).
- `jdx literals` reads pre-1.13 Minecraft `.lang` files (issue #181). Keys and
  text in `assets/<namespace>/lang/*.lang` (`key=value` lines, as 1.12.2 mods
  ship them) now match like JSON lang files, reported as
  `lang assets/<ns>/lang/en_US.lang#item.<ns>.ruby.name` plus the text. Blank
  lines, `#` comments and lines without `=` are skipped; an unreadable file is
  skipped, never an error. MCP `jdx_literals` too.

## v1.8.2 (2026-11-30)

- `jdx resources` takes a glob (issue #166). A pattern with `*` or `?` was
  matched as a substring, so `jdx resources '*.mixins.json'` found nothing.
  Now `*` and `?` stay inside one path segment, `**` crosses `/`, and a glob
  without `/` also matches the file name: `'*.mixins.json'` lists every mixin
  config in a mods folder, and `--cat` takes a glob that matches one path.
  Patterns without `*` or `?` are still substrings. MCP `jdx_resources` too.
- A missing `net.minecraft` or `com.mojang` class says where it lives (issue
  #170). `show`, `members`, `body`, `hierarchy`, `resolve` and the other type
  lookups add a `hint:` line under `not found`: Minecraft classes are in the
  game jar, not in mods, so add the Loom-mapped jar with `--jars`; jdx does not
  remap. The hint is the `detail` of the not-found error, in text and JSON.
- `jdx literals` reads Minecraft lang files (issue #172). Keys and text in
  `assets/<namespace>/lang/*.json` now match, reported as
  `lang assets/<ns>/lang/en_us.json#item.<ns>.ruby` plus the text, so
  `jdx literals 'Ruby Gem' --jars mods` names the mod and the translation key
  behind an in-game name. Non-string values are skipped; a malformed file is
  skipped, never an error. MCP `jdx_literals` too.
- The website has a guide for finding which mod adds an item, block or
  translation key, `/docs/minecraft-translation-keys/`: search an in-game
  name or a key with `literals`, explain a raw key shown in game, and read a
  mod's lang file with `resources`.
- `--jars` takes a pasted classpath string (issue #168): `a.jar:b.jar`
  (`a.jar;b.jar` on Windows), as Gradle, `mvn dependency:build-classpath` or
  a launcher's `-cp` prints it. Before, it exited 5 with `no such artifact`.
  The value is split only when it names no file itself and every part exists,
  so a typo still reads as `no such artifact`. Parts keep their order.
- `--jars` on a folder of jars reads the jars inside it (issue #164). Before,
  `--jars mods` opened a Minecraft `mods/` folder as a class directory and
  every query answered `not found`. A folder that holds `.jar`/`.zip` files
  directly inside and no `.class` file below it now reads as those jars, the
  same as `--jars 'mods/*.jar'`. Jars in subfolders are not opened. A class
  directory reads as before.

## v1.8.1 (2026-11-30)

- `jdx resolve` lists a class it cannot parse instead of saying `not found`
  and suggesting the same name (issue #161). The row shows `class` and the
  jar, and the read warning (`CORRUPT_CLASS` or `UNSUPPORTED_CLASS_VERSION`)
  says why. Exit 0, like `search` and `ls`.
- jdx reads class files newer than the JDK it runs on (issue #158). A Java 25
  mod jar, such as current Fabric API modules for Minecraft 26.x, now answers
  `members`, `signature`, `hierarchy`, `usages` and `literals` on JDK 21.
  Nothing is loaded, so only the bundled ASM limits the version (up to Java
  27). `UNSUPPORTED_CLASS_VERSION` now means ASM cannot parse that class file.
  `--engine javap` still uses the running JDK's `javap`.
- The website has a modpack guide, `/docs/minecraft-modpack/`: which mod logs
  a message, ships a duplicate class, mixes into a class, or implements an
  interface. Nested jar-in-jar libraries are not opened, and jdx does not
  remap.

## v1.8.0 (2026-11-26)

- The website has a blog. `/blog/` lists posts newest first. Each post is its own
  page, with a title, date, description, canonical URL, Open Graph tags, and
  BlogPosting JSON-LD. Posts are in `sitemap.xml`, and `/blog/feed.xml` is an
  Atom feed. Posts are Markdown files in `docs/blog/`.
- `jdx bench` still omits the `usages` row unless `--include-usages` is set
  (issue #11). The opt-in row times the current live scan and is labelled
  `no indexed path yet (live scan)` in text and JSON. Default output is
  unchanged. Rows still print `ok`/`OVER` and success still exits 0. The
  scale fixture is `minecraft-client.jar` under `~/.gradle/caches/fabric-loom/`;
  gson is the everyday fixture.
- The v1 daemon, HTTP and MCP wire stays read-only (issue #19). `doctor` is
  refused with exit 6. The daemon says to run the same query without the
  daemon and names `jdx doctor`. HTTP and MCP say to run `jdx doctor` in a
  shell. HTTP maps that exit to status 500. `ws` and `cache` stay off the
  wire. `jdx doctor` and `jdx batch` still answer `doctor` in-process.
- `jdx <command> --release N` (alias `--multi-release`) selects which
  multi-release jar variant answers a query, including `jdx diff`. The default
  is unchanged: the running JDK feature, and `MULTI_RELEASE_VARIANT` when a
  versioned class wins, with the same warning sentence as before. A versioned
  answer names that release on its `source:` line and as `"release"` in JSON.
  A base entry omits the field. `8` serves base entries only. A value below 8
  is a usage error. An explicit value stays in-process. The warm daemon, MCP
  and HTTP keep the running-JDK selection. Resources, services and the manifest
  still list versioned copies as stored.
- `jdx body --kotlin-mode psi|lexer|auto` can read a `.kt` member without the
  compiler sidecar. `psi` (the default) is unchanged: the sidecar, then a
  labelled decompilation. `lexer` brace-matches common `fun` / `val` / `class`
  shapes offline and labels the slice `lexer`
  (`source: lexer scan of … ⚠ brace-matched, not PSI`), distinct from sources
  and from Vineflower/`javap`. `auto` uses the sidecar when that parse succeeds
  and the lexer otherwise. A scan that cannot match braces, strings, or
  comments degrades to the same reconstruction ladder. `SOURCES_VERSION_MISMATCH`
  still warns. `jdx source` and `jdx doc` still use the sidecar. The lexer
  does not download anything; `jdx kotlin install` stays opt-in.
- Website cards keep long text inside the grid, and cards in a row share a
  top edge (issues #133, #132). Command labels break after each `|`. Cards,
  prose, nav, and code use `overflow-wrap` and `min-width: 0`. A card link
  stretches with its grid row. Column tracks use `minmax(min(100%, …), 1fr)`.
- Classpath MCP tools accept `jars`, `coord`, and `discover` with no stored
  workspace (issue #20). A named workspace that exists still wins. A missing
  name and no other roots is still exit 4 and names `jdx ws`. `jars` and
  `coord` are a comma-separated string or a JSON array. `jdx mcp --discover`
  turns project auto-discovery on for the session; a per-call `discover`
  overrides it. Discovery walks up from the server's working directory and
  never runs Gradle or Maven. Coordinates come from local caches only. An
  uncached coordinate is exit 5 and names a cold CLI `--fetch`. MCP does not
  download. `diff`, `version`, `doctor`, and `health` do not take these
  arguments. The unix daemon and HTTP API are unchanged.
- The site build retries a transient fixture download four times (2s, then 5s,
  then 10s). A checksum mismatch is not retried. The Pages workflow caches
  `sandbox/cache/jdx/m2`, keyed on the coordinates the examples download.
- jdx packs an MCP Bundle for the official registry. `mcpb/manifest.json`
  launches `bin/jdx mcp` over stdio (`bin/jdx.bat mcp` on Windows) and requires
  Java 21+ on `PATH` or in `JAVA_HOME`. `server.json` is the registry template
  (`io.github.MohammadMD1383/jdx`); the `fileSha256` in git is a placeholder.
  The Linux release leg uploads `jdx-mcp-<version>.mcpb`, its `.sha256`, and a
  stamped `jdx-mcp-<version>.server.json`. It does not call `mcp-publisher`.
  Runtime behaviour of `jdx` is unchanged.
- MCP tool descriptions say what each of the 27 tools returns and which sibling
  to use instead. Every input property has a description, plus `enum`,
  `default`, and `examples` where the dispatch has them. Every tool is
  annotated read-only, not destructive, idempotent, and `openWorldHint: false`.
  Root `glama.json` names the maintainer. Tool names, parameters, and dispatch
  are unchanged. `jdx doctor` is still refused over MCP (exit 6).
- Site guides added since v1.7.0: Minecraft mod jars (#134), read or decompile
  a jar from the terminal (#136), a Java MCP server, a javap alternative, and
  smaller agent context (#137), which jar contains a class (#139), Minecraft
  mixin targets (#140), diffing Minecraft and mod versions (#142), Javadoc
  from a jar (#143), the Kotlin API of a compiled jar (#144), in-content links
  to pages Search Console had not discovered (#145), sharper titles and FAQs
  on the find-class and Minecraft-mod pages (#146), a JD-GUI alternative
  (#147), and Maven or Gradle dependency source (#148). The README links the
  Glama MCP server score badge (#141).

# AGENTS.md — `index/`

Bytecode reading, artifacts, store, workspaces, and `JdxService` — **all query
behaviour lives here** (adapters call in, never the reverse). `explicitApi()` is on.

## Key files

- `service/JdxService` — every command's implementation; `service/RpcDispatch` —
  wire-command dispatch (same package, keeps the service file untouched).
  `BodyOptions.kotlinMode` (`--kotlin-mode`, issue #16) is the only query that
  can open the `.kt` lexer; `source` and `doc` stay on PSI. Absent or `psi`
  on the wire is the old sidecar ladder.
  `JdxService.diff(old, new, options)` is the one query that takes **no `RootsSpec`**: a
  diff names its own two artifacts, so `daemonRoots` short-circuits to `Ready` for
  `RpcCommand.DIFF` and the dispatch ignores the roots it is handed.
  `ExplicitRoots` (issue #20) is the MCP-only overlay: `jars` / `coord` merge in
  front of a stored workspace, and `discover` fills in only when that workspace
  is missing and the caller set `allowMissingWorkspace`. Empty `ExplicitRoots`
  — what the unix daemon and HTTP server pass — is the old workspace-only
  resolution. `allowFetch` stays false on every daemon root (issue #18).
  `ProjectDiscovery.discoverQueryRoots` is the shared auto-discovery step
  (CLI `ReadCommandSupport.discoverProject` delegates here).
- `diff/ArtifactSnapshots` — artifact → `ApiSnapshot`: sorted `classEntryPaths()`,
  `AsmClassReader` per class, and every `UnsupportedVersion`/`Corrupt` skipped with its
  warning rather than failing the artifact. Structure only — a diff never pairs sources
  and never decompiles.
- `asm/AsmClassReader` — `ClassReader` with `SKIP_FRAMES` (never `SKIP_DEBUG`:
  parameter names live there). Rejects class files newer than the *running* JDK.
-   `artifact/` — `ArtifactLoader` (jars, dirs, `jrt:/`),   `ZipSafety` (traversal +
  zip-bomb caps), `SourcesPairing` (5 pairing rules), `MultiRelease` (resolve for
  the running JDK or `--release N`, warn `MULTI_RELEASE_VARIANT` when a versioned
  class wins; provenance names that release, base entries omit it so default
  text stays identical),   `ServiceEntries` (issue #25: base `META-INF/services` paths
  + ServiceLoader file grammar), `ResourceEntries` (issue #25: non-class
  resource path predicate; versioned `META-INF/versions/` listed as stored),
  content-hash artifact identity. Dedup identical resolved roots before querying
  (same file via glob + explicit path must not double-scan).
  `ArtifactRoot.serviceEntryPaths` / `openResource` list and read those SPI
  files (class-scan deliberately drops bare `META-INF/`).
  `ArtifactRoot.resourceEntryPaths` lists every non-`.class` entry;
  `ResourceEntries.decodeText` / `isBinary` back `resources --cat` (UTF-8
  only; NUL / malformed → binary refusal, never dump bytes).
  `ManifestEntries.parseEntryAttributes` covers per-entry JarEntry sections
  for `jdx manifest --entries`.
  `ArtifactRoot.moduleInfoPaths` / `openModuleInfo` list and read
  `module-info.class` (jar/dir root + every `jrt:/` module; multi-release
  selection for jars). `asm/ModuleInfoReader` parses the Module attribute.
- `refs/ReferenceExtractor` — bytecode → reference edges (`call`/`read`/`write`/
  `ref`/`new`/`throw`/`annotation`); reads `LineNumberTable` + `SourceFile`
  (issue #8) and keeps the first line per logical edge (dedup identity excludes
  line/file). Stripped classes (`-g:none`) yield `line == null` — degrade, don't
  fail. `usages --context N` (issue #10) slices paired sources / `--src` files
  around that line (cap [MAX_SAMPLE_SNIPPET_LINES]); missing sources stay
  location-only.   `refs/LiteralExtractor` — string `LDC` loads + `String` field
  `ConstantValue`s for `jdx literals` (issue #86), plus `concat` rows for
  `StringConcatFactory.makeConcatWithConstants` recipes (issue #217; `\u0001`
  kept, plain `\u0002` constants inlined); never throws; empty values
  skipped; first-wins dedup per `(member, kind, value)`.
  `flow/FlowAnalyzer` (issue #288, slice of #28) — dataflow-lite for `jdx flow`:
  ASM `Analyzer` + a `SourceInterpreter` whose parameter/handler values carry one
  reused marker each (a fresh marker per visit never reaches a fixpoint). Traces
  each `athrow` / value `return` operand back through locals, `dup`/`dup_x1`
  and `checkcast` to its producer; memoised, depth- and step-bounded, cycles read
  `unknown`; analyser failures become a `CORRUPT_CLASS` warning, never a throw.
  `refs/EdgeCache` (issue #225, #249, #251, indexed v2 #269) — opt-in
  (`JDX_INDEX_CACHE=1`) per-artifact file of `ReferenceExtractor` output under
  `<cache-dir>/index/edges/`; keyed by jar real path + MR feature, nested jar chain +
  content stamp, class dir real path + listing hash, or `java.home` + runtime version
  for `jrt:/`; invalidated by size/mtime + format (`FORMAT_VERSION = 2`) + a hash of
  every class that decides edges or stored warnings (`stampedClassNames`: extractor,
  `AsmClassReader`, name/descriptor parsers, Kotlin and Scala kind readers, ASM's `ClassReader` — add new ones there), CRC32 + section-directory checked before use, with
  decode-before-visit validation so any cache failure falls back to the live scan.
  Format v2 stores a random-access UTF-8 string pool, a sorted `toOwner` target index
  pointing into target-grouped edge buckets, a sorted `throws`/annotation metadata
  target index, and cached metadata warnings (`UNNAMEABLE_CLASS`/`CORRUPT_CLASS`/
  `UNSUPPORTED_CLASS_VERSION`). `usages` and `samples` query `EdgeCache.lookupTargets`
  (member `usages` widens `targetOwners` via `SupertypeCache` for #212 inherited
  call sites; `hierarchy` pre-filters with the same `.supers` table, which holds one
  `ClassRow` per class: supertypes, kind, lambda interfaces — #356, so `hierarchy` reads only classes with
  a matching lambda and `search` takes kinds from it instead of parsing every match; it
  builds the table only when a quarter of a root matches). A `null` supertype list means
  "cannot be loaded", not just "bad header": both keep such classes, and those below
  them, because the live scan warns about them — #355); hits arrive in class entry order
  with warnings interleaved, since visiting an edge may itself warn. An entry path is not always the
  class's name: `calls` finds bodies by `fromClass` (`entriesNotNamedByPath`).
  `callers`/`calls` query `CallEdgeIndex` backed by `EdgeCache.openOrBuild`
  (`edgeCacheOverride` is the test seam). `JrtArtifact` caches the running JVM's
  immutable `jrt:/modules` class listing once per process.
  `refs/PropertiesLiteralExtractor` — `.properties` key/value pairs for the
  same command (UTF-8 then ISO-8859-1; binary skipped; `prop path#key` hits).
- `store/` — `IndexStore` interface + `sqlite/SqliteIndexStore` (WAL, single global
  `<cache-dir>/index/v1.db`, artifact-scoped rows). No SQL outside the impl package.
- `workspace/` — TOML workspaces, classpath-order shadowing, `DUPLICATE_FQN`,
  `ProjectDiscovery` (walk up for build files; **never run Gradle/Maven**;
  nesting checks use `Path.startsWith`, never a `"$candidate/"` prefix),
  `WorkspaceResolver` (explicit `--jars` merge in front of stored roots; the
  discovery fallback warning is dropped beside `--jars`/`--coord`, issue #337).
  `LoomDiscovery` (issue #336): `gradle.properties` interpolation of script
  coordinates (so `gradle.properties` is in the cache fingerprint) and the
  Loom-built Minecraft jar, looked up live per query — never cached, since
  `./gradlew build` creates it without touching a build file.
  `--jars` expansion (`JdxService.expandJarSpec`): `~`/`~\` home, slash-normalised
  glob roots (drive/UNC-safe), case-insensitive `.jar`/`.zip`, `toRealPath`
  dedupe, symlink-loop-safe walk; the `active-workspace` file is LF-pinned.
- `maven/` — `MavenResolver` (local caches first) + `MavenFetch` (opt-in `--fetch`,
  checksum-verified into `<cache-dir>/m2/`); `--repo` mirrors tried before Central.
  A checksum mismatch is reported as `checksum rejected` with no "network unreachable"
  clause, so a caller can skip retrying it. Network and missing-artifact failures keep
  the combined "network unreachable, artifact missing, or checksum rejected" sentence.
- `diff/ArtifactSnapshots` — one opened root → `ApiSnapshot` + that root's warnings,
  for `jdx diff` (issue #23). Bytecode only (no `SourcesPairing`, no decompiler) and
  degrade-don't-fail: an unparseable or too-new class is skipped with its warning and
  the rest of the jar still diffs. Warnings come back code-then-subject sorted.
- `kotlin/` — `KotlinMetadata` (never-throws `@Metadata` decode), `KotlinMembers`
  (suspend/`@JvmName`/`internal` repair, property folding, default-arg `= ...`,
  nullability on params/returns via `KmType.isNullable` — issue #13; sparse views,
  boxed nullable primitives), `KotlinSidecarFetch` (7-artifact table, SHA-1,
  skip-present/resume).
- `scala/` (issue #30) — the Scala view. `PickleUnit` (Scala 2) and `TastyUnit` (Scala 3)
  are hand-written readers that both produce `ScalaModel`; `ScalaMembers` ties declarations to
  JVM methods; `ScalaInheritance` + `ScalaSubstitution` (issue #352) restate inherited and
  mixed-in members in the target's terms, for `members`/`outline`/`signature`;
  `ScalaTypeText` prints. `ScalaViews` is the never-throws edge: inside,
  `ScalaFormatException` means corrupt (whole class → JVM view + `SCALA_SIGNATURE_UNREADABLE`),
  `ScalaUnsupportedException` means one member keeps its JVM line. Rules: neither format holds
  JVM descriptors, so a pair is made only when it is the only possible one both ways; anything
  outside the file (alias, value class) is `POSSIBLE`, never `MATCH`; all recursion spends
  `ScalaBudget`. `AsmClassReader.read` decodes only when given `ScalaSiblings`, which
  `JdxService.Workspace(languageViews = true)` passes for `show`/`members`/`outline`/`signature`/
  `body`. Graph queries and whole-artifact scans never do: they load a different set of classes
  with the edge cache warm, so a signature warning there would break its byte-identity rule; `isScala` and the `object`
  kind come from the class file alone. `ScalaSources` (issue #351)
  finds Scala 3 bodies and docs by the positions and comments in the `.tasty` file, and only
  when every line length matches the `.scala` file. For
  Scala 2, `ScalaScanLookup` picks from what `sources`' `scanScala` found: one candidate or none.
  Same-arity overloads are told apart only by scalac's line for the start of the method, and a
  slice without that line is rejected. A new
  Scala release: bump `scala3` in the catalog,
  diff `TastyFormat.scala` for new tags, then raise `MAX_MINOR_VERSION`.
- `groovy/GroovyMembers` (issue #30) — the Groovy view, from groovyc's markers only:
  `@Internal` plumbing hides, `@Generated` getters/setters fold, generated overloads become
  `= ...`, and a trait's `@Implemented` methods lose the class file's false `abstract`. It
  never guesses: overloads fold only when one choice of defaults explains them all.
- `usages/SourceUsages` — textual whole-word mentions (`ref` kind, file:line).
- `mappings/MappingService` — `jdx mappings` (issue #230): reads one mapping
  file (UTF-8, `Files.isRegularFile`), parses it with core `MappingReader`, runs
  `MappingLookup`. Exit 3 usage / 5 unreadable or unrecognised. On the wire as
  `mappings` (issue #227): `RpcDispatch` reads the `mappings`/`from`/`to`/`limit`
  params into `ServiceOutcome.Mappings`, and `daemonRoots` short-circuits it like
  `diff` (no workspace needed); goldens in `src/test/resources/golden/mappings/` over
  the small hand-written files in `src/test/resources/mappings/`.
- `cache/CacheService` — `info`/`gc`/`clear`; JDK rows kept while any workspace
  includes the JDK; orphan daemon `.log`s swept when no daemon answers.
  `cache/PlatformMigration` — one-shot legacy dot-dir → per-OS move (never merge).

## Rules

- **The JDK's version is `HostJdk.version()`, never `Runtime.version()`** (issue #31): in the
  native binary the two differ, and multi-release picks, cache keys and `since` must follow
  the JDK being read.
- Bytecode-authoritative: overload ambiguity is decided from bytecode *before*
  sources/decompilers run. Member matching is overload-blind unless the ref carries
  params. `callers` is override-aware by default (issue #6: subtypes + declaring
  supertypes, param-key match so covariant bridges join); `--exact` restores
  invoke-owner matching. `calls` stays bytecode-exact (the invoke names one owner).
  `usages --kind annotation` reads `ClassInfo` annotation metadata (not reference
  edges); `--where key=value` (issue #26) filters by the structured
  `AnnotationValue` AST when present (else rendered values; AND; quote-tolerant
  for strings; dotted nested paths; `{…}` arrays as multisets) and requires
  `--kind annotation`. Omitted bytecode elements are filled from the annotation
  type's `AnnotationDefault`s for matching only (`renderUse` stays explicit).
  Annotation-use spelling (`@Type(k=v)` / `Type(k=v)`) peels into the type ref +
  where clauses (AND-merged with `--where`; leading `@` without `--kind
  annotation` is exit 3). Matching rows carry `UsageHit.annotation`
  (`@Fqn(k=v,…)` with sorted keys, including nested). `annotated` (issue #26
  dedicated command) is thin over that path: always annotation kind, plus recipe
  aliases (`deprecated`/`forRemoval`/`test`/`bean`) via `resolveAnnotatedQuery`
  before peel/resolve. Nested ASM renders also sort keys (parity with `renderUse`).
  `literals` (issue #86) is live-roots-first like the graph queries: scans `LDC`
  string loads + `String` field `ConstantValue`s + concat recipes and `.properties` resource
  keys/values (`prop` kind; match on key or value). `services` (issue #25) is live-roots-first over base
  `META-INF/services/<iface>` files (jar + class dir; `jrt:/` empty today);
  versioned copies under `META-INF/versions/` are out of that slice. `modules`
  (issue #25 module-info) is live-roots-first over `module-info.class` (jar /
  class dir / every `jrt:/` module). `manifest` (issue #25) is live-roots-first
  over base `META-INF/MANIFEST.MF` (jar + class dir; `jrt:/` empty): main
  attributes by default, per-entry (JarEntry) attributes with `--entries`;
  versioned copies under `META-INF/versions/` are ignored.   `resources`
  (issue #25) is live-roots-first over every non-`.class` entry (jar + class
  dir; `jrt:/` empty), including versioned `META-INF/versions/` paths as
  stored; `--cat` opens the unique match (exit 2 when ambiguous; binary
  payloads report size only).
- `search --kind all` (default) covers types + packages + modules only; `method`/
  `field` are opt-in (slow path parses every in-scope class). A default-kind miss
  carries `SEARCH_MEMBERS_OPT_IN_HINT` as `ErrorResult.detail` (issue #86) — do not
  widen `ALL` to include members without revisiting that tip and the perf story.
- Kotlin views ride `ClassInfo` with defaults (no `ktmeta` blob writes). `CLASS` uses
  `KmClass`; file facades and multi-file parts use `KmPackage`; multi-file facade
  umbrellas merge each part's `KmPackage` when a part-byte resolver is open (issue #12).
  Corrupt/missing package metadata still degrades to the JVM projection. `core`
  carriers must not leak mutable `KmClass`/`KmPackage` equality into pinned shapes
  (compare contents, never carriers). `KotlinPropertyView.constructorDeclared`
  marks primary-constructor properties so sources-mismatch pairs them through `<init>`
  and still warns on body-declared property removal (issue #14).
  `AnnotationInfo.elements` (issue #26 `AnnotationValue` AST) is the same shape of
  ephemeral carrier: ASM fills it for live-root annotation matching; the SQLite
  `annot` table stores only the rendered `values` map. Store round-trip tests drop
  both via `forStoreCompare`.
- `doctor` is refused over the daemon, HTTP and MCP wires (exit 6, issue #19;
  run `jdx doctor` in-process — HTTP status for that exit is 500). The daemon never fetches
  (issue #18 — warm exit 5 for an absent stored `--coord` names cold `--fetch`
  priming / `--jars`, not the cold "Re-run with --fetch" wording).
- `diff` is the one command with **no classpath**: it names its own two artifacts, so
  it takes no `RootsSpec`, never consults the JDK, and `JdxService.daemonRoots(…,
  command = RpcCommand.DIFF)` short-circuits to an empty `RootsSpec` (otherwise the
  three daemon adapters would exit 4 for a diff that needs no workspace). Its hosts
  are `<cache>/m2`, the Gradle files cache, `~/.m2`, and — only with `--fetch` — the
  `--repo` mirrors. One side resolves to exactly one artifact; two is exit 3, because a
  diff has no root to hold a set.

## Gotchas (distilled)

- Decode `@Metadata` via the `Metadata(...)` helper + `readLenient` — the
  `KotlinClassHeader` constructor does not compile under `-Werror`. Never-throw
  metadata/ASM code must distrust every accessor (`lateinit` classifier,
  `Type.getArgumentTypes`/`getClassName` throw on hostile input incl.
  `AssertionError`); check hostile descriptors textually.
- `KmProperty.isVar` is unset on hand-built containers — infer `var` as
  `isVar || setter != null`. Split `$`-nested supertypes at the model edge
  (`GenericRef.toTypeName`), never in the signature parser (byte-faithful fixed point).
- Sample corpus classes through `ArtifactLoader`, never raw zip entries
  (multi-release `module-info` isn't addressable). `ZipFile` reads don't verify CRCs —
  corrupt framing (zeroed zlib header), not entry bytes, to pin read-failure branches.
- The class-file version limit is ASM's, never the running JDK's (issue #158): nothing is
  loaded, so a Java 25 jar indexes on JDK 21. `UNSUPPORTED_CLASS_VERSION` means ASM itself
  rejected the major. Multi-release *variant selection* still follows the running JDK.
- `diff`'s `--repo` ordering is spelled twice: `JdxService.diffRepoBaseUrls` here and
  `ReadCommandSupport.buildRepoBaseUrls` in `cli`, because `cli` sits *above* `index` and
  cannot be called from it. If that helper ever moves down, delete this copy — do not add
  a third. `ArtifactSpec` also has no repository-injection seam (unlike `RootsSpec`'s
  `mavenResolve`), so a *resolvable* coordinate side cannot be tested hermetically yet:
  only the malformed (exit 3) and unresolvable (exit 5) branches are.
- Text⊆JSON checks must compare `JsonEscape.quote(entity)` minus quotes — result
  payloads legitimately contain envelope field names. Calibrate pairing rules against
  a scratch dump of the real fixture (dump first, rule second).
- `ArtifactTestJars` is **not** a resolver: `binaryJar` delegates to
  `dev.jdx.testsupport.fixtures.FixtureJars` (#66 collapsed the copy it used to hold).
  The `craftJar` / `manifestBytes` hostile-jar builders stay here because they are this
  module's fault-injection tools, not shared support.
- Differential `javap` spawns go through `differential.Javap` (issue #81): every call has
  an 8 s wall-clock budget (`-Djdx.javap.oracleTimeoutMs`), and `TimedOut` must become a
  test failure — never a soft skip. PIT threads for this module are capped at 4 by the
  root build (`-PpitestThreads` to override); do not reintroduce a private `threads.set`.
- Uppercase package segments (JNA `…win32.COM.…`, issue #1 soak): `$`-form refs parse as
  binary names in `core`; dot-only top-level refs still mis-nest under the D-025
  heuristic, and `matchCandidates` recovers by moving leading nested segments back into
  the package against the workspace, also when the package has no lowercase start at all
  (`_COROUTINE.X`, issue #372). Several recovered binaries stay ambiguous (exit 2).

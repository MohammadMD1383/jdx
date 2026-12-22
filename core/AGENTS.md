# AGENTS.md — `core/`

Pure domain module: model, symbol refs, resolution, rendering, RPC codec.
**No IO, no project-local or third-party runtime dependencies** (JSON is hand-rolled
via `JsonEscape` — reuse it, never a second escaper). `explicitApi()` is on.

## Key files

- `model/` — `ClassInfo` (+ Kotlin views), `MemberInfo`, `TypeName`,
  `GenericSignature`, `JvmDescriptor`, `SymbolRef`, `Reference` (edge kinds),
  `Warning` (codes), `Provenance` (`Origin.LEXER` is the brace-matched `.kt`
  body from `--kotlin-mode`, lower confidence than `SOURCES`), `KotlinView`.
- `diff/` — the public-API diff engine (issue #23): `ApiSnapshot` (what a diff
  compares: kind, visibility, supertypes, members keyed by name + erased parameter
  list), `CompatRule` (~50 named rules, each with a fixed severity — the enum name
  **is** the rule id an agent filters on), `DiffFinding`/`ApiDiff`/`DiffCounts`,
  `DiffGate`/`FailOn`/`SeverityFilter`, and `ApiDiffer` (pure, no IO). `core/diff`
  deliberately keeps JVM projection even for Kotlin: the getter whose access changed
  is exactly what a mixin cares about, so folding (T-078) would hide the change.
- `ref/` — `SymbolRefParser` (generous input) + `SymbolRefPrinter` (canonical output).
- `resolve/MemberResolver` — inheritance + generic substitution; the highest-value
  algorithm here, heavily commented, no cleverness.
- `render/` — text + JSON over one result model (`Listing`, `Signatures`, `Body`,
  `Source`, `Doc`, `Usages` (optional `UsageHit.annotation` for `--kind annotation`
  rows, issue #26), `Hierarchy`, `Calls`, `Samples`, `Literals`,
  `Services`, `Modules`, `Manifests`, `Flow` (`jdx flow`, issue #288), `Resources` (listing + `--cat`
  `ResourceContent`), `Diff`,
  `Envelope`, `Errors`, `TokenBudget`, `Ansi`, `WarningLines`). Renderers still embed
  `warning …` lines in `renderText` for unit/golden completeness; adapters peel them
  to stderr via `WarningLines` (issue #86). `--json` must carry every entity text
  shows, plus the full uncapped `warnings` array.
- `model/AnnotationMatch` + `AnnotationValue` — `--where key=value` parse +
  `AnnotationInfo.renderUse` / `matchesWhere` + `peelAnnotationUseQuery` for
  `@Type(k=v)` spelling (issue #26; quote-tolerant string compare, sorted
  element names, depth-aware element split, dotted nested paths,
  order-insensitive `{…}` array multisets) + `ANNOTATION_RECIPES` /
  `resolveAnnotatedQuery` for the dedicated `annotated` command
  (`deprecated`/`forRemoval`/`test`/`bean` aliases). Structured
  `AnnotationValue` AST (`Scalar`/`Nested`/`Arr`) lives on
  `AnnotationInfo.elements` (ASM fills it for live reads; the SQLite store
  persists only the rendered `values` map — same ephemeral shape as Kotlin
  views; matching falls back to `values` when `elements` is empty).
  `matchesWhere(…, defaults)` merges annotation-element defaults for omitted
  bytecode values; `ClassInfo.annotationElementDefaults()` reads them;
  `renderUse` never invents defaults into the printed use.
- `mappings/` — mapping files (issue #230, part 1 of #227): `MappingReader`
  (Tiny v2 / Tiny v1 / ProGuard text → `MappingTable`; bad lines are
  `MAPPING_LINE_SKIPPED` warnings, never a throw; empty names stay `null`),
  `TinyV2Writer` (`parse(write(t)) == t` pinned by a property test),
  `MappingLookup` + `MappingListing` (the `jdx mappings` query and its text/JSON).
  Internal names (`a/b/C$D`) inside, canonical dotted refs on output.
- `rpc/RpcProtocol` — v1 wire: NDJSON requests, deterministic key order, responses
  **are** the `--json` envelope (no second shape). `decode` never throws.
  Read-only (issue #19): `ws`/`cache` are not commands; `doctor` is named and
  the serving adapters refuse it (exit 6). The CLI and `batch` answer it.
- `paths/JdxPaths` — per-OS cache/config/runtime dirs (D-044; table in
  `docs/PROPOSAL.md` §17.1). Pure path math over explicit `home`/`os`/`env`
  inputs — the single `os.name` branch; production callers pass `System` values.
  `userHome(env, userHomeProperty)` resolves the agent-config / OS-default-home
  base as `JDX_SETUP_HOME` > `$HOME` > `$USERPROFILE` > `user.home` (issue #85:
  OpenJDK on Linux ignores `$HOME` for `user.home`).
- Test generators live in `src/test/.../gen/` — reuse across families.
- `src/test/.../fixtures/Fixtures.kt` is core's **own** copy of the corpus resolver
  (its test source set must not depend on a project) and must mirror
  `dev.jdx.testsupport.fixtures.FixtureJars` exactly, probes included (#66).
  `FixtureCorpusTest` gates on `Fixtures.binaryCorpusAvailable()` /
  `sourcesCorpusAvailable()` rather than resolving optimistically — this module's ≥ 80 %
  mutation gate aborts in the pre-scan if the suite is red, which is a *missing score*,
  not a failed one.

## Grammar rules (`SymbolRefParser`, pinned by property tests)

- `$` always separates nesting and selects **binary-name rules** (last `.` before the
  first `$` splits package from top-level class — same as `typeNameFromBinaryName` /
  `SymbolRefPrinter`). Dot-only input keeps the lowercase-initial package heuristic so
  `Map.Entry` normalises to `Map$Entry`. `parse(print(ref)) == ref` is a pinned
  property for `$`-joined nesting, including uppercase package segments (`…win32.COM.…`).
  Dot-only top-level types under an uppercase package still need workspace recovery in
  `index` (`JdxService.matchCandidates`, issue #1).
- `.` is a member separator only with a param list or `<init>`/`<clinit>`; fields need
  `#` or `::`. `MemberSymbolRef.parameterTypes`: `null` = all overloads, `[]` = zero
  params (`Gson#toString()` ≠ `Gson#toString`).
- `(...)` means parameters unspecified. Any `*` in a member-less ref is a package glob.
- Three Scala shapes keep a `$` inside a segment (issues #30, #354, `model/ScalaNames`,
  `splitNestingSegments`): the trailing `$` of an object class (`Foo$`), a leading operator
  name (`$colon$colon`), and the `$` of an object before `anon`/`anonfun`/an operator word
  (`Foo$$anon$1`). Any other empty segment (Kotlin `$$inlined$`, JFR) is still unnameable. `$` is legal
  in a *member* name. An all-operator member name (`List#::`) parses to its encoded spelling.
- Kotlin nullability markers (`String?`, `int[]?`) are accepted on paste and stripped
  (issue #13); canonical print never emits `?`. Signature *display* text may still
  show `?` via `KotlinMethodView.displayReturn` / `displayParameters`.

## Scala views (issue #30)

Scala rides the Kotlin carriers (`kotlinMethodViews`, `kotlinProperties`, the hidden sets):
a class is never both, and every fold/hide/alias rule is the same. What tells them apart is
`KotlinMethodView.declaration` / `KotlinPropertyView.declaration`: the finished Scala text,
printed as it is. A view with a `declaration` never changes the canonical ref (`refName`), and
a Scala property's ref is its accessor's, `Type#name()`.

## Gotchas (distilled)

- `GenericSignature.parseClass` for class-file contexts — a lone-superclass signature
  parses as a field under the lenient entry, silently dropping generics (JVMS §4.7.9.1).
  Any `as?` nullable on well-formed input is a silent-drop bug; pin the shape.
- Sorted views must never be positionally zipped with their source — pair in source
  order, then sort the pairs.
- Mutation gate ≥ 80%: redundant validation reads as thoroughness but measures as a
  gap — one authoritative check per input (a second identical guard is unkillable).
- PIT boundary mutator on `c in "chars"` drops the set's *first* char — test it.
- kotest 6 generators build eagerly: recursive `Arb` families must bottom out at
  construction; no single-arity `Arb.bind(x)` (use `x.map`); empty case is
  `Arb.of(listOf(emptyList()))`. No `:` in backtick test names.
- Diff gotchas: a member's identity is name + **erased** parameter list (so a
  covariant return is one finding, not remove+add), and pairing happens in two passes
  (shape, then Kotlin name) where **an ambiguous bucket is never paired** — with two
  removals of one shape, guessing which addition replaced which is worse than reporting
  both. A removal stays `MEMBER_REMOVED` (BREAKING) when the supertype walk hits a type
  the artifact does not hold, and the detail names that type: never downgrade a breaking
  change on a maybe. `isPossiblyChecked` matches the two unchecked roots *textually*
  (nothing is loaded), so it over-reports `CHECKED_EXCEPTION_ADDED` — deliberately, in
  the safe direction.

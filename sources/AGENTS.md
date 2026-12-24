# AGENTS.md — `sources/`

Uniform source access (`SourceRoot`: `-sources.jar`, source dirs, `src.zip`) plus
JavaParser extraction and side-loaded Kotlin PSI. **Nothing outside this module may
import Kotlin compiler classes** — the compiler is side-loaded, never a compile
dependency, never in the fat jar. `explicitApi()` is on.

## Key files

- `SourceRoot` — `binaryName → source file` mapping seam every M3 query reads through.
- `JavaBodies` — verbatim slices via AST `Range` (ground-truth bytes, never
  pretty-printed); overload matching is arity-first with source-simple-name
  narrowing; knows `AnnotationMemberDeclaration` (annotation elements aren't
  `MethodDeclaration`). Decompiled text parses leniently
  (`parseJavaUnitLenient`): Vineflower's numeric anonymous-class names
  (`Foo.1`, `new 1(this)`) are first rewritten to equal-length `$` runs, then
  up to 10 single-token repairs; slices always cut the original text (issue #335).
  Last comes `javaSkeleton` (issue #373): bodies and imports blanked, forbidden names replaced
  and put back after the parse, so only declarations have to parse. A place still rejected in
  a declaration needs a new case in `SkeletonBuilder.replaceForbidden`.
  `JavaDocs` — rendered plain text + inherited-doc fallback.
- `DecompiledKotlin` — one member out of the Kotlin text Vineflower writes, through
  `KotlinLexer` (issue #358). That text is often invalid Kotlin, so everything uncertain is
  `null` and the caller goes on with the Java text. Never loosen it to a best guess: a value
  class writes its static `containsAll-impl` under the name `containsAll`.
- `SourceSiblings` — same-file top-level siblings (`Matrix`/`Tag` in one `.java`).
- `SourcesMismatch` — `SOURCES_VERSION_MISMATCH` detection; Kotlin pairs in
  declaration space (display + property names, data/value synthetics and
  `@JvmOverloads` shorts excused). Body-declared property add/rename/remove
  warns; primary-constructor properties pair through `<init>`. Companion
  `const` vals pair via an optional outer `ClassInfo` (issue #14); without it
  the warning names the outer type to query.
- `ScalaScanner` (issue #351) — `.scala` declarations and extents for Scala 2, by lexing plus
  Scala's rule for when a line break ends a statement. No expression parser. Sure or silent: it
  refuses a file it cannot lex (XML literals, quotations) and puts a `doubt` on any extent the
  layout leaves open. Checked against scalac's own positions in `:index`.
- `KotlinToolchain` — versioned sidecar path probe (`Installed`/`Missing`, never
  throws); `KotlinParser` — isolated-`URLClassLoader` seam (presence-vs-usability
  split); `KotlinLexer` — brace-matching `.kt` fallback behind
  `jdx body --kotlin-mode psi|lexer|auto` (issue #16; default `psi` never
  opens it). `Origin.LEXER` labels a recovered slice. A balanced file that
  skipped unknown syntax is not confident: a member it recovered is served,
  a member it missed degrades to decompile. Unbalanced strings, comments, or
  braces are unavailable immediately. `KotlinBodies` — real PSI ranges,
  property-aware (getter/setter → property name). Without the sidecar, and
  without `--kotlin-mode lexer|auto`, degrade to decompile/javap — emit
  *something* and say what it is. Issue #15: file-level KDoc (preceding
  `package`) is the facade type doc; enum entries with class bodies capture
  children so `Outer$ENTRY` navigates; generic extension receivers (`List<T>`)
  key as their raw type in signature narrowing.

## Rules

- In the native binary `openKotlinParser` returns `NativeKotlinParser` (issue #31), which never
  parses. A command that leaves out Kotlin docs or snippets because of it must check
  `skippedKotlinSource` and warn (`JdxService.skippedKotlinWarning`).
- Structure stays bytecode-authoritative: ambiguity is decided before sources load;
  the per-command parser instance is shared, never throws.
- KDoc attaches to the *following* declaration — pin type docs only on classes whose
  comment directly precedes them. File-level KDoc (preceding `package`) is the
  exception: it documents the file facade (`FooKt`), not a declaration.

## Gotchas (distilled)

- Kotlin `/* */` comments nest: never write `/*` or `/**` inside KDoc or test-source
  comments (a `/*.jar` glob in a comment breaks compilation).
- Standalone PSI bootstrap is four steps: `idea.home.path` → app env for production
  → `setExtensionsStorage` on the config → `createForProduction`; the sidecar set
  must include the compiler's runtime jars.
- Test the isolated-loader seam with a JDK-compiled stub of the presence class
  (proves Available without the 55 MB jar) + a classpath-absence pin so a future
  compile dep reds instead of bloating the fat jar.
- Callable references don't apply defaults — injectable seams narrowing a function
  with defaulted trailing params must use a lambda, never `::ref`.
- The three tier-2 suites that read the fixture corpus share
  `dev.jdx.testsupport.fixtures.FixtureJars` and gate on
  `sourcesCorpusAvailable()` before resolving (#66). They used to carry three private
  copies of the walk-up, which is why this module's PIT pre-scan was red on every
  clean runner. `FixtureResolutionOwnershipTest` in `:testfixtures` fails the build if a
  copy reappears here.

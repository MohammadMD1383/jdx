# `jdx` command reference

The user-facing catalogue. Every shipped flag must appear in `jdx <command> --help`,
here, and in `docs/PROPOSAL.md` Appendix B. (Moved out of `README.md` to keep it a
hook, demo, install, quickstart, and links.)

`jdx <command> --help` documents each command; `jdx help --agent` prints the compact
agent block. Every query command accepts `--json` (same information, structured envelope)
and `--no-daemon` (force in-process even when the daemon is up).

## Read: declaration, members, structure

| Command | IDE equivalent | Key flags |
|---|---|---|
| `jdx show <type>` | Go to declaration | classpath flags; `--mappings FILE` resolves a type or `Type#member` typed in another namespace of a mapping file and prints a `mapped:` provenance line (forwarded to a running daemon since #280, issues #264 and #270; see [Mapping files](guide/mappings.md#query-a-jar-with-names-from-another-namespace)) |
| `jdx members <type>` | Code completion after `.` | `--declared` / `--inherited` (default), `--kind all\|method\|field\|ctor\|property`, `--access public\|protected\|package\|private\|all`, `--static` / `--instance`, `--from <supertype>`, `--grep <regex>`, `--include-synthetic`, `--limit` (50), `--with-doc`, `--brief`, `--max-lines`, `--sort kind\|name\|declaring`, `--view kotlin\|jvm`, `--since` (JDK release per row: `method public boolean isEmpty()  [since 11]`, `--json` `"since":"11"`; read from the running JDK's `ct.sym` like `jdx since`, rows that are not JDK APIs stay unchanged; issue #27), `--mappings FILE` (as for `show`) |
| `jdx outline <type>` | File structure (`Ctrl+F12`) | Same filters as `members --declared` (never inherited): `--kind`, `--access`, `--static` / `--instance`, `--grep`, `--include-synthetic`, `--limit`, `--with-doc`, `--brief`, `--max-lines`, `--sort`, `--view`, `--since`, `--mappings FILE` (as for `show`; issue #287) |
| `jdx signature <member>` | Parameter info (`Ctrl+P`) | `--include-synthetic`, `--view kotlin\|jvm`, `--limit` (50), `--mappings FILE` (as for `show`; issue #284) |
| `jdx doc <symbol>` | Quick documentation (`Ctrl+Q`) | `--inherited` (default) / `--no-inherited`, `--raw`, `--max-lines` (200), `--mappings FILE` (as for `show`; issue #284). Undocumented members fall back to the nearest documenting supertype. |
| `jdx body <member>` | Open the method | `--context N`, `--line-numbers`, `--max-lines` (200), `--engine vineflower\|javap`, `--kotlin-mode psi\|lexer\|auto` (default `psi`), `--with-doc`, `--with-signature`, `--mappings FILE` (a `Type#member` from another namespace, as for `show`) |
| `jdx source <type>` | Open the file / decompile | `--lines A:B`, `--around '<type>#<member>'` + `--context N`, `--line-numbers`, `--max-lines` (200), `--engine vineflower\|javap`, `--mappings FILE` (as for `show`; issue #284) |
| `jdx flow <method>` | "Where does this value come from? What does it throw?" | `--limit` (50 exit rows), classpath flags, `--json`, `--no-daemon`. Dataflow-lite over one method's bytecode (issue #288, part of #28): `declared throws`, then one row per `throw` with the thrown type and what reaches it, one row per value `return` with every producer (`null`, `const`, `new T`, `param name`, `this`, `field Owner#f`, `call Owner#m(...)`, `caught T`, `lambda Iface`, `concat`, `computed <opcode>`, `unknown`; `\|`-joined when paths merge), then the `try`/`catch` regions (`any` = `finally`/`synchronized`). Rows carry `File.java:line` when the class kept debug info. One method, traced through locals, `dup` and `checkcast` only: no inter-procedural reasoning, no aliasing, no branch feasibility. A name that matches several overloads exits 2 with candidates. Forwarded to a running daemon; the same answer is MCP `jdx_flow`, `GET /v1/flow`, `POST /v1/batch` and `jdx batch` `flow` lines (issue #291). `--mappings FILE` translates a method ref from another namespace (as for `show`; issue #308); producers and thrown types stay in the jar's names. |

`body`/`source` ladder: paired sources → Vineflower reconstruction → `javap` disassembly →
signatures → not found. `--engine vineflower` forces reconstruction even when sources are
paired; `--engine javap` shows raw bytecode. Decompiled output is always labelled
`⚠ reconstructed` with the engine named. A Kotlin class is reconstructed as Kotlin; a member
that cannot be found there with certainty is shown from the same class written as Java. The
source line says which (`as Kotlin`, `as Java`), and `--json` has it in
`provenance[].reconstruction` (`kotlin`, `kotlin-brace-matched`, `java`; issue #358). When the default ladder falls back from Vineflower
to `javap`, a `DECOMPILER_FALLBACK` warning names what Vineflower could not do. `jdx body --kotlin-mode psi` (the default)
reads a `.kt` member with the compiler sidecar. `--kotlin-mode lexer` brace-matches
that member without the sidecar and labels the source line `lexer scan` /
`⚠ brace-matched, not PSI`. `--kotlin-mode auto` uses the sidecar when that parse
succeeds and the lexer otherwise. A scan that cannot match braces degrades to the
same reconstruction ladder with a `KOTLIN_LEXER_DEGRADED` warning naming what it could not
scan (issue #180). The lexer's slices are tested against PSI on templates, raw and
multi-dollar strings, trailing lambdas and multi-line expression bodies; see
[Reading code](guide/reading-code.md). `jdx source` and `jdx doc` stay on the sidecar. The
lexer does not download anything.

## Search and browse

| Command | IDE equivalent | Key flags |
|---|---|---|
| `jdx search <pattern>` | Search everywhere (`Shift Shift`) | `--kind all\|type\|class\|interface\|enum\|record\|annotation\|object\|companion\|method\|field\|package\|module`, `--regex`, `--fuzzy` (Levenshtein retry on miss), `--in <artifact-glob>`, `--package <glob>`, `--limit` (50). Bare words match case-insensitively or as camel humps (`HMap` finds `HashMap`). Default `--kind all` searches types, packages and modules only — pass `--kind method\|field` to scan members; a miss under the default names that flag. |
| `jdx resolve <name>` | "What is this symbol?" | `--limit` (50), `--mappings FILE` (a qualified name from another namespace, as for `show`; issue #287). Several candidates are success (exit 0); none is exit 1 with did-you-mean. |
| `jdx ls [package-glob]` | External library browser (packages/types) | `--limit` (50). A glob lists packages with type counts; an exact package lists its types. |
| `jdx tree [artifact-glob]` | External library browser (artifacts) | `--depth` (8; 0 = top segments), `--counts`, `--limit` (50) |

## Graph: usages, hierarchy, calls, samples

| Command | IDE equivalent | Key flags |
|---|---|---|
| `jdx usages <symbol>` | Find usages (`Alt+F7`) | `--kind all\|call\|read\|write\|ref\|new\|throw\|annotation` (`--sites` with `throw`: `athrow` sites, issue #313; `impl`/`override` redirect to `hierarchy`/`implementors`), `--where key=value` (repeatable; requires `--kind annotation` — filter by annotation element values, issue #26; e.g. `--where forRemoval=true`; dotted paths into nested annotations `--where nested.k=1`; `{…}` arrays match order-insensitively; enum constants match by simple name or `Type.CONSTANT`, e.g. `--where priority=HIGHEST`, issue #211; omitted elements filled from `AnnotationDefault` for matching only; when the filter drops every use, the exit-1 message says how many annotated elements were found), annotation-use spelling `'Type(k=v)'` with `--kind annotation` peels into the type + where clauses (omit leading `@` on the CLI — Clikt `@file`; MCP accepts `@Type(k=v)`; same issue), `--context N` (inline source window around each call site; 0 = `file:line` only; capped at 15 lines — issue #10), `--in` / `--exclude <artifact-glob>` (when `--exclude` drops every row of a resolved target, the exit-1 message counts the rows in the excluded artifacts and names them instead of "no usages … in the workspace", issue #326), `--limit` (50), `--src <dir>` (repeatable source-dir roots), `--mappings FILE` (a type or member ref from another namespace, as for `show`; issue #272). `new` = constructor call sites; `throw` = methods declaring the type in `throws` (declaration-level); `--kind throw --sites` lists the real `athrow` sites instead, traced by the `jdx flow` analyzer: one `File.java:line` row per throw whose producer is statically the type, with `via new X` / `caught X` / `param …` / `checkcast …`, a call result marked `(declared return type)`, and `unknown` producers never attributed (opt-in; narrow with `--in`; issue #313); `annotation` = annotated classes/members (each row carries the rendered `@Fqn(k=v,…)` use). Source-dir hits are textual mentions, classified best-effort from the line as `call` (member followed by `(`), `read`, `write` (assigned, `+=`, `++`), `new` (`new Type`) or `ref` when uncertain, so `--kind call|read|write|new|ref` keeps the matching source rows (issue #182). Bytecode rows carry `File.java:line` when the class retains a `LineNumberTable` (issue #8); stripped classes omit it. Missing paired sources degrade to location-only rows. Member queries include edges that name a subtype which only inherits the member (resolved like the JVM does: superclass chain, then interfaces); a subtype that redeclares it is not included. An inherited member can be queried through the subtype, e.g. `usages 'LivingDeathEvent#setCanceled(boolean)'` (issue #212). |
| `jdx annotated <annotation>` | Annotation-driven view (issue #26) | Dedicated entry for `usages --kind annotation`. Query may be an annotation type, `'Type(k=v)'` use spelling (omit leading `@` on the CLI; MCP accepts `@Type(k=v)`), or a recipe alias: `deprecated` → `java.lang.Deprecated`, `forRemoval` → `@Deprecated(forRemoval=true)`, `test`/`junit5` → `org.junit.jupiter.api.Test`, `junit4` → `org.junit.Test`, `bean` → `org.springframework.context.annotation.Bean`. `--where key=value` (repeatable, AND; dotted nested paths and order-insensitive `{…}` arrays; enum constants by simple name or `Type.CONSTANT`, e.g. `--where priority=HIGHEST`; `AnnotationDefault` merging for omitted elements; a filter that drops every use exits 1 with `N annotated elements carry '@Type' but none match --where …`, not "no usages"), `--context N`, `--in` / `--exclude`, `--limit` (50), `--src <dir>`, `--mappings FILE` (the annotation type from another namespace, as for `show`; issue #287). Each row carries the rendered `@Fqn(k=v,…)` use. |
| `jdx hierarchy <type>` | Type hierarchy (`Ctrl+H`) | `--up` / `--down` (default both), `--direct`, `--depth N`, `--in` / `--exclude`, `--limit` (50), `--mappings FILE` (as for `show`; issue #284). Member refs exit 3. |
| `jdx implementors <type>` | Who implements this? | Alias for `hierarchy --down`: `--direct`, `--depth N`, `--in` / `--exclude`, `--limit` (50), `--mappings FILE` (as for `show`; issue #284) |
| `jdx callers <member>` | Call hierarchy in (`Ctrl+Alt+H`) | `--depth N` (default 1), `--exact` (invoke-owner matching only), `--in` / `--exclude`, `--limit` (50), `--mappings FILE` (as for `show`; issue #272). Methods + constructors only; type/field refs exit 3. Cycle-safe (`…(cycle)`). Override-aware by default (issue #6): includes call sites through overrides and declaring supertypes; constructors/static/private stay exact. Calls that name a subtype which only inherits the method (an interface default called as `event.setCanceled(true)`, compiled to `invokevirtual LivingDeathEvent.setCanceled`) count as call sites, and an inherited member can be queried through the subtype (`callers 'LivingDeathEvent#setCanceled(boolean)'`) — issue #212. |
| `jdx calls <member>` | Call hierarchy out | `--depth N`, `--external-only` (hide callees in the method's own artifact — dependency view), `--in` / `--exclude`, `--limit` (50), `--mappings FILE` (as for `show`; issue #272). Callees stay bytecode-exact (the invoke names one owner); override expansion is callers-only. |
| `jdx samples <symbol>` | *(no IDE equivalent)* | `--limit` (default 3), `--max-lines` (default 15; per-snippet code-line cap), `--in` / `--exclude`, `--prefer-sources` (rank snippet-capable callers first), `--mappings FILE` (as for `show`; issue #287). Ranked by exemplariness: non-test before test, non-generated before generated, fuller overloads first. Type refs match calls to any member; field refs exit 3. |
| `jdx literals <text>` | *(no IDE equivalent)* | Search string constants across bytecode (`LDC` loads + `String` field `ConstantValue` + string-concatenation recipes, reported as `concat` rows with `\u0001` where a runtime value goes, issue #217) and `.properties` resource keys/values, plus Minecraft lang files (`assets/<ns>/lang/*.json`, and pre-1.13 `*.lang` `key=value` files, reported as `lang path#key`). `--regex`, `--ignore-case` (substring only), `--in` / `--exclude`, `--limit` (50). Case-sensitive substring by default. Properties hits are `prop path#key` with the property value. Exits 1 when nothing matches. Issue #86. |
| `jdx services [pattern]` | *(no IDE equivalent)* | List `META-INF/services` SPI registrations (who provides `com.foo.Spi`?). Omit the pattern to list every registration; with a pattern, match the service interface FQN or a provider class FQN. `--regex`, `--ignore-case`, `--in` / `--exclude`, `--limit` (50). Does **not** read `module-info` `provides` (use `jdx modules`) or extract arbitrary resources. Exits 1 when nothing matches. Issue #25. |
| `jdx modules [pattern]` | *(no IDE equivalent)* | List JPMS `module-info` descriptors (requires / exports / opens / uses / provides). Omit the pattern to list every module; with a pattern, match the module name, an exported/opened package, a `uses`/`provides` service, or a provider class. `--regex`, `--ignore-case`, `--in` / `--exclude`, `--limit` (50). Does **not** read `META-INF/MANIFEST.MF` attributes (use `jdx manifest`) or extract arbitrary resources. Exits 1 when nothing matches. Issue #25. |
| `jdx manifest [pattern]` | *(no IDE equivalent)* | List `META-INF/MANIFEST.MF` attributes. Default: main attributes (`Main-Class`, `Implementation-Version`, `Multi-Release`, …). `--entries` lists per-entry (JarEntry) attributes instead (`Name:` sections — digests, Content-Type, …). Omit the pattern to list every attribute in that section; with a pattern, match the attribute name or value (and entry path under `--entries`). `--regex`, `--ignore-case`, `--in` / `--exclude`, `--limit` (50). Does **not** extract resource contents (use `jdx resources` for paths). Exits 1 when nothing matches. Issue #25. |
| `jdx resources [pattern]` | *(no IDE equivalent)* | List non-class resource paths (`META-INF/…`, `.properties`, versioned `META-INF/versions/…` copies, …). Omit the pattern to list every resource; with a pattern, match the entry path (substring; a pattern with `*` or `?` is a glob, `**` crosses `/`, and a glob without `/` also matches the file name, so `'*.mixins.json'` finds every mixin config). `--cat` prints the unique match's text contents (binary / non-UTF-8 payloads refuse to dump bytes; ambiguous matches exit 2 with `path --in artifact` candidates). `--max-lines` (200) caps `--cat` text lines. `--check` validates well-known mod metadata instead (`fabric.mod.json`, `quilt.mod.json`, `mods.toml`, `neoforge.mods.toml`, mixin configs): JSON/TOML well-formedness, required fields, entrypoint, mixin and mixin-plugin classes on the classpath, mixin configs, refmaps and nested jars in the jar (Quilt gets the same checks as Fabric where the formats share a field), and declared dependencies present in `--jars` or in nested jars the index already opens (`META-INF/jars`, `META-INF/jarjar`, `BOOT-INF/lib`, `WEB-INF/lib`), with declared version ranges (Fabric/Quilt predicates, Forge/NeoForge Maven `versionRange`) checked against the versions the opened jars declare, and opened mods that a mod breaks or is incompatible with in a matching version (Fabric `breaks` error / `conflicts` warning, Quilt `breaks` error, NeoForge `type = "incompatible"` error / `"discouraged"` warning); findings are reported with exit 0 (exit 1 only when no metadata matched; not combinable with `--cat`; nothing is downloaded). `--regex`, `--ignore-case`, `--in` / `--exclude`, `--limit` (50, listing mode and checked files). Exits 1 when nothing matches. Issues #25, #179, #199, #200, #201, #222. |

## Upgrades: API diff

| Command | IDE equivalent | Key flags |
|---|---|---|
| `jdx diff <old> <new>` | "What did this upgrade break?" | `--visibility public\|all` (default `public`: public + protected declarations; `all` = every declared member, for refactors and mod/mixin work), `--include-synthetic`, `--severity all\|suspicious\|breaking` (cumulative), `--fail-on none\|breaking\|any`, `--package` / `--exclude-package` (repeatable package patterns that narrow the comparison, tally and gate included; the report counts what they left out), `--used-by <jar\|dir\|glob>` (repeatable: keep only findings that consumer's bytecode touches — calls, field access, type mentions, supertypes, overrides, missing implementations of newly abstract methods, Mixin targets/selectors — each with its `used by` sites), `--limit` (200), `--fetch`, `--repo`, `--json`. Each of the two specs is a jar, class directory, glob, or `group:artifact:version`. Reads bytecode only — no sources, no decompilation, no classpath. Every finding names one rule (`MEMBER_REMOVED`, `RETURN_TYPE_CHANGED`, `KOTLIN_SUSPEND_CHANGED`, …) at `breaking` / `suspicious` / `info`, and every line is a canonical ref. The full rule set is `docs/PROPOSAL.md` §7.7. |
| `jdx since <ref>` | "Which JDK release added this?" | A JDK type (`java.lang.String`, `java.util.Map.Entry`), `Type#member` (every overload, each with its own release) or `Type#member(params)` (one overload). Reads the running JDK's `lib/ct.sym` (releases 8 to N-1 on JDK N) and its runtime image (release N): `java.lang.String#isBlank()  since 11`; `since 8 (or earlier)` is the oldest release ct.sym knows. An API first shipped as a preview reads `since 19 (preview; final in 21)` (`--json`: `preview`, `finalSince`; issue #296). A member the type does not declare is looked up on its supertypes and answered on the declaring type under an `inherited:` line (`--json`: `inheritedBy`; issue #295). A member the type declares only from a later release but inherited before answers the earliest release it resolves on the type: `java.util.ArrayList#hashCode()  since 8 (or earlier) (inherited from java.util.AbstractList before 11)` (`--json`: `declaredSince`, `inheritedFrom`; issue #301). When the running JDK deprecates the API, the answer adds where: `java.util.Observable  since 8 (or earlier) (deprecated in 9)`, `(deprecated for removal in 18)`, `(deprecated in 9, for removal in 16)`; the first release of the unbroken `@Deprecated` run ending at the running JDK (`--json`: `deprecatedSince`, `forRemoval`, `removalSince`, only on deprecated hits; issue #324). An API the running JDK no longer has adds the first release without it: `java.lang.Compiler  since 8 (or earlier) (deprecated for removal in 9) (removed in 21)` (`--json`: `removedIn`, only on removed hits; issue #27). `--history JAR` (repeatable, oldest first; a directory means its `*.jar` in version order) answers for a library instead: the first listed version that has the type or member, labelled with the version in the file name, plus where it was deprecated and removed: `jdx since com.google.gson.JsonParser#parseString --history gson-2.8.5.jar --history gson-2.8.6.jar` prints `com.google.gson.JsonParser#parseString(java.lang.String)  since 2.8.6` (`--json`: `since`/`deprecatedIn`/`removedIn` as version labels and a `versions` list; public and protected declarations on the type itself only; issue #27). `--json`. No classpath, no daemon, no network, nothing loaded. The same answer is the `since` wire command: MCP `jdx_since`, `GET /v1/since`, `since` lines in `POST /v1/batch` and `jdx batch`, with no workspace needed; over MCP/HTTP it comes from the server's JDK. The CLI always answers in-process (issue #310). With `--history` the wire takes a `history` parameter (jar paths joined by the platform path separator). Exits 1 when the running JDK (or no listed jar) has no such type or public member, 3 on a non-qualified ref, 5 when `ct.sym` or a listed jar is missing or unreadable. |

```console
$ jdx diff gson-2.11.0.jar gson-2.14.0.jar --fail-on breaking
api diff gson-2.11.0.jar -> gson-2.14.0.jar (public surface)
info  FIELD_CONSTANT_VALUE_CHANGED  com.google.gson.internal.GsonBuildConfig#VERSION: "2.11.0" -> "2.14.0"
0 breaking · 0 suspicious · 17 informational · 2 types added · 0 types removed
fail-on breaking: no breaking changes (exit 0)
source: gson-2.11.0.jar (bytecode)
source: gson-2.14.0.jar (bytecode)
next: jdx members com.google.gson.internal.GsonBuildConfig
```

`diff` exits **0 whenever the comparison ran**, whatever it found — the answer is in
the report, not in the process status. `--fail-on breaking` (or `any`) is the CI gate
and is the only way a successful diff exits non-zero (see the exit-code table). It needs
no workspace, no `--jars` and no `--no-daemon`, and is answered by the MCP tool
`jdx_diff` and `GET /v1/diff?query=<old>&new=<new>` with identical bytes.

## Mappings: Tiny, ProGuard, SRG and TSRG name lookup

| Command | Purpose | Key flags / notes |
|---|---|---|
| `jdx mappings <name> --mappings FILE` | Name in every namespace of a mapping file | Tiny v2, Tiny v1, ProGuard (Mojang `client.txt`), SRG/XSRG or TSRG v1/v2 (Forge/MCP `joined.srg`, `joined.tsrg`; issue #261), detected from the first line. `<name>` is a class (`net.minecraft.class_1297`, `a/b/C`, `Outer$Inner`), `Class#member` (every overload), or a bare simple class or member name, matched in any namespace. `--from NS` matches in one namespace only, `--to NS` prints one namespace only, `--limit` (50), `--json`. No classpath, no network, nothing remapped. Also the MCP tool `jdx_mappings` and `GET /v1/mappings?query=…&mappings=FILE` (no workspace needed, issue #227); the CLI itself never forwards to a daemon. Exits 1 on no match, 3 on an unknown namespace or missing file, 5 on an unreadable or unrecognised file. See [Mapping files](guide/mappings.md). |

Every command that takes `--mappings FILE` also takes `--print-namespace NS` (issue #286). It prints the answer's names in namespace `NS` of the same file, headed by a `names:` line, and adds a `names` object to `--json`. The same option is `printNamespace` over MCP, HTTP, batch lines and the daemon. Qualified class names, `Owner#member` refs, and bare names that contain a digit or are a capitalized class name, when they map to one `NS` name, are rewritten. Source file names and paths are not. An unknown namespace, or `--print-namespace` without `--mappings`, exits 3. See [Mapping files](guide/mappings.md#print-the-answer-in-another-namespace).

## Environment and maintenance

| Command | Purpose | Key flags / notes |
|---|---|---|
| `jdx version` | Print the version | `--json` for the envelope form |
| `jdx upgrade` | Self-update from GitHub Releases (release installs only) | `--version <tag>` (default latest), `--check` (report only), `--repo OWNER/NAME`, `--json`. Exits 1 on unknown tag, 3 on non-release installs (Homebrew, Arch, source, and the native binary), 5 on download failure |
| `jdx doctor` | Self-diagnosis | One `ok`/`warn`/`fail` row per check: JDK, `jrt:/`, `javap`, JDK sources, cache, config, index DB, Kotlin sidecar, AppCDS archive (present/absent/stale via size + mtime vs the fat jar; missing/stale degrades via `-Xshare:auto`, never fails), daemon (probed live: running vs stale), workspace, agent setup (OpenCode project/system wiring + detected `v1`/`v2` line via `opencode --version`; Claude Code `.mcp.json`/`~/.claude.json` wiring + `claude --version` presence; Cursor `.cursor/mcp.json`/`~/.cursor/mcp.json` wiring + `cursor-agent --version` presence; Kilo Code project/system wiring; Cline global `cline_mcp_settings.json` wiring, both scopes; Codex CLI `.codex/config.toml`/`~/.codex/config.toml` wiring + `codex --version` presence; GitHub Copilot CLI `.mcp.json`/`~/.copilot/mcp-config.json` wiring + `copilot --version` presence; Antigravity `.agents/mcp_config.json`/`~/.gemini/config/mcp_config.json` wiring + `agy --version` presence; Windsurf / Devin Local `.devin/mcp_config.json`/`~/.config/devin/mcp_config.json` wiring + `devin --version` presence; Aider / AiderDesk `.aider-desk/mcp-servers.json`/`~/.aider-desk/mcp-servers.json` wiring + `aiderdesk --version` presence). Exits 6 if any check fails. In-process only, including a `doctor` line in `jdx batch`. The daemon, HTTP and MCP refuse it with exit 6 (HTTP status 500) and tell you to run `jdx doctor` (issue #19). |
| `jdx setup --agent opencode\|claude-code\|cursor\|kilo\|cline\|codex\|copilot\|antigravity\|windsurf\|aider --scope project\|system` | Wire jdx into an agent | OpenCode: writes the `jdx mcp` MCP entries into `opencode.json`/`opencode.jsonc` (project checkout or `~/.config/opencode`): both the v1 entry (`mcp.jdx`) and the v2 entry (`mcp.servers.jdx`, `enabled` → `disabled`) so either OpenCode line picks it up (v1 support is deprecated, slated for removal). Claude Code: writes the `mcpServers.jdx` entry (`{"command": "jdx", "args": ["mcp"]}`, the `claude mcp add jdx -- jdx mcp` equivalent) into `.mcp.json` (project checkout) or `~/.claude.json` (system). Cursor: writes the same `mcpServers.jdx` shape (`{"command": "jdx", "args": ["mcp"]}`, recognised by `agent mcp list` in `cursor-agent 2026.09.26-dd393fe`) into `.cursor/mcp.json` (project checkout) or `~/.cursor/mcp.json` (system). Kilo Code (an OpenCode fork sharing the `mcp` map shape): writes the single `mcp.jdx` entry into `kilo.json`/`kilo.jsonc` (project root or `.kilo/` — the `.kilo/` variant wins when both exist — or `~/.config/kilo`). Cline: writes the single `mcpServers.jdx` transport entry (`{"transport": {"type": "stdio", "command": "jdx", "args": ["mcp"]}}`, the `cline mcp add jdx -- jdx mcp` equivalent) into the single global `~/.cline/data/settings/cline_mcp_settings.json` for either scope (verified against cline 3.0.65 + extension 4.1.21 — Cline keeps no project-level MCP file). Codex CLI: writes the `[mcp_servers.jdx]` table (`command = "jdx"`, `args = ["mcp"]`, the `codex mcp add jdx -- jdx mcp` equivalent) into `.codex/config.toml` (project checkout, trusted projects) or `~/.codex/config.toml` (system, `$CODEX_HOME` honoured). GitHub Copilot CLI: writes the `mcpServers.jdx` entry (`{"type": "local", "command": "jdx", "args": ["mcp"]}`, the `copilot mcp add jdx -- jdx mcp` equivalent, verified against `GitHub Copilot CLI 1.0.88`) into `.mcp.json` (project checkout — the nearest one walking up, `.github/mcp.json` as fallback — trusted directories) or `~/.copilot/mcp-config.json` (system, `$COPILOT_HOME` honoured). Antigravity: writes the `mcpServers.jdx` entry (`{"command": "jdx", "args": ["mcp"]}`, the `agy mcp add jdx -- jdx mcp` equivalent, verified against `agy` 1.3.0) into `.agents/mcp_config.json` (project checkout — the nearest one walking up) or `~/.gemini/config/mcp_config.json` (system). Windsurf / Devin Local: writes the same `mcpServers.jdx` shape (the `devin mcp add -s project jdx -- jdx mcp` equivalent) into `.devin/mcp_config.json` (project checkout — the nearest one walking up) or `~/.config/devin/mcp_config.json` (system). Aider / AiderDesk: writes the same `mcpServers.jdx` shape into `.aider-desk/mcp-servers.json` (project checkout — the nearest one walking up) or `~/.aider-desk/mcp-servers.json` (system, `$AIDER_DESK_HOME_DIR` honoured) — core Aider has no MCP client (Aider-AI/aider#2525), so this wires AiderDesk as the closest equivalent. Reports the detected line. Merges, never clobbers; `--check` reports without writing (exit 1 when absent); `--remove` uninstalls cleanly; re-runs are no-ops. Restart the agent after changing config (it loads once at startup). Agent-config home prefers `$JDX_SETUP_HOME`, then `$HOME` / `$USERPROFILE`, then the JVM `user.home` (issue #85: a sandboxed `HOME=…` isolates writes). |
| `jdx ws create\|list\|info\|remove\|use\|add` | Project & library configuration | `create <name> --jars … --src … --coord … --repo … [--jdk\|--no-jdk]`; `add <name> <root>`; `use <name> [--clear]` sets the default; `list` / `info <name>` / `remove <name>`. Stored `--coord`/`--repo` resolve on cold `--fetch` only — the daemon never fetches (prime caches cold, or use `--jars`). |
| `jdx cache info\|gc\|clear` | Index and cache maintenance | `info` (DB location, size, schema, counts); `gc [--dry-run] [--cache-dir …]` (evicts unreferenced + stale artifacts + orphan daemon logs + stale `index/edges/` files (`.edges` and the `hierarchy --down` `.supers` files, issue #246) whose jar is gone or changed, written by another format/extractor, corrupt, or abandoned temps — issue #232); `clear` (wipes regenerable cache, including the opt-in `JDX_INDEX_CACHE=1` edge files under `index/edges/`, issue #225) |
| `jdx kotlin install` | Fetch the Kotlin PSI sidecar | `--repo …` (repeatable), `--force` (re-download). 7 jars, SHA-1 verified, into `<cache-dir>/kotlin/` (`~/.cache/jdx/kotlin/` on Linux; per-OS defaults in `docs/PROPOSAL.md` §17.1); present jars are skipped, re-runs resume. The native binary cannot load it and exits 3 (`docs/PROPOSAL.md` §17.3). |
| `jdx help [--agent] [--json]` | Cheat sheet | `--agent` prints the paste-ready agent block |
| `jdx bench` | Benchmark the read path | `--iterations N` (default 3, median reported), `--include-usages`, classpath flags. Fixed `load`/`show`/`members`/`search`/`hierarchy` workload with §15 advisory targets; rows print `ok`/`OVER` and success always exits 0. `jdx bench --include-usages` adds `usages-cold` (live scan, target ≤3000 ms) and `usages` (a throwaway `JDX_INDEX_CACHE` edge cache primed once, §15 target ≤150 ms), each labelled in text and JSON (issue #234). Default output leaves them out. With no roots given, falls back to `minecraft-client.jar` under `~/.gradle/caches/fabric-loom/` (the scale fixture). Gson, from the local Gradle cache, is the everyday correctness fixture — pass it with `--jars`. |

## Serving: daemon, MCP, HTTP, batch

| Command | Purpose | Notes |
|---|---|---|
| `jdx daemon start\|stop\|status\|restart` | Warm background JVM | Per-workspace unix socket under the OS runtime dir (`$XDG_RUNTIME_DIR/jdx/<hash>-v1.sock` on Linux; macOS `$TMPDIR/jdx-$UID`, Windows `%LOCALAPPDATA%/jdx/run` — full table in `docs/PROPOSAL.md` §17.1; a missing `XDG_RUNTIME_DIR` falls back, never `exit 3`); over-long socket paths exit 3 with the `JDX_RUNTIME_DIR` hint (104 B macOS / 108 B elsewhere); concurrent `start` fails fast on the socket lock; `stop` never kills a reused pid; `--idle 5m` default (0 disables); `start` is idempotent. `status`: uptime, memory, indexed artifacts (opt-in `JDX_INDEX_CACHE` edge-cache file count and size, live files only, plus a `N stale, run jdx cache gc` note; `indexedArtifacts`/`indexedBytes`/`indexedStale` in `--json`; `0` + `live-roots-first` label when off or empty — issues #4/#5/#236/#257), query count. `run` (foreground) is the internal spawn target. The v1 wire is read-only (issue #19): `doctor` is refused with exit 6 (run the same query without the daemon: `jdx doctor`); `ws` and `cache` are not wire commands. |
| `jdx mcp [-w name] [--discover]` | MCP stdio server | One typed `jdx_*` tool per query (30 tools) with generated schemas (per-parameter descriptions, enums and defaults) and read-only annotations (`readOnlyHint`, `idempotentHint`, `openWorldHint: false` — this server never fetches); per-call workspace override; classpath tools also take `jars`, `coord` (local caches only), and `discover` (project auto-discovery when no stored workspace is available); answers byte-identical to `--json`. `jdx_doctor` refuses with exit 6 (run `jdx doctor` in a shell). There is no `ws` or `cache` tool (issue #19). |
| `jdx serve [-w name] [--port 7070] [--bind 127.0.0.1]` | Local HTTP/JSON API | `GET /v1/<command>?query=…&<param>=…`, `POST /v1/batch` (NDJSON), `GET /v1/health`. Localhost by default; blocks until interrupted. Bodies byte-identical to `--json`. `GET /v1/doctor` is exit 6 and HTTP 500 (run `jdx doctor` in a shell). `/v1/ws` and `/v1/cache` are unknown commands (issue #19). |
| `jdx batch` | Many queries, one process | NDJSON `RpcRequest` lines on stdin (`{"command":"members","query":"…","params":{…}}`), one envelope per line on stdout; exit code is the max query exit code. Roots resolved once; if they fail (e.g. `-w nope`) every line carries that error with its own `query`, except `diff` and `mappings`, which need no roots and are answered anyway, as over MCP/HTTP (issue #241). A `mappings` param (mapping file) on a `show`/`members`/`body`/`usages`/`callers`/`calls`/`hierarchy`/`implementors`/`signature`/`doc`/`source`/`flow`/`outline`/`samples`/`annotated`/`resolve` line translates its ref like `--mappings`, here and on `POST /v1/batch` (issue #282). `--json` accepted and ignored (output is always envelopes). |

## Classpath flags (every query command)

`--jars <jar|dir|glob>` (repeatable, merged in front of the workspace; quote globs so the shell does not expand them — an unquoted multi-path expansion exits 3 with a hint) ·
`--coord group:artifact:version` (repeatable; local `~/.gradle/caches` + `~/.m2` first) ·
`--repo <url>` (repeatable Maven mirror, tried before Central) ·
`--fetch` (allow downloads incl. `-sources.jar`, checksum-verified into `<cache-dir>/m2/` (`~/.cache/jdx/m2/` on Linux)) ·
`--no-jdk` (exclude the running JDK stdlib, included by default via `jrt:/` + `src.zip`) ·
`--release N` (alias `--multi-release`; highest `META-INF/versions/N` at or below N,
`8` = base entries only, omitted = the running JDK feature, below 8 exits 3;
an explicit value stays in-process. `jdx members com.example.Api --release 11`.
A versioned class names that release on its `source:` line; a base entry does not.
The warm daemon, MCP and HTTP keep the running-JDK selection) ·
`-w/--workspace <name>` (also `JDX_WORKSPACE` env or `jdx ws use` default; Gradle/Maven
project roots auto-discover from the working directory) ·
`--src <dir>` (only `usages`, `batch`, `bench`, and `ws create`: source dirs scanned textually).

Global output flags: `--json` (accepted before or after the subcommand, e.g.
`jdx --json show …`), `--no-color` (piped output is always plain),
`--no-daemon` (force in-process). The daemon wire always carries plain text (no TTY);
the CLI re-colorizes warm text locally on a TTY with the same `--no-color` / console
gate as cold, so piped warm stays byte-identical to piped cold (issue #17). `--json`
bytes are identical cold and warm.

## Exit codes and symbol references

| Code | Meaning |
|---|---|
| `0` | Success, results found |
| `1` | Valid query, **no results** |
| `2` | **Ambiguous** reference — candidates printed, retry with one |
| `3` | Usage / argument error |
| `4` | No index or workspace resolved for this query |
| `5` | Artifact read error (corrupt jar, unreadable file) |
| `6` | Internal error |

The one exception is `jdx diff`'s `--fail-on breaking\|any` gate, which exits `1` when it
trips: a successful comparison otherwise always exits `0`, and the verdict is in the
envelope as `result.gate` too.

References are Javadoc style — `com.example.Outer`, `com.example.Outer#method(Type)`,
short `Outer#method` (resolved, or exit 2 with candidates). Always quote the ref:
`#` and `(` are shell-hostile. `::` and `.` are accepted in place of `#`.
Constructors are `<init>`, static initialisers `<clinit>`.

Every `--json` answer uses one envelope:
`{"jdx":1, "ok":…, "command":…, "query":…, "result":…, "truncated":…, "warnings":…, "provenance":…}`.
Warnings carry stable codes (`DUPLICATE_FQN`, `CORRUPT_CLASS`, `SOURCES_VERSION_MISMATCH`, …);
provenance names the artifact, the source (sources / bytecode / decompiled + engine), and
the file:lines.

## Kotlin note

Kotlin signatures come from `@Metadata` (suspend, properties, default args, `@JvmName`);
Kotlin member bodies and KDoc come from `.kt` sources through a side-loaded
`kotlin-compiler-embeddable` (never on the compile classpath, never in the fat jar).
Without the sidecar, `body`/`source`/`doc` over `.kt`-only roots degrade to
decompile/`javap` — they emit *something* and say what it is, never an error.
`jdx body --kotlin-mode lexer` (or `auto`, when the sidecar is absent or its parse
fails) slices common `.kt` shapes without that download. The provenance origin is
`lexer`, distinct from `sources` and from a decompilation. `SOURCES_VERSION_MISMATCH`
still warns when the recovered declarations and the bytecode disagree.
Run `jdx kotlin install` to fetch the sidecar set (SHA-1 checked) from Maven Central;
`jdx doctor` reports its status. File facades and multi-file parts project through
`KmPackage` the same way classes use `KmClass` (`suspend`, properties, `@JvmName`);
a multi-file facade umbrella merges its parts when the jar is open. Corrupt metadata
still falls back to the JVM projection.
Nullability from `@Metadata` (`String?`, `List<String?>`, boxed `Integer?`) renders on
method params/returns and properties; canonical symbol refs strip the `?` marker.

## Scala note

Scala classes print Scala declarations (`def curried(a: Int)(b: Int): Int`, `val label: …`,
`implicit`/`using` lists, by-name and default parameters, `given`, `extension`), read from the
Scala 2 pickle or the Scala 3 `.tasty` file in the jar. Nothing to install. `--view kotlin` is
the default *language* view, so it covers Scala too, and `--view jvm` shows the class file.
Refs keep their class-file spelling (`List#$colon$colon(…)`), and `List#::` is accepted on input.
An object is the type `Foo$`; on `Foo` itself, `static` marks forwarders to it. When a signature
is missing, corrupt or newer than jdx reads, a `SCALA_SIGNATURE_UNREADABLE` warning says so and
the JVM view is shown. For Scala 3, `body` and `source` show the real `.scala` text from a paired
sources jar, and `doc` shows scaladoc straight from the binary jar. For Scala 2 a
lexer finds the declaration in the sources jar, and the output says it is lexer output. When it
cannot be sure of exactly one, a `SCALA_LEXER_DEGRADED` warning says why and `body` reconstructs.

## Groovy note

Groovy classes show what the author wrote rather than what groovyc added: properties fold, the
overloads made for default arguments become one method with `= ...`, `getMetaClass`/`setMetaClass`
hide, and a trait's implemented methods are not called `abstract`. `def` prints as
`java.lang.Object` and `@CompileStatic` is not reported, because the class file records neither.
`--view jvm` shows the class file. `.groovy` sources are not parsed.

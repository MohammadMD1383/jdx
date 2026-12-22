# MCP, daemon, HTTP & batch

The one-shot CLI starts in about a quarter of a second. When an agent asks dozens of questions, keep jdx warm instead: an MCP server, a background daemon, a local HTTP/JSON API, or a batch of queries in one process. All four are thin adapters over the same engine and speak the same JSON envelope.

## MCP server: `jdx mcp`

```bash
jdx mcp                 # serve the default workspace over stdio
jdx mcp -w myapp        # serve a named workspace
jdx mcp --discover      # when that workspace is missing, use the project in this directory
```

A stored workspace still wins. Classpath tools also take `jars` and `coord` (local caches
only; the server never downloads) and `discover` for one call. A missing workspace with
none of those exits 4 and names `jdx ws`.

MCP clients start it as a child process (`jdx setup` writes that config for you — see
[Use with AI agents](ai-agents.md)). The server holds the index in memory for the session, so
repeated queries are instant, and each query is a typed `jdx_*` tool with a JSON schema — the
agent never has to quote `#` or `(` for a shell. The Claude Code, Cursor, and Codex snippets
are in [An MCP server for Java and Kotlin bytecode](java-mcp-server.md). The tool list is on the
[MCP tools](https://mohammadmd1383.github.io/jdx/docs/reference/mcp-tools/) page.

An [MCP Bundle](installation.md#mcp-bundle) of the same server ships on each release as
`jdx-mcp-<version>.mcpb`. The host launches `bin/jdx` with argument `mcp` (`bin/jdx.bat` on
Windows). A Java 21+ runtime must be on `PATH` or in `JAVA_HOME`.

## Daemon: `jdx daemon`

A background JVM with a hot index, listening on a local socket. While it runs, ordinary `jdx`
commands for that workspace are forwarded to it automatically — per-query latency drops from
roughly 250 ms to roughly 20 ms.

```bash
jdx daemon start --workspace myapp   # idempotent; waits until it answers
jdx -w myapp members com.example.Service
jdx daemon status --workspace myapp  # uptime, memory, indexed artifacts, query count
jdx daemon stop --workspace myapp
```

`indexed artifacts` is the size of the opt-in edge cache (`JDX_INDEX_CACHE=1`):
how many artifact roots (jars, the JDK, nested jars, class directories) it can
serve and how many bytes, for example
`indexed artifacts: 12 (edge cache, 28 MB; queries still read live roots)`
([issue #236](https://github.com/MohammadMD1383/jdx/issues/236)). Only files the
next query would actually serve count: each `*.edges` file's header is read and
checked against this build's format and the jar, JDK or directory behind it
([issue #257](https://github.com/MohammadMD1383/jdx/issues/257)). Files for a
deleted or rebuilt jar, an upgraded JDK or an older jdx are listed separately,
`…; 3 stale, run jdx cache gc; …`, until `jdx cache gc` removes them. The body
is not CRC-checked here, so a damaged file still counts until a query rejects
and rewrites it. With the cache off or empty the row
reads `0`, and the row and the health/`--json` `indexMode` field say
`live-roots-first` so a healthy daemon is not mistaken for an empty one
([issue #4](https://github.com/MohammadMD1383/jdx/issues/4)). Queries still read
live roots either way ([issue #5](https://github.com/MohammadMD1383/jdx/issues/5)).
`--json` adds `indexedBytes` and `indexedStale`. `GET /v1/health`, MCP `jdx_health` and `jdx batch`
health carry the same shape.

It shuts itself down after 5 minutes without requests (`--idle 30m`, or `--idle 0` to
disable). `--no-daemon` on any command forces in-process execution.

Reference: [Warm background JVM (5-min idle shutdown)](https://mohammadmd1383.github.io/jdx/docs/reference/daemon/).

The daemon **never fetches**. Stored `--coord` roots resolve from local caches only;
stored `--repo` mirrors are inert on the warm path. Prime caches once with a cold
`--fetch` query (or pass explicit `--jars`) before relying on warm queries — otherwise
an absent coordinate exits `5` with that hint
([issue #18](https://github.com/MohammadMD1383/jdx/issues/18)).

The v1 wire is read-only ([issue #19](https://github.com/MohammadMD1383/jdx/issues/19)).
`doctor` is refused with exit code 6. The daemon says to run the same query
without the daemon (`jdx doctor`). HTTP and MCP say to run `jdx doctor` in a
shell, and `GET /v1/doctor` is HTTP 500. `jdx doctor`, and a `doctor` line in
`jdx batch`, still run in the calling process — that is the process that can
see the JDK, caches and sidecar. `ws` and `cache` are not commands on the wire;
a client that sends them is refused as an unknown command, not applied.
`version` and `health` stay: they report the server, not the caller's machine.

Warm text on the wire is always plain (the daemon has no TTY). The one-shot CLI
re-colorizes that text locally when stdout is a terminal and `--no-color` is off —
same gate as cold — so demos match while piped warm stays byte-identical to piped
cold ([issue #17](https://github.com/MohammadMD1383/jdx/issues/17)). `--json` is
never colourised.

## HTTP/JSON API: `jdx serve`

For editor plugins, scripts, notebooks and non-MCP agents:

```bash
jdx serve -w myapp --port 7070
curl 'http://127.0.0.1:7070/v1/members?query=com.example.Service&limit=20'
curl -X POST --data-binary @queries.ndjson http://127.0.0.1:7070/v1/batch
curl http://127.0.0.1:7070/v1/health
```

`GET /v1/<command>?query=…&<flag>=…` exists for every query command, answers are the exact
`--json` envelopes, and the server binds to `127.0.0.1` unless `--bind` says otherwise.
On `show`, `members`, `body`, `usages`, `callers`, `calls`, `hierarchy`,
`implementors`, `signature`, `doc`, `source`, `flow`, `outline`, `samples`, `annotated` and
`resolve`, a `mappings=FILE` parameter
translates a ref typed in another namespace of a mapping file, like CLI `--mappings`, and
`printNamespace=NS` prints the answer's names in another namespace of that file (`--print-namespace`)
(see [Mappings](mappings.md#over-http)). Batch lines take it as a `mappings` entry in `params`
([Mappings](mappings.md#in-batch-lines)).

## Batch: `jdx batch`

Many queries, one process, one index load. Feed one JSON request per line on stdin; get one
envelope per line on stdout:

```console exec
$ echo '{"command":"show","query":"java.util.Map"}' | jdx batch
```

Request lines look like `{"command":"members","query":"…","params":{"limit":"5"}}`; `params`
uses the same names as the CLI flags. A failing query rides in its own envelope and never stops
the stream; the exit code is the highest exit code of any query.

Reference: [Many queries, one process (NDJSON in/out)](https://mohammadmd1383.github.io/jdx/docs/reference/batch/).

## Performance

| Path | Target |
|---|---|
| Cold CLI, simple query | ≤ 250 ms |
| Warm query (daemon or MCP) | ≤ 20 ms |
| Re-run on an unchanged workspace | ~0 (content-hash short-circuit) |

`jdx bench` runs a fixed `load` / `show` / `members` / `search` / `hierarchy` workload
against your classpath and prints each timing next to its target as `ok` or `OVER`.
Those rows are advisory: a slow machine still exits 0. `--include-usages` adds two
usages rows: `usages-cold` times the live scan (target ≤ 3000 ms), and `usages` times
the same query through a throwaway edge cache that is primed once first — the path
`JDX_INDEX_CACHE=1` gives you (target ≤ 150 ms). Your own cache is never touched. Both
rows carry a note in the text table and in JSON, still print `ok` or `OVER`, and the
command still exits 0. Without the flag the output is unchanged.

```bash
jdx bench --iterations 1
jdx bench --include-usages --iterations 1
```

### Edge cache for graph queries (opt-in)

`usages`, `callers`, `calls` and `samples` normally extract reference edges from every
class on every query. Set `JDX_INDEX_CACHE=1` to keep those edges on disk instead. The
first query against a jar (or the JDK) scans it as usual and also writes
`<cache-dir>/index/edges/<id>.edges`. Later queries against the unchanged artifact read
that file rather than inflating and parsing each class:

```bash
export JDX_INDEX_CACHE=1
jdx usages 'java.lang.String#isBlank'   # first run: scans the JDK and writes the cache
jdx usages 'java.lang.String#isBlank'   # later runs: read the cached edges
```

On a test machine (JDK 21, CLI, JDK on the classpath), that `usages` query took
about 2.6 s live, 3.3 s on the first cached run, and 0.95 s after that. The JDK's
edge file is about 30 MB. `callers` gains less, because building the call tree
costs more than the scan does.

- **Indexed reads (format v2, [issue #269](https://github.com/MohammadMD1383/jdx/issues/269)).**
  Each `.edges` file carries a random-access UTF-8 string pool, a sorted `toOwner` target
  index pointing into target-grouped edge buckets, a sorted `throws`/annotation metadata
  index, and cached metadata warnings. Warm `usages`, `callers`, `calls` and `samples`
  binary-search only the target buckets they need instead of decoding every edge in the
  artifact, and `usages <Type>` opens only classes that actually declare `throws` or carry
  annotations for the target. Older v1 `.edges` files are transparently rewritten on the
  next query and swept by `jdx cache gc`.
- **Same answers.** Output with the cache is byte-identical to output without it.
  Differential tests compare cache-off, cold and warm runs.
- **Invalidation.** A cache file is keyed by the jar's real path plus the
  multi-release feature it was read for (`--release`, else the running JDK). For the
  JDK it is keyed by `java.home` plus the runtime version. A file is ignored and
  rewritten when the jar's (or `lib/modules`') size or mtime changes, or when a jdx
  build extracts edges differently. A CRC check, an O(1) section-directory check and
  decode-before-visit validation on every accessed bucket turn a corrupt, truncated or
  malformed file into a rescan, never an error or a partial answer.
- **Never fails a query.** If the cache directory is unwritable or the disk is full,
  the query runs the normal live scan.
- **`hierarchy` too.** With the cache on, `hierarchy --down` also keeps each jar's (and
  the JDK's) direct supertype edges in `<cache-dir>/index/edges/<id>.supers`, with the same key, invalidation and CRC check
  ([issue #242](https://github.com/MohammadMD1383/jdx/issues/242)). Only classes that
  can reach the target through those edges are fully parsed. Classes that cannot be
  loaded, and those below them, keep the live path, so the answer and its warnings do
  not change ([issue #355](https://github.com/MohammadMD1383/jdx/issues/355)). On the test machine,
  `jdx hierarchy java.util.AbstractList --down` (JDK only, 45 subtypes) took about
  3.4 s live, 1.1 s on the first cached run and 0.6 s after that. The JDK's `.supers`
  file is about 2.5 MB.
- **`search` and lambdas.** The same `.supers` file also records each class's kind and the
  functional interfaces of its lambdas
  ([issue #356](https://github.com/MohammadMD1383/jdx/issues/356)). `search` reads kinds
  from it instead of parsing every class whose name matches, and `hierarchy` on an
  interface reads only the classes that hold a matching lambda. A `search` with few
  matches in a jar parses just those; it writes the file only when at least a quarter of
  the jar's classes match. `search --kind method` and `--kind field` still parse every
  class in scope.
- **Nested jars too.** Jar-in-jar libraries (`META-INF/jars/`, `META-INF/jarjar/`,
  `BOOT-INF/lib/`, `WEB-INF/lib/`) get their own `.edges` and `.supers` files
  ([issue #249](https://github.com/MohammadMD1383/jdx/issues/249)). Each is keyed by the
  outer jar's real path, the nested path (`META-INF/jars/a.jar!META-INF/jars/b.jar` when
  nested twice) and the release. Validity comes from the nested jar's own bytes (length
  plus a SHA-256 content stamp), so editing one library inside a mod is a miss for that
  library only. `cache gc` deletes them once the outer jar is gone.
- **Class directories.** A class directory passed as a root (`build/classes/java/main`,
  …) is cached too ([issue #251](https://github.com/MohammadMD1383/jdx/issues/251)). Its
  file is keyed by the directory's real path plus the release, and stamped by a hash over
  the sorted relative path, size and mtime of every `.class` file in it. Adding,
  removing or rewriting any class is a miss and rescans the directory live; other files
  (resources) do not invalidate it. jdx only reads the directory, never writes to it.
- **Cleanup.** `jdx cache clear` deletes the edge and supertype files. `jdx cache gc`
  deletes only the stale ones, both `.edges` and `.supers`: files whose jar (or JDK) is
  gone or changed, whose outer jar or class directory is gone, files from a jdx build
  with another format or extractor, corrupt files and
  abandoned temp files ([issue #232](https://github.com/MohammadMD1383/jdx/issues/232),
  [#246](https://github.com/MohammadMD1383/jdx/issues/246)). `--dry-run` lists
  them without deleting.
- With the daemon or `jdx mcp`, set the variable in the environment that starts the
  server.

#### Minecraft-scale numbers

Baseline measured with jdx 1.8.11 (v1 sequential edge cache) on the vanilla Minecraft
1.21.1 client jar (8,269 classes, 26.8 MB, obfuscated; the public `client.jar` from
Mojang's version manifest), JDK 21, on a shared 8-core Linux box under load, so read
them as an order of magnitude
([issue #263](https://github.com/MohammadMD1383/jdx/issues/263)):

| `jdx bench --include-usages` (median of 3) | with JDK | `--no-jdk` | target |
|---|---|---|---|
| `load` | 708 ms | 771 ms | ≤ 8000 ms |
| `show` | 246 ms | 123 ms | ≤ 250 ms |
| `members` | 243 ms | 130 ms | ≤ 250 ms |
| `search` | 3285 ms | 394 ms | ≤ 250 ms |
| `hierarchy` | 5292 ms | 1371 ms | ≤ 250 ms |
| `usages-cold` (live scan) | 6787 ms | 1376 ms | ≤ 3000 ms |
| `usages` (warm edge cache, v1) | 3224 ms | 845 ms | ≤ 150 ms |

CLI wall time, `jdx usages 'java.util.List#of' --jars client.jar --no-daemon` (JDK on
the classpath, 833 usages, v1 edge cache):

| `JDX_INDEX_CACHE` | wall |
|---|---|
| off | 5.9 s |
| `1`, cold (writes the cache) | 7.9 s |
| `1`, warm | 1.5–1.6 s |

`callers 'java.util.List#of' --depth 2` took 30.7 s off and 23.7 s warm: the call tree,
not the scan, dominates. Output was byte-identical with the cache off and warm for both
commands. The v1 edge files were 6.5 MB for the client jar and 29 MB for the JDK.

With indexed v2 edge files ([issue #269](https://github.com/MohammadMD1383/jdx/issues/269))
and per-process `jrt:/` listing reuse, the JDK `.edges` file shrinks to ~24 MB and warm
`usages` drops roughly 35–45×: on a 15,199-class jar (`kotlin-gradle-plugin-2.4.20`, JDK 21),
warm `usages` fell from `9665 ms` to `216 ms` with the JDK (`4299 ms` → `186 ms` `--no-jdk`);
on a 5,661-class 4-jar bundle (`byte-buddy`, `javaparser-core`, `kotlin-reflect`, `vineflower`),
warm `usages` measured `102 ms` with the JDK (`68 ms` `--no-jdk`, vs `14978 ms` cold) — within
the ≤ 150 ms §15 target. The vanilla Minecraft 1.21.1 table above stays as the v1 baseline.

The same `client.jar` measured on a GitHub runner (`ubuntu-latest`, JDK 21,
`JDX_INDEX_CACHE=1`, warm, `jdx bench --include-usages --iterations 3`). "v2 edges" is
the indexed edge format alone
([issue #356](https://github.com/MohammadMD1383/jdx/issues/356)). "Before" and "class
table" come from one later run, before and after `search` and `hierarchy` learned to
answer from the class table. Runners differ by up to about 2× between runs, so compare
within a run:

| | v2 edges | before | class table | target |
|---|---|---|---|---|
| `usages` | 181 ms | 99 ms | 80 ms | ≤ 150 ms |
| `usages --no-jdk` | 140 ms | 69 ms | 65 ms | ≤ 150 ms |
| `hierarchy` | 725 ms | 450 ms | 110 ms | ≤ 250 ms |
| `hierarchy --no-jdk` | 620 ms | 412 ms | 72 ms | ≤ 250 ms |
| `search` | 3595 ms | 1298 ms | 137 ms | ≤ 250 ms |
| `search --no-jdk` | 422 ms | 214 ms | 84 ms | ≤ 250 ms |

On `kotlin-gradle-plugin-2.4.20-gradle96.jar` (15,199 classes) with the JDK, the later run
took `search` from 2197 ms to 163 ms and `hierarchy` from 590 ms to 105 ms. These are
in-process timings: a one-shot CLI call also pays for JVM start-up and opening the roots,
about 1 s in total for these jars on that runner.

The scale fixture is `minecraft-client.jar` under `~/.gradle/caches/fabric-loom/`
(used when you pass no roots). Gson, from the local Gradle cache, is the everyday
correctness fixture — point `--jars` at it when you want a small jar instead of the
obfuscated client.

Reference: [Benchmark the read path (timings + §15 targets)](https://mohammadmd1383.github.io/jdx/docs/reference/bench/).

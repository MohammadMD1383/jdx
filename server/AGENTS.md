# AGENTS.md — `server/`

Daemon (unix socket) + HTTP/JSON API. Thin adapters over `JdxService` — responses
are `toJson` bytes verbatim, no second shape. `explicitApi()` is on.

## Key files

- `DaemonPaths` — version-stamped socket + pid/log/lock siblings under the OS runtime dir:
  `$XDG_RUNTIME_DIR/jdx/<workspace-hash>-v1.sock` on Linux, `$TMPDIR/jdx-$UID/…` on
  macOS, `%LOCALAPPDATA%/jdx/run/…` on Windows (full table in `docs/PROPOSAL.md`
  §17.1; D-044). A missing `XDG_RUNTIME_DIR` falls back per table, never exit 3.
  Paths past the `sun_path` byte cap (104 macOS, 108 elsewhere) exit 3 with the
  `JDX_RUNTIME_DIR` hint — never a generic bind failure or a silent cold fallback.
- `DaemonServer` — strict 1:1 NDJSON line mapping, per-request idle reset,
  `health` handshake with protocol-version refusal. Holds `<hash>-v1.lock` via
  `FileChannel.tryLock` while serving (concurrent `start` fails fast naming the
  holder); releases it on `stop` so a killed daemon restarts clean.
  `DaemonIdle` — 5-minute idle shutdown (`--idle`, `0` disables);
  `parseIdleDuration` never throws. `stop` validates the pid file owns a
  `daemon run` child before signalling (never kills a reused pid) and escalates
  `destroy()` to `destroyForcibly()`.
- `DaemonDispatch` — resolves roots, serialises outcomes; all 20 read commands to
  `JdxService` (`indexedArtifacts`/`indexedBytes` are the opt-in edge cache's
  size from the `indexStats` supplier, issue #236; `indexMode=live-roots-first`
  stays — queries still read live roots; issue #4 labels a bare 0).
- `HttpServer` — JDK builtin only: `GET /v1/<command>`, `POST /v1/batch` (NDJSON),
  `GET /v1/health`; `?workspace=` per-call override; localhost by default; blocks
  until interrupted (no idle shutdown, unlike the daemon).

## Rules

- Talk to unix sockets with `ByteBuffer` reads/writes only (`Socket.socket()`
  streams support INET alone — `UnsupportedOperationException` on UNIX channels;
  client read timeout via `Selector`, blocking reads on server threads). When a
  never-throws wrapper fails everywhere at once, suspect its shared primitive first.
- Malformed/unknown requests stay transport-owned envelopes. The v1 wire stays
  read-only (issue #19): `doctor` is refused with exit 6 and a message that says
  to run the same query without the daemon (`jdx doctor`); HTTP maps that exit
  to status 500 and says to run `jdx doctor` in a shell; `ws`/`cache` are absent
  from the wire on purpose. The daemon never fetches
  (issue #18): stored `--repo` mirrors are inert; an unresolvable stored `--coord`
  exits 5 naming cold `--fetch` priming (or explicit `--jars`), never "Re-run with
  --fetch" as if the warm query itself could download.
- Warm text (`warmText=true`) is always plain (`color=false`) — the daemon has no
  TTY. Client-side re-color lives in the CLI adapter only (`DaemonClient`, issue
  #17); this module must not inject ANSI. Piped warm == piped cold byte-identical.

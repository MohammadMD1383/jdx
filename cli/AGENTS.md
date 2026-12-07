# AGENTS.md — `cli/`

Clikt commands + text/JSON renderers + `DaemonClient`. **Thin adapter: no behaviour
here** — flags parse, `JdxService` answers, renderers print, exit codes map. (No
`explicitApi()`: 99 Clikt-wiring violations with no Kotlin consumers; the contract
is the CLI surface, pinned by help/parity goldens.)

## Key files

- `JdxCli` — root; `--json`/`-w`/`--no-daemon` accepted before *or* after the
  subcommand (dual position). `runCli` / `ShellExpandedValueOption` — pre-Clikt
  check for shell-expanded `--jars`/`--src` globs (issue #86: exit 3 with a
  quote-the-glob hint instead of Clikt's bare "unexpected extra arguments").
  `commands/ReadCommandSupport` — shared roots resolution + budget validation;
  text `finish` peels `warning …` lines onto stderr (capped per code, issue #86)
  so stdout stays the answer; `--json` keeps the full envelope `warnings` array.
  `render/HelpSheet` — the single `HELP_ROWS` table feeding `jdx help` and
  `jdx help --agent` (they cannot drift).
- `DaemonClient` — forwards `--json` queries to the running daemon, degrades to
  in-process when down; explicit roots, unnamed workspaces, and usage errors stay
  cold; `--no-daemon` forces in-process. Warm text comes server-rendered (always
  plain on the wire — the daemon has no TTY; answer-only `"text"`, warnings from
  the envelope printed on stderr like cold text). The CLI re-colorizes that plain
  text locally when `serveWarmIfReady(…, color=true)` (same TTY/`--no-color` gate
  as cold — issue #17); piped warm stays byte-identical to the wire. `--json`
  bytes are untouched by budgets or colour.
- `bench/BenchRunner` + `render/BenchSheet` — fixed workload, median of iterations,
  advisory targets (never gate). The `usages` row stays out unless `--include-usages`
  (issue #11): that row times `JdxService.usages` (live scan, no indexed path yet)
  and is labelled `no indexed path yet (live scan)` in text and JSON. Default
  output omits the row, so it stays byte-identical. Scale fixture is
  `minecraft-client.jar` under `~/.gradle/caches/fabric-loom/`; gson is the
  everyday fixture. `service/DoctorService` — injectable probes
  (workspace store, socket health, AppCDS archive + fat jar paths) so tests never
  touch the real home; `javap` probing covers `$JAVA_HOME/bin` and Windows
  `.exe`/`.cmd`/`.bat` (`osName` seam); the `appcds` row is stat-only
  (size + mtime vs the fat jar, WARN-only, never FAIL). `service/UpgradeService` — pure-Java `tar.gz` extraction first
  (external `tar` is the fallback), `.exe`-aware launcher check.
  `service/SetupService` — agent wiring (`jdx setup --agent opencode|claude-code|cursor|kilo|cline|codex|copilot|antigravity|windsurf|aider
  --scope project|system`): JSONC-tolerant `mcp.jdx` (v1) + `mcp.servers.jdx`
  (v2, `enabled` → `disabled`) merge into `opencode.json[c]` (project walk-up,
  else `~/.config/opencode`); `mcpServers.jdx` (`{"command": "jdx", "args":
  ["mcp"]}`, the `claude mcp add jdx -- jdx mcp` equivalent) merges into
  `.mcp.json` (project walk-up) or `~/.claude.json` (system); Cursor (same
  `mcpServers.jdx` shape, verified against `cursor-agent 2026.09.26-dd393fe`:
  `agent mcp list` reads `.cursor/mcp.json`/`~/.cursor/mcp.json`) merges into
  `.cursor/mcp.json` (project walk-up) or `~/.cursor/mcp.json` (system); Kilo Code
  (OpenCode fork, same `mcp` map shape) single `mcp.jdx` merge into
  `kilo.json[c]` (project walk-up preferring `.kilo/`, else `~/.config/kilo`;
  fresh files carry no `$schema`); Cline single `mcpServers.jdx` merge in the
  nested `transport` shape (`{"transport": {"type": "stdio", "command": "jdx",
  "args": ["mcp"]}}`, the `cline mcp add jdx -- jdx mcp` equivalent) into the
  single global `~/.cline/data/settings/cline_mcp_settings.json` for BOTH
  scopes — verified against the real install (cline CLI 3.0.65 +
  extension 4.1.21 binaries: `resolveMcpSettingsPath`, no project-level MCP
  file exists, cline/cline#2418 open), so a project-scoped run reports the
  global path; the probe also accepts the legacy flat `command`/`args` shape;
  Codex CLI `[mcp_servers.jdx]`
  (`command = "jdx"`, `args = ["mcp"]`, the `codex mcp add jdx -- jdx mcp`
  equivalent, verified against `codex-cli 0.157.1`) merges line-based into
  `.codex/config.toml` (project walk-up) or `$CODEX_HOME/config.toml`
  (else `~/.codex/config.toml`); GitHub Copilot CLI `mcpServers.jdx`
  (`{"type": "local", "command": "jdx", "args": ["mcp"]}`, the
  `copilot mcp add jdx -- jdx mcp` equivalent, verified against
  `GitHub Copilot CLI 1.0.88`) merges into `.mcp.json` (project walk-up,
  `.github/mcp.json` as fallback) or `$COPILOT_HOME/mcp-config.json`
  (else `~/.copilot/mcp-config.json`; `type: stdio` probes true, installs
  write `local`); Antigravity `mcpServers.jdx` (same `{"command": "jdx",
  "args": ["mcp"]}` shape, the `agy mcp add jdx -- jdx mcp` equivalent,
  verified against `agy` 1.3.0: `agy mcp list` reads the user-level file)
  merges into `.agents/mcp_config.json` (project walk-up) or
  `~/.gemini/config/mcp_config.json` (system; the `disabled` flag the real
  CLI writes probes true); Windsurf / Devin Local `mcpServers.jdx` (same
  shape, the `devin mcp add -s project jdx -- jdx mcp` equivalent per
  https://docs.devin.ai/cli/extensibility/mcp/configuration) merges into
  `.devin/mcp_config.json` (project walk-up) or `~/.config/devin/mcp_config.json`
  (system; gitignored `.devin/mcp_config.local.json` is never a write target);
  Aider / AiderDesk `mcpServers.jdx` (same shape — core Aider has no MCP client,
  so this wires AiderDesk as the closest equivalent per
  https://aiderdesk.dev/docs/agent-mode/mcp-servers) merges into
  `.aider-desk/mcp-servers.json` (project walk-up) or
  `$AIDER_DESK_HOME_DIR/mcp-servers.json` (else `~/.aider-desk/mcp-servers.json`);
  idempotent no-op re-runs, `--check`/`--remove`;
  `parseOpencodeVersion`/`probeOpencodeVersion` classify the installed OpenCode
  line (`opencode` then legacy `opencode2`; v1 = `1.x`, v2 =
  `0.0.0-next/beta/dev-*` or `2.x`, never a guess);
  `probeClaudeVersion`/`describeClaudeVersion` report `claude --version`
  presence; `probeCursorVersion`/`describeCursorVersion` report
  `cursor-agent --version` presence (`agent` shim fallback);
  `probeCodexVersion`/`describeCodexVersion` report `codex --version`
  presence;   `probeCopilotVersion`/`describeCopilotVersion` report
  `copilot --version` presence;
  `probeAntigravityVersion`/`describeAntigravityVersion` report
  `agy --version` presence;
  `probeWindsurfVersion`/`describeWindsurfVersion` report
  `devin --version` presence;
  `probeAiderVersion`/`describeAiderVersion` report
  `aiderdesk --version` presence (`isJdxCommand` accepts Windows shims `jdx.exe`/`.cmd`/`.bat` and
  backslash paths on every host, so `--check`/`doctor` stay true on Windows);
  every `describe*Version` path runs the probe raw through
  `sanitizeVersionRawForDisplay` (issue #84: first non-blank line, ANSI/controls
  stripped, whitespace collapsed, capped at `VERSION_RAW_DISPLAY_MAX`) so the
  text `detected:` line stays one line — JSON `*Raw` fields keep the full probe;
  `doctor` reuses all probes for the setup row.
  Agent-config home (and doctor's `userHome` base) resolves via
  `JdxPaths.userHome`: `$JDX_SETUP_HOME` > `$HOME` > `$USERPROFILE` > JVM
  `user.home` (issue #85 — OpenJDK on Linux ignores `$HOME` for `user.home`,
  so a sandboxed `HOME=… jdx setup` must not write into the passwd home).
  Tests pin userHome/projectDir to temp dirs, never the real home
  (Codex tests additionally pin `$CODEX_HOME` via the `codexHome` ctor arg,
  Copilot tests pin `$COPILOT_HOME` via the `copilotHome` ctor arg).
- `parity/AdapterParityTest` — the §9 contract: CLI `--json` == MCP == HTTP bytes
  over all 24 read commands + failure branches + a hostile-property case.
- `commands/MappingsCommand` (`jdx mappings`, issue #230) runs in-process: no
  roots and no daemon forwarding (the file is read where the CLI runs). The same
  lookup is on the wire and MCP as `mappings` / `jdx_mappings` (#227). It
  prints `MappingService` outcomes and peels warnings to stderr.
- `commands/DiffCommand` is the one query with no `RootsSpec`, no `--jars`/`-w`/`--no-jdk`
  and **no `--no-daemon`**: a diff names its own two artifacts, and a warm daemon holds
  nothing a two-artifact comparison can reuse (nor a way to carry a `--fail-on` verdict
  back over the v1 wire, which only carries an exit code as an error). A flag that does
  nothing is a lie, so the flag is *absent*, not inert: `jdx --no-daemon diff a b`
  parses, `jdx diff --no-daemon a b` does not. The daemon still *serves* `diff` (MCP
  `jdx_diff`, `GET /v1/diff`) — the CLI just does not forward to it.

## Rules

- `--brief`/`--max-lines` are text-only (`members`/`outline`); `--json` bytes are
  identical with or without them. `--brief --with-doc` and `--max-lines < 0` exit 3.
  Issue #26 annotation-use spelling on the CLI omits the leading `@`
  (`Type(k=v)`): Clikt reserves `@file` for argfiles; MCP/daemon accept `@Type(k=v)`.
  `jdx annotated` is the dedicated entry (recipes + no `--kind`); same listing as
  `usages --kind annotation`. `--where` prefers the structured `AnnotationValue`
  AST and merges annotation-element defaults for omitted bytecode values
  (matching only — printed `@use` stays explicit).
- Batch: NDJSON in, one envelope per line, per-query failures never abort the
  stream, exit = max query exit. Empty batch exits 3, malformed lines exit 6.
- Command tests must inject `InMemoryWorkspaceStore()` — never the real-home store
  (ambient `active-workspace` files silently re-root assertions). Thread throwing
  terminators through group builders in tests, or failure paths kill the worker JVM.

## Gotchas (distilled)

- Fakes must use honest outcome constructors (`notFound`/`ambiguous`, not `generic`
  for 1/2) — total adapters render fake-construction throws as exit-6 lines.
- Assert envelope-field absence via byte-identity with the field-off serialisation,
  never substring (result payloads may name the same fields).
- kotest block matchers can silently drop message lambdas — read the overload list
  before "fixing" an unused-expression warning (`requireNotNull` keeps lazy
  messages + smart-casts).
- `git diff` every edit before building; anchors appear verbatim in both strings.

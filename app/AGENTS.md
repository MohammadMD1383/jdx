# AGENTS.md — `app/`

Fat-jar assembly + the `jdx` launchers (POSIX + Windows) + AppCDS archive.

## Key files

- `src/main/scripts/jdx` — POSIX launcher: resolves the JDK (`JAVA_HOME` → `java` on `PATH` →
  `/usr/libexec/java_home` on macOS → `/usr/lib/jvm/default` or `$JDX_JVM_DEFAULT_DIR`; one human-readable line + exit 6 when unusable, never
  assumes `JAVA_HOME`), applies one-shot flags
  (`-TieredStopAtLevel=1`, serial GC, `-Xshare:auto`, `-Xlog:cds=off`), passes
  `-XX:SharedArchiveFile=<fixed jdx.jsa path>` only when the archive exists next
  to the fat jar (missing/stale degrades silently to a plain run, never fatal —
  CDS diagnostics stay off so the mismatch never prints as `[error]` noise).
  More than one `jdx-*-all.jar` is an ambiguous install: exit 6 naming every
  jar (never a first-glob-wins guess, which once reported the wrong version).
  The `java -version` probe takes the **first line containing `version "`**, never
  line 1 — `JAVA_TOOL_OPTIONS`/`_JAVA_OPTIONS`/`JDK_JAVA_OPTIONS` print a
  `Picked up ...` banner first, which used to cost every command exit 6 (#88);
  the no-version error likewise names the first non-banner line.
  `$JDX_JAVA_HOME_HELPER` overrides the macOS helper path (test seam).
  Installer scripts use no `--` anywhere: BSD mkdir/cp/chmod reject it.
- `src/main/scripts/jdx.bat` (+ `jdx.ps1`) — Windows launchers (#46): same
  contract as the POSIX script (same flags in the same stale-safe order, same
  exit-6 failures, fat jar + `jdx.jsa` resolved relative to the script dir,
  same ambiguous-install refusal on multiple `jdx-*-all.jar`).
  JDK discovery is `%JAVA_HOME%\bin\java.exe` (loud error when set-but-broken,
  never a silent fall-through) → `where java.exe` → registry
  (`JavaSoft` / `Adoptium` `JavaHome` values) → `%ProgramFiles%\Java` (+
  `ProgramFiles(x86)`) probes; minimum Java 21 with legacy `1.x` mapping.
  Version gate (#88): `findstr /i version` drops the `Picked up ...` banners and
  the token-3 must be **quoted** (`if not "%%v"=="%%~v"`) — a banner whose value
  merely contains the word "version" can never supply the version. `jdx.ps1`'s
  regex already scans the whole output, not line 1, so it needs no change.
  `jdx.bat` is the default entry point (no execution-policy step); `jdx.ps1`
  is the PowerShell twin. The `.bat` is committed CRLF (`*.bat text eol=crlf`).
- `build.gradle.kts` — `generateCdsClassList` + `createCdsArchive` (incremental,
  config-cache safe: plain-`File` captures only), wired into `installDist`.
  `buildJavaExe` probes `bin/java.exe` first so CDS training runs on a Windows
  host; `installDist` ships all three launchers (`build/jdx[.bat|.ps1]`).
  `fatJar` evicts superseded `jdx-*-all.jar` siblings after writing its own, so
  a versioned `-PjdxVersion` build can never leave a stale jar behind for the
  launcher glob to pick.

## Rules

- Train AppCDS from a **single** run with the broadest class set — never merge
  `DumpLoadedClassList` outputs (lambda-proxy `id:` suffixes are run-specific;
  merged lists break `-Xshare:dump` with `Duplicated ID`).
- `install.sh` (repo root) stays per-user: refuses root, refuses to clobber an
  unrelated `jdx` without `--force`. No `.jsa` linking needed (the launcher
  resolves jar + archive from its own resolved path, so the archive travels
  automatically); a missing archive prints a note only, with `jdx doctor`
  (appcds row) as the source of truth. Windows twin: `install.ps1` (issue #92)
  writes a `jdx.cmd` forwarder into `%USERPROFILE%\.local\bin` (no symlink —
  Developer Mode is not assumed), warns (does not refuse) when elevated, refuses
  to clobber without `-Force`; pinned by `InstallPs1Test` under `pwsh`.
- Releases: pushing tag `vX.Y.Z` on `main` runs `.github/workflows/release.yml`
  as a three-OS matrix (Windows builds via `gradlew.bat`, each leg smokes its
  own launcher), publishing per-OS `jdx-<version>-<os>.{tar.gz,zip}` + `.sha256`
  (plus bare Linux aliases for the `install-release.sh` / `jdx upgrade` default
  URLs) with a per-leg `jdx.jsa` trained on that runner. The Linux leg also
  packs `jdx-mcp-<version>.mcpb` (+ `.sha256`) and a stamped
  `jdx-mcp-<version>.server.json` (`scripts/pack-mcpb.py`); that job does not
  run `mcp-publisher`. Pull requests pack and validate the same bundle in
  `.github/workflows/mcpb.yml` and upload nothing. Releases are unsigned
  (SmartScreen/Gatekeeper unblock notes in `docs/PROPOSAL.md` §17.2). The remote
  installer `install-release.sh` (repo root) follows the same per-user rules as
  `install.sh`, accepts `.tar.gz` and `.zip` through `--tarball`, and is pinned
  by `InstallReleaseScriptTest` for both extensions. Windows remote installer:
  `install-release.ps1` fetches `jdx-<version>-windows.zip`, unpacks into
  `%LOCALAPPDATA%\Programs\jdx`, writes `.jdx-release`, and adds the install
  dir to the user PATH (optional `-BinDir` shim); pinned by
  `InstallReleasePs1Test` under `pwsh` (skips when `pwsh` is absent). Both
  `.ps1` installers stay **ASCII-only** (no UTF-8-without-BOM): Windows
  PowerShell 5.1 is the `irm | iex` / `shell: powershell` host and mis-parses
  em dashes as broken string literals.
- Arch package `jdx-bin` (issue #316): `packaging/aur/{PKGBUILD,.SRCINFO}` are
  generated by `scripts/update-aur-package.sh` (edit the script, never the
  files; pinned by `AurPackageScriptTest`). `UpgradeService.isArchPackageInstall`
  matches the PKGBUILD's `/usr/share/jdx/libs/` path: change both together.
  `release.yml`'s `aur` job pushes to the AUR only when `AUR_SSH_PRIVATE_KEY` is
  set, against the host key pinned in `packaging/aur/known_hosts`.
- Launcher behaviour is pinned by present/absent exec-args tests — flag order
  (`-Xshare:auto` before `-XX:SharedArchiveFile`) is what makes stale archives
  degrade instead of fail — and by present/absent option-banner tests (#88): the
  stub JDK emulates `Picked up <VAR>: ...`, so each of the three option
  variables is exercised through the real launcher (plus a real-JVM repro and a
  Windows-CI `.bat` smoke). The Windows launchers carry the same pin
  (`WindowsLauncherScriptTest`): tier-1 pins the `.bat` statically (no cmd.exe
  on a Linux host); tier-2 execs `jdx.ps1` for real under pwsh against a stub
  `bin/java.exe` on any host, and execs the real `jdx.bat` on Windows CI (#52).

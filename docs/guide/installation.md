# Installation

jdx installs per user with one command, needs only a Java 21+ runtime, and runs on Linux, macOS and Windows.

## Requirements

- **JDK 21 or later.** jdx finds it through `JAVA_HOME`, then `java` on `PATH`, then the usual
  platform locations (`/usr/libexec/java_home` on macOS, the registry and `%ProgramFiles%\Java`
  on Windows). If none works it prints one line saying what to set.
- No root or administrator rights. jdx refuses to install as root.

## Install the latest release

### Linux and macOS

```bash
curl -fsSL https://raw.githubusercontent.com/MohammadMD1383/jdx/main/install-release.sh | bash
```

This downloads the latest release from
[GitHub Releases](https://github.com/MohammadMD1383/jdx/releases), installs it into
`~/.local/share/jdx` and links `~/.local/bin/jdx`. Make sure `~/.local/bin` is on your `PATH`.

Installer options (pass them after `bash -s --`):

| Option | Effect |
|---|---|
| `--version v1.2.0` | Install a specific release tag instead of the latest |
| `--dir <path>` | Install directory (default `~/.local/share/jdx`) |
| `--bin-dir <path>` | Where the `jdx` link goes (default `~/.local/bin`) |
| `--force` | Replace an unrelated `jdx` already on `PATH` |
| `--tarball <file>` | Install from a downloaded `.tar.gz` or `.zip` (offline installs) |

The same settings are available as environment variables: `JDX_VERSION`, `JDX_INSTALL_DIR`,
`JDX_BIN_DIR`, `JDX_TARBALL`.

### Homebrew (macOS and Linux)

The jdx repository is its own Homebrew tap. The formula installs the release bundle that
`install-release.sh` uses into Homebrew's prefix and pins it to Homebrew's `openjdk@21`, so you do not need a
JDK of your own:

```bash
brew tap mohammadmd1383/jdx https://github.com/MohammadMD1383/jdx
brew trust mohammadmd1383/jdx   # Homebrew 7+ only loads trusted third-party taps
brew install mohammadmd1383/jdx/jdx
```

Homebrew 7 and later refuse to load a formula from a tap you have not trusted
(`Refusing to load formula ... from untrusted tap`); `brew trust mohammadmd1383/jdx` fixes that.
On older Homebrew the `brew trust` command does not exist, so skip that line.

Upgrade with `brew upgrade jdx`. The release workflow bumps the formula on `main` as soon as
each release is published, then CI audits, installs and tests the bumped formula on macOS. `jdx upgrade` does not touch a Homebrew install; it tells you to run
`brew upgrade jdx` instead.

### Arch Linux

The repository carries a `PKGBUILD` for the package `jdx-bin`, which installs the release bundle
under `/usr/share/jdx` and links `/usr/bin/jdx`. The package is not on the AUR yet
([issue #316](https://github.com/MohammadMD1383/jdx/issues/316)), so build it from a checkout as
your normal user:

```bash
git clone https://github.com/MohammadMD1383/jdx
cd jdx/packaging/aur
makepkg -si
```

It needs the `base-devel` packages and depends on `java-runtime>=21`. If several Java versions
are installed, select 21 or later with `archlinux-java set`.

The release workflow bumps the `PKGBUILD` on `main` after each release, so to upgrade, run
`git pull` and `makepkg -si` again. `jdx upgrade` does not touch a pacman install; it tells you
how to upgrade the package instead. Remove it with `sudo pacman -R jdx-bin`.

### Windows

```powershell
irm https://raw.githubusercontent.com/MohammadMD1383/jdx/main/install-release.ps1 | iex
```

This downloads the `jdx-<version>-windows.zip` asset, installs it into
`%LOCALAPPDATA%\Programs\jdx`, and adds that directory to the user `PATH` so
`jdx` resolves via `jdx.bat`. No Administrator rights are needed (an elevated
shell still installs per-user into `LOCALAPPDATA`, never into Program Files).
Offline / pinned installs:

```powershell
./install-release.ps1 -Version v1.2.0
./install-release.ps1 -Tarball .\jdx-1.2.0-windows.zip
```

| Option | Effect |
|---|---|
| `-Version v1.2.0` | Install a specific release tag instead of the latest |
| `-Dir <path>` | Install directory (default `%LOCALAPPDATA%\Programs\jdx`) |
| `-BinDir <path>` | Optional separate shim directory (writes `jdx.cmd`; default is `-Dir` on `PATH`) |
| `-Force` | Replace an unrelated `jdx.cmd` shim |
| `-Tarball <file>` | Install from a downloaded `.zip` (offline installs) |

Env overrides match the POSIX installer (`JDX_VERSION`, `JDX_INSTALL_DIR`,
`JDX_BIN_DIR`, `JDX_TARBALL`). Set `JDX_SKIP_USER_PATH=1` to skip the persistent
user-`PATH` mutation (tests / CI).

Every release ships per-OS bundles — `jdx-<version>-<os>.tar.gz` and `.zip` for `linux`,
`macos` and `windows`, each with a `.sha256` checksum and a startup-time archive trained on that
OS. It also ships one MCP Bundle, `jdx-mcp-<version>.mcpb`, described below.

### Native binary (optional)

Releases also carry a native build of jdx, one executable that starts without a JVM:
`jdx-native-<version>-linux-x64.tar.gz` and `jdx-native-<version>-macos-arm64.tar.gz`, each with
a `.sha256`. Unpack it and put `jdx` on your `PATH`:

```bash
tar -xzf jdx-native-<version>-linux-x64.tar.gz jdx
mv jdx ~/.local/bin/
```

It gives the same answers as the ordinary build, with these differences:

- It finds a JDK 21+ the same way, but only to read the JDK's classes. Without one, add
  `--no-jdk` to query jars alone; multi-release jars are then read as Java 25 unless you pass
  `--release N`.
- It cannot load the Kotlin compiler, so it does not read `.kt` files exactly. `body` and
  `source` show the reconstruction with a `KOTLIN_COMPILER_UNAVAILABLE` warning, and `doc` on a
  Kotlin symbol exits `1`. `jdx body --kotlin-mode lexer` still works.
- `jdx upgrade` does not replace it. Download the newer asset instead.

Use the ordinary build if you read Kotlin sources, or if you are on Windows or another
architecture.

Releases are not code-signed, so Windows SmartScreen and macOS Gatekeeper warn on first run.
Clear the warning with `Unblock-File jdx.bat` (PowerShell) or
`xattr -d com.apple.quarantine <install-dir>/jdx` (macOS).

## MCP Bundle

Clients that install an [MCP Bundle](https://github.com/modelcontextprotocol/mcpb) (a `.mcpb`
file) can load jdx from the release asset
`jdx-mcp-<version>.mcpb` on [GitHub Releases](https://github.com/MohammadMD1383/jdx/releases).
The bundle carries the POSIX launcher, the Windows launchers, the fat jar, and the startup
archive, laid out so the host starts `bin/jdx` with argument `mcp` over stdio, and
`bin/jdx.bat` with argument `mcp` on Windows.

Install a Java 21 or later runtime and leave it on `PATH` or in `JAVA_HOME`. jdx finds that
runtime the same way the [requirements](#requirements) above describe.

The server still reads a stored workspace. Create one with `jdx ws create` before asking
about a jar. Wiring for clients that launch a command instead of a bundle is in
[An MCP server for Java and Kotlin bytecode](java-mcp-server.md).

The [Official MCP Registry](https://registry.modelcontextprotocol.io) entry is
`io.github.MohammadMD1383/jdx` (`server.json` in the repository). It points at that release
asset. A maintainer publishes the entry after the release exists; the steps are in
[the release section of the design spec](../PROPOSAL.md#172-release-assets-and-signing-issue-48).

## Verify

```bash
jdx version
jdx doctor
```

`jdx doctor` prints one `ok` / `warn` / `fail` row per check: JDK, `javap`, cache, config,
index, Kotlin module, startup archive, daemon, workspace and agent setup. It exits `6` when a
check fails, so scripts can gate on it.

Reference: [Print the jdx version](https://mohammadmd1383.github.io/jdx/docs/reference/version/).

## Upgrade

Release installs update themselves (Homebrew installs: `brew upgrade jdx`; Arch
package: [rebuild it](#arch-linux)):

```bash
jdx upgrade --check     # is there a newer release?
jdx upgrade             # install it
jdx upgrade --version v1.2.0
```

Reference: [Self-update from GitHub Releases](https://mohammadmd1383.github.io/jdx/docs/reference/upgrade/).
See the [changelog](https://mohammadmd1383.github.io/jdx/changelog/) for what changed.

## Build from source

```bash
git clone https://github.com/MohammadMD1383/jdx && cd jdx
./gradlew :app:installDist && ./install.sh
```

On Windows (from a checkout):

```powershell
.\gradlew.bat :app:installDist
.\install.ps1
```

The Gradle wrapper is the only build entry point — no system Gradle or Maven is needed. See
[how to contribute](../../CONTRIBUTING.md) for the development loop.

## Uninstall

Optionally wipe the regenerable index cache first, then delete the install directory and the
link (defaults shown):

```bash
# Linux / macOS
jdx cache clear
rm -rf ~/.local/share/jdx ~/.local/bin/jdx
```

```powershell
# Windows
jdx cache clear
Remove-Item -Recurse -Force "$env:LOCALAPPDATA\Programs\jdx"
# then remove that directory from the user PATH if you added it via install-release.ps1
```

## Next

Run the [quickstart](quickstart.md), then [connect your AI agent](ai-agents.md).

# Look up names in Tiny and ProGuard mapping files

Turn an obfuscated or intermediary Minecraft name (`class_1297`, `method_5773`, `bsr`) into its Yarn or Mojang name, or the other way round, with `jdx mappings` and the mapping file you already have.

## Quick answer

```bash
jdx mappings class_1297 --mappings mappings.tiny
jdx mappings 'net.minecraft.entity.Entity#tick' --mappings mappings.tiny
jdx mappings method_5773 --mappings mappings.tiny --to named
jdx mappings bsr --mappings client.txt --from obfuscated
```

`jdx mappings` reads one mapping file and prints the name in every namespace the file declares. It needs no classpath and no jar, and it never uses the network. It needs JDK 21 or later; install it with the [one-line installer](installation.md).

The docs build has no mapping file, so the examples on this page are bash blocks and are not executed. The output below was produced with Yarn 1.21.1+build.3 (`mappings/mappings.tiny` inside the `-mergedv2` jar) and the Mojang 1.21.1 client mappings.

## Which formats

| Format | First line | Namespaces |
|---|---|---|
| Tiny v2 (Yarn, Fabric intermediary) | `tiny 2 0 official intermediary named` (tab-separated) | as declared in the header |
| Tiny v1 (older Yarn and intermediary files) | `v1 official intermediary named` (tab-separated) | as declared in the header |
| ProGuard (Mojang `client.txt` / `server.txt`, R8, ProGuard) | `a.b.C -> x:` | `original`, `obfuscated` |
| SRG (older Forge / MCP `joined.srg`, also XSRG) | `CL: a net/minecraft/world/Entity` (or `PK:` / `FD:` / `MD:`) | `obf`, `srg` |
| TSRG v1 (Forge / MCPConfig `joined.tsrg`) | `a net/minecraft/world/Entity`, then tab-indented member rows | `obf`, `srg` |
| TSRG v2 (MCPConfig, NeoForge) | `tsrg2 obf srg id` | as declared in the header |

The format is detected from the first line. Pass the `.tiny` file itself: unzip `mappings/mappings.tiny` from a Yarn jar first. Classes, fields and methods are read. Tiny parameter, local-variable and comment rows are not, and neither are ProGuard inline frames (a method row qualified with another class), SRG `PK:` package rows, TSRG package rows or TSRG v2 parameter and `static` rows. SRG and TSRG v1 field rows carry no type, so a field from them has `descriptor: null` in `--json`; TSRG v2 matches are headed by the last namespace other than `id` (usually `srg`).

```bash
jdx mappings func_70071_h_ --mappings joined.srg
```

```text
mappings matching 'func_70071_h_'
method net.minecraft.world.Entity#func_70071_h_()
  obf  a#a()
  srg  net.minecraft.world.Entity#func_70071_h_()
source: joined.srg (srg: obf, srg)
```

The SRG and TSRG readers were added in [#261](https://github.com/MohammadMD1383/jdx/issues/261); the example above uses a small hand-written file.

## Intermediary to named

```bash
jdx mappings class_1297 --mappings mappings.tiny
```

```text
mappings matching 'class_1297'
class net.minecraft.entity.Entity
  official      bsr
  intermediary  net.minecraft.class_1297
  named         net.minecraft.entity.Entity
source: mappings.tiny (tiny v2: official, intermediary, named)
```

Each match is headed by its name in the last namespace (usually `named`); ProGuard matches are headed by `original`. When the file gives no name in that namespace, the nearest earlier namespace that has one is used. A namespace with no name prints `-` (and `null` in `--json`). jdx does not fill one in.

## Members

`Class#member` lists every overload with that name, in every namespace. Parameter types are rewritten into each namespace too:

```bash
jdx mappings 'net.minecraft.entity.Entity#tick' --mappings mappings.tiny
```

```text
mappings matching 'net.minecraft.entity.Entity#tick'
method net.minecraft.entity.Entity#tick()
  official      bsr#l()
  intermediary  net.minecraft.class_1297#method_5773()
  named         net.minecraft.entity.Entity#tick()
source: mappings.tiny (tiny v2: official, intermediary, named)
```

Each line is a canonical jdx ref, so the named one can go straight to `jdx body` or `jdx callers` against a Loom-mapped jar. A parameter list in the query (`#tick(...)`) is ignored: every overload with that name is listed. `--json` adds each namespace's JVM descriptor.

## What to type

| Query | Matches |
|---|---|
| `net.minecraft.class_1297`, `net/minecraft/class_1297` | a class by full name, in any namespace |
| `a.b.Outer$Inner` | a nested class (`$` separates nesting) |
| `a.b.C#name`, `a.b.C::name` | fields and methods named `name` in that class |
| `class_1297`, `method_5773`, `tick` | classes whose simple name matches, plus fields and methods with that name |

`--from NS` matches only in that namespace, which is useful for short obfuscated names such as `a` that occur everywhere. `--to NS` prints only that namespace:

```bash
jdx mappings method_5773 --mappings mappings.tiny --to named
```

```text
mappings matching 'method_5773'
method net.minecraft.entity.Entity#tick()
  named  net.minecraft.entity.Entity#tick()
source: mappings.tiny (tiny v2: official, intermediary, named)
```

## Mojang (ProGuard) mappings

```bash
jdx mappings bsr --mappings client.txt --from obfuscated
```

```text
mappings matching 'bsr'
class net.minecraft.world.entity.Entity
  original    net.minecraft.world.entity.Entity
  obfuscated  bsr
source: client.txt (proguard: original, obfuscated)
```

## Output, limits and exit codes

Matches are sorted (classes, then fields, then methods), capped at `--limit` (50), and the footer says how to see the rest. `--json` returns the standard envelope with `result.file`, `result.format`, `result.namespaces` and `result.matches[]` (`kind`, `ref`, and per namespace `name` and `descriptor`). A line that cannot be read is skipped with a `MAPPING_LINE_SKIPPED` warning naming the line number, and the rest of the file is still read.

| Exit | When |
|---|---|
| `0` | at least one match |
| `1` | nothing matched |
| `3` | usage error: no such file, unknown `--from` / `--to` namespace, negative `--limit` |
| `5` | the file is not UTF-8 text, or not a Tiny v1, Tiny v2, ProGuard, SRG or TSRG file |

## From an agent or over HTTP

The same lookup is the MCP tool `jdx_mappings` and the wire command `mappings` ([#227](https://github.com/MohammadMD1383/jdx/issues/227)). The file goes in the `mappings` parameter, and the answer is byte-identical to `jdx mappings --json`:

```json
{"name": "jdx_mappings", "arguments": {"query": "class_1297", "mappings": "/home/me/mappings.tiny", "to": "named"}}
```

```bash
curl 'http://127.0.0.1:7070/v1/mappings?query=class_1297&mappings=/home/me/mappings.tiny'
```

`from`, `to` and `limit` work like the CLI flags. The path is read on the server's machine, and a relative path resolves against the server's working directory, so pass an absolute one. Like `jdx_diff`, it needs no workspace and takes no `jars`, `coord` or `discover`.

## Query a jar with names from another namespace

`jdx show` and `jdx members` take `--mappings FILE` ([#264](https://github.com/MohammadMD1383/jdx/issues/264)). Type the class in whichever namespace you know, and jdx finds it in a jar that uses another one. For example, a Yarn name against an intermediary jar:

```bash
jdx show net.minecraft.entity.Entity --jars minecraft-intermediary.jar --mappings mappings.tiny
```

```text
mapped: net.minecraft.entity.Entity (named) -> net.minecraft.class_1297 (intermediary) via mappings.tiny (tiny v2)
class net.minecraft.class_1297
...
```

The rule is to accept any spelling and print the jar's own name:

- jdx first tries the ref as you typed it. Only if the jar does not have that type (exit 1) does it try the names the file gives in its other namespaces, in file order. The first one the jar has is used.
- The ref can be in any namespace the file declares. `.`, `/` and `$` all work as separators, and a bare simple name (`Entity`) matches the simple name in any namespace.
- The answer uses the names stored in the jar. The `mapped:` line above it names the ref you typed, the jar's name, both namespaces and the mapping file. `--json` adds a top-level `mapping` object (`file`, `format`, `from` and `to`, each with `namespace` and `name`), and the envelope's `query` is the name that was looked up.
- A short name that matches more than one type (exit 2) and usage errors are not retried. A missing mapping file exits 3, and an unreadable or unrecognised one exits 5, before any lookup.
- With a daemon running for the workspace, `--mappings` is forwarded to it ([#280](https://github.com/MohammadMD1383/jdx/issues/280)). The CLI sends the file's absolute path and the daemon does the translation, so the warm answer matches the in-process one. A path that is not a readable file, or a warm miss (exit 1), runs in-process instead, which also covers a daemon older than this change.

### Member refs

`jdx show` and `jdx body` also take a `Type#member` ref from another namespace ([#270](https://github.com/MohammadMD1383/jdx/issues/270)). jdx maps both the class and the member name. For example, a Yarn method against an intermediary jar:

```bash
jdx body 'net.minecraft.entity.Entity#tick' --jars minecraft-intermediary.jar --mappings mappings.tiny
```

```text
mapped: net.minecraft.entity.Entity#tick (named) -> net.minecraft.class_1297#method_5773 (intermediary) via mappings.tiny (tiny v2)
...
```

- The class part matches the same way as a type ref. The member name can come from any namespace of that class, so `net.minecraft.class_1297#tick` works too.
- If the target name is overloaded in that class (common in the `official` namespace, where many methods are called `a`), the candidate carries the exact JVM descriptor rewritten into the target namespace, for example `a#a(La;)Z`, so the jar's answer is not ambiguous. Otherwise jdx uses the plain name.
- A parameter list you type (`#isPartOf(Entity)` or a JVM descriptor) keeps only methods with that many parameters. The parameter types are not translated or compared.
- Fields map by name only.

### Usages and call hierarchy

`jdx usages`, `jdx callers` and `jdx calls` take `--mappings FILE` too ([#272](https://github.com/MohammadMD1383/jdx/issues/272)). The ref is translated the same way as for `show`, and every other flag (`--kind`, `--depth`, `--limit`, `--in`, ...) applies to the translated query. For example, who calls a Yarn-named method in an intermediary jar:

```bash
jdx callers 'net.minecraft.entity.Entity#tick' --jars minecraft-intermediary.jar --mappings mappings.tiny
```

```text
mapped: net.minecraft.entity.Entity#tick (named) -> net.minecraft.class_1297#method_5773 (intermediary) via mappings.tiny (tiny v2)
...
```

`usages` exits 1 both for an unknown symbol and for one with no usages, so a ref that exists as typed but has no usages is also tried under its other-namespace names. The call sites and callers in the answer are still listed with the jar's own names.

When the translated target exists but the answer is empty, for example `jdx calls` on a getter that makes no calls, the empty answer is shown under the `mapped:` line, still exit 1, instead of `not found: <typed ref>` ([#294](https://github.com/MohammadMD1383/jdx/issues/294)):

```text
mapped: net.minecraft.entity.player.PlayerEntity#getInventory (named) -> net.minecraft.class_1657#method_31548 (intermediary) via mappings.tiny (tiny v2)
not found: net.minecraft.class_1657#method_31548
no calls from 'net.minecraft.class_1657#method_31548' in the workspace
```

A real answer from a later candidate still wins, and a ref that exists as typed keeps its own empty answer. The same applies to empty `usages` and `callers` answers, and over MCP, HTTP, batch lines and the daemon.

### Hierarchy, signatures, docs and source

`jdx hierarchy`, `jdx implementors`, `jdx signature`, `jdx doc` and `jdx source` take `--mappings FILE` as well ([#284](https://github.com/MohammadMD1383/jdx/issues/284)), with the same rule: the ref is tried as typed, then under its other-namespace names, and every other flag (`--up`, `--depth`, `--limit`, `--lines`, ...) applies to the translated query. For example, what extends a Yarn-named class in an intermediary jar:

```bash
jdx implementors net.minecraft.entity.Entity --jars minecraft-intermediary.jar --mappings mappings.tiny
```

The subtypes, supertypes and signatures in the answer are still the jar's own names. `source --around` is not translated.

### Dataflow: `flow`

`jdx flow` takes `--mappings FILE` too ([#308](https://github.com/MohammadMD1383/jdx/issues/308)). The method ref is tried as typed, then under its other-namespace names, and `--limit` applies to the translated query:

```bash
jdx flow 'net.minecraft.entity.Entity#tick' --jars minecraft-intermediary.jar --mappings mappings.tiny
```

The producers in the answer (`call Owner#m(...)`, `field Owner#f`, `new T`) and the thrown types stay in the jar's own names. The same file works as the `mappings` parameter of MCP `jdx_flow`, `GET /v1/flow` and `flow` batch lines.

### Outline, samples, annotated and resolve

`jdx outline`, `jdx samples`, `jdx annotated` and `jdx resolve` take `--mappings FILE` too ([#287](https://github.com/MohammadMD1383/jdx/issues/287)), with the same rule: the ref (for `annotated`, the annotation type) is tried as typed, then under its other-namespace names, and every other flag applies to the translated query. For example, real call sites of a Yarn-named method across an intermediary modpack:

```bash
jdx samples 'net.minecraft.world.World#getBlockState' --jars 'mods/*.jar' --jars minecraft-intermediary.jar --mappings mappings.tiny
```

```text
mapped: net.minecraft.world.World#getBlockState (named) -> net.minecraft.class_1937#method_8320 (intermediary) via mappings.tiny (tiny v2)
...
```

`resolve` translates a qualified name (`net.minecraft.entity.Entity`, `Type#member`), and a bare simple name the jar does not know (`Entity`) is matched against the simple names in the file, like `jdx mappings` does. Recipe aliases of `annotated` (`deprecated`, `test`, ...) and the `--where` element names are not translated. With these, every ref-taking command takes `--mappings`. `search`, `ls`, `tree` and `literals` take patterns rather than refs, `since` answers from the JDK's own API data, and `diff` compares two jars in one namespace, so none of them take a mapping file.

### From an MCP client

The MCP tools `jdx_show`, `jdx_members`, `jdx_body`, `jdx_usages`, `jdx_callers`, `jdx_calls`, `jdx_hierarchy`, `jdx_implementors`, `jdx_signature`, `jdx_doc`, `jdx_source`, `jdx_flow`, `jdx_outline`, `jdx_samples`, `jdx_annotated` and `jdx_resolve` take the same file in an optional `mappings` parameter ([#276](https://github.com/MohammadMD1383/jdx/issues/276)):

```json
{"name": "jdx_body", "arguments": {"query": "net.minecraft.entity.Entity#tick", "jars": "/home/me/minecraft-intermediary.jar", "mappings": "/home/me/mappings.tiny"}}
```

The rule is the same as on the CLI. When the jar answers a translated name, the envelope gains the top-level `mapping` object; a ref the jar has as typed answers byte-identical to the call without `mappings`. The path is read on the server's machine and a relative one resolves against the server's working directory, so pass an absolute path. A missing file is error code 3 and an unreadable one code 5, before any lookup. Other tools ignore the parameter, and `jdx_mappings` keeps its own `mappings` parameter.

### Over HTTP

`jdx serve` takes the same file as a `mappings` query parameter on `GET /v1/show`, `/v1/members`, `/v1/body`, `/v1/usages`, `/v1/callers`, `/v1/calls`, `/v1/hierarchy`, `/v1/implementors`, `/v1/signature`, `/v1/doc`, `/v1/source` and `/v1/flow` ([#278](https://github.com/MohammadMD1383/jdx/issues/278)):

```bash
curl 'http://127.0.0.1:7070/v1/body?query=net.minecraft.entity.Entity%23tick&mappings=/home/me/mappings.tiny'
```

The rule is the same as for the CLI and MCP. A translated hit's envelope gains the top-level `mapping` object, and a ref the jar has as typed answers byte-identical to the request without `mappings`. The path is read on the server's machine and a relative one resolves against the server's working directory. A missing file is exit 3 (HTTP 400) and an unreadable one exit 5 (HTTP 502), before any lookup. Remember to URL-encode `#` as `%23`. `/v1/mappings` keeps its own `mappings` parameter.

### In batch lines

A `POST /v1/batch` or `jdx batch` line takes the same file as a `mappings` entry in its `params` ([#282](https://github.com/MohammadMD1383/jdx/issues/282)):

```bash
echo '{"command":"show","query":"net.minecraft.entity.Entity","params":{"mappings":"/home/me/mappings.tiny"}}' \
  | jdx batch --jars /home/me/minecraft-intermediary.jar
```

Each line follows the same rule as `GET`: on `show`, `members`, `body`, `usages`, `callers`, `calls`, `hierarchy`, `implementors`, `signature`, `doc`, `source`, `flow`, `outline`, `samples`, `annotated` and `resolve` the entry is consumed, the ref is tried as typed first, and a translated hit's envelope gains the `mapping` object. Lines can name different files or none. A missing or unreadable file fails only its own line (exit 3 or 5), never the stream. On `jdx batch` a relative path resolves against your working directory, and on `POST /v1/batch` against the server's. A `mappings` line keeps its own `mappings` parameter.

## Print the answer in another namespace

By default every name in an answer is the jar's own name, whatever namespace you typed the ref in. Add `--print-namespace NS` next to `--mappings` to print the answer's names in namespace `NS` of the same file ([#286](https://github.com/MohammadMD1383/jdx/issues/286)). It works on every command that takes `--mappings`:

```bash
jdx body 'net.minecraft.entity.Entity#baseTick' --jars minecraft-intermediary.jar --mappings mappings.tiny --print-namespace named
```

```text
mapped: net.minecraft.entity.Entity#baseTick (named) -> net.minecraft.class_1297#method_5670 (intermediary) via mappings.tiny (tiny v2)
names: printed in named (the jar's names are intermediary) via mappings.tiny (tiny v2)
net.minecraft.entity.Entity#baseTick()
  source: decompiled by vineflower from minecraft-intermediary.jar · net/minecraft/class_1297.java:341-403  ⚠ reconstructed
   public void baseTick() {
      this.getWorld().getProfiler().push("entityBaseTick");
      this.stateAtPos = null;
      if (this.hasVehicle() && this.getVehicle().isRemoved()) {
         this.stopRiding();
      }
...
```

The `names:` line says which namespace the names were printed in and which namespace the jar uses. When the ref was translated, the jar's namespace is the one the `mapped:` line names. Otherwise it is the namespace with the most names in the answer. In `--json` the envelope gains a top-level `names` object (`{"file":…,"format":…,"from":"intermediary","to":"named"}`), and string values are rewritten the same way. The same option is the `printNamespace` parameter over MCP, on `GET /v1/<command>`, on batch lines, and through a running daemon.

This rewrites the printed text. Nothing is remapped, and the answer is the same answer:

- A qualified class name (`net.minecraft.class_1297`) is printed with its `NS` name, and so is the owner in `Owner#member`. The member in `Owner#member` is rewritten too when all of that class's members with that name map to one `NS` name.
- A bare name, like a member in a signature row or a decompiled body, or a simple class name, is rewritten only when the file maps it to exactly one `NS` name. It must also either contain a digit (`class_1297`, `method_5670`, `field_6002`, SRG `func_70071_h_`) or be a capitalized class name (`Entity`). Intermediary and SRG names always qualify.
- Short obfuscated names such as `a` or `bsr`, and member names without a digit (`tick`), are too common to rewrite out of context. They change only as a qualified name or inside `Owner#member`, so a ProGuard answer printed from `obfuscated` keeps its bare member names.
- Source file names (`class_1297.java:42`), jar names and path segments are real values and are never rewritten. A name the file has no `NS` name for keeps the jar's name.
- Failures and empty answers print unchanged. An unknown namespace is exit 3, naming the file's namespaces, and so is `--print-namespace` without `--mappings`.
- A ref printed this way, for example a `next:` hint, is in `NS`. Run it with the same `--mappings` file.

## What it does not do yet

Refs are translated on every ref-taking command: `show`, `members`, `outline`, `body`, `usages`, `callers`, `calls`, `hierarchy`, `implementors`, `signature`, `doc`, `source`, `flow`, `samples`, `annotated` and `resolve` (CLI, MCP, `GET` over HTTP, `POST /v1/batch` / `jdx batch` lines, and when the CLI forwards to a running daemon). Names in the output are the jar's own unless you add `--print-namespace`, and that only rewrites the printed text, under the limits above. jdx never remaps a jar. For a fully remapped jar (bare member names without digits, `a`-style obfuscated names in every position), pass the Loom-mapped jar with `--jars` as in the [Minecraft mods guide](minecraft-mods.md).

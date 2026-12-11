# API diff for upgrades

Before bumping a dependency, ask what the new version breaks. `jdx diff` compares the public API of two artifacts — jars, class directories or Maven coordinates — and names every difference as a rule with a severity, with a gate for CI.

## Compare two versions

```console exec max-lines=20
$ jdx diff com.google.code.gson:gson:2.11.0 com.google.code.gson:gson:2.14.0 --fetch
```

Each side can be a jar file, a class directory, a glob or a `group:artifact:version`
coordinate (with `--fetch` to download it). `diff` reads bytecode only — no sources, no
decompilation, no workspace.

## Rules and severities

Every finding names exactly one rule, so tools can filter on the rule rather than the prose:

- **breaking** — an already-compiled caller can fail to link or run: `MEMBER_REMOVED`,
  `RETURN_TYPE_CHANGED`, `PARAMETER_TYPE_CHANGED`, `MEMBER_VISIBILITY_NARROWED`,
  `STATIC_TO_INSTANCE`, `INTERFACE_METHOD_ADDED`, `TYPE_REMOVED`, …
- **suspicious** — binary-compatible by the letter of the JLS, but recompiling, the Kotlin
  view or behaviour can still break: `CHECKED_EXCEPTION_ADDED`, `GENERIC_SIGNATURE_CHANGED`,
  `MEMBER_MOVED_TO_SUPERTYPE`, `KOTLIN_NULLABILITY_CHANGED`, `KOTLIN_SUSPEND_CHANGED`, …
- **info** — additive or cosmetic: `MEMBER_ADDED`, `TYPE_ADDED`, `DEPRECATED_ADDED`,
  `FIELD_CONSTANT_VALUE_CHANGED`, …

A removed member paired with a matching added one is reported once as a retyped signature, not
as a removal plus an addition — and an ambiguous pairing is never guessed.

The full rule set is in the [design specification](../PROPOSAL.md#77-public-api-diff).

Useful flags:

| Flag | Effect |
|---|---|
| `--severity breaking\|suspicious\|all` | how much to print (the tally always covers everything) |
| `--visibility public\|all` | public + protected surface (default), or every declared member |
| `--include-synthetic` | also compare bridge and synthetic members |
| `--limit N` | cap the findings shown (default 200; the cut tail is the least severe) |

## Gate a pull request

`--fail-on breaking` (or `--fail-on any`) turns the report into an exit status: `1` when the
gate trips, `0` otherwise. This is the one documented exception to the
[exit-code table](output.md#exit-codes): `diff` has no "not found" outcome, so `1` means
"the gate tripped". The verdict is also in the JSON envelope as `result.gate`.

```console exec max-lines=6
$ jdx diff com.google.code.gson:gson:2.11.0 com.google.code.gson:gson:2.14.0 --severity breaking --fail-on breaking
```

In GitHub Actions:

```yaml
- name: Public API must not break
  run: jdx diff "com.example:mylib:$(git describe --tags --abbrev=0 | tr -d v)" build/libs/mylib.jar --fetch --fail-on breaking
```

## Minecraft and mod jars

`diff` does not remap. Both sides must already use the same names. A Yarn jar against a Mojmap jar, or an intermediary jar against a named jar, looks like nearly every member was removed and re-added. Pass the Loom-mapped jars yourself. The two arguments are the jars; `members`, `signature`, and `body` are the commands that take `--jars`. The walkthrough is [See what changed between two Minecraft or mod versions](minecraft-version-diff.md).

## Which JDK release added an API

`diff` compares two jars. To ask when a JDK type or member first appeared, use
`jdx since` ([issue #266](https://github.com/MohammadMD1383/jdx/issues/266)). It reads
the running JDK's own `lib/ct.sym`, the per-release signature data `javac --release`
uses, plus the runtime image for the running release. Nothing is downloaded or loaded.

```bash
jdx since java.lang.String#isBlank               # java.lang.String#isBlank()  since 11
jdx since java.util.List#of                       # every overload, each with its release
jdx since 'java.lang.String#indexOf(int, int, int)'  # one overload: since 21
jdx since java.util.SequencedCollection --json
```

`since 8 (or earlier)` means the oldest release the running JDK's `ct.sym` covers.

An API that first shipped as a preview says so, with the release where it became final
([issue #296](https://github.com/MohammadMD1383/jdx/issues/296)). Preview APIs need
`--enable-preview` and can change, so for "does this run on Java 17" the final release is
the one to read:

```bash
jdx since java.lang.Record          # java.lang.Record  since 14 (preview; final in 16)
jdx since java.lang.Thread#ofVirtual  # java.lang.Thread#ofVirtual()  since 19 (preview; final in 21)
jdx since java.lang.StringTemplate  # since 21 (preview; not final in JDK 21)
```

A member the type does not declare itself is looked up on its superclasses and interfaces,
as the JVM resolves it ([issue #295](https://github.com/MohammadMD1383/jdx/issues/295)).
The answer names the declaring type, under an `inherited:` line that also gives the queried
type's own release, so `jdx calls ... | jdx since` pipelines work with the receiver types
call sites use:

```text
$ jdx since 'java.lang.Thread$Builder$OfVirtual#unstarted'
inherited: java.lang.Thread$Builder$OfVirtual (since 19 (preview; final in 21)) does not declare unstarted; found on java.lang.Thread$Builder
java.lang.Thread$Builder#unstarted(java.lang.Runnable)  since 19 (preview; final in 21)
```

A type can also add an override of a member it already inherited. The answer is then the
earliest release in which the member resolves on that type, declared **or** inherited, because
code compiled against a newer JDK that calls it runs there
([issue #301](https://github.com/MohammadMD1383/jdx/issues/301)). The override's own release
is kept in the note:

```text
$ jdx since java.util.ArrayList#hashCode
java.util.ArrayList#hashCode()  since 8 (or earlier) (inherited from java.util.AbstractList before 11)
```

When the running JDK deprecates the API, the answer adds the release that deprecated it: the
first release of the unbroken `@Deprecated` run that ends at the running JDK, and, for
`forRemoval = true`, the release that marked it for removal
([issue #324](https://github.com/MohammadMD1383/jdx/issues/324)). A release before the
oldest one `ct.sym` covers reads `in 8 or earlier`:

```text
$ jdx since java.util.Observable
java.util.Observable  since 8 (or earlier) (deprecated in 9)
$ jdx since 'java.lang.Runtime#runFinalization()'
java.lang.Runtime#runFinalization()  since 8 (or earlier) (deprecated for removal in 18)
$ jdx since 'java.lang.Integer#<init>(int)'
java.lang.Integer#<init>(int)  since 8 (or earlier) (deprecated in 9, for removal in 16)
$ jdx since 'java.lang.Thread#stop()'
java.lang.Thread#stop()  since 8 (or earlier) (deprecated in 8 or earlier, for removal in 18)
```

With `--json`, a deprecated hit gains `"deprecatedSince"`, `"forRemoval"` and
`"removalSince"` (null unless marked for removal).

An API the running JDK no longer has is still answered from `ct.sym`, with the first release
that dropped it ([issue #27](https://github.com/MohammadMD1383/jdx/issues/27)). A member that
moved up to a supertype still resolves on the type, so it does not count as removed:

```text
$ jdx since java.lang.Compiler
java.lang.Compiler  since 8 (or earlier) (deprecated for removal in 9) (removed in 21)
$ jdx since java.lang.Runtime#runFinalizersOnExit
java.lang.Runtime#runFinalizersOnExit(boolean)  since 8 (or earlier) (deprecated in 8 or earlier, for removal in 9) (removed in 11)
```

With `--json` a removed hit gains `"removedIn"`. An API removed before the oldest release
the running JDK's `ct.sym` covers (8 on JDK 21) is not known at all.

With `--json`, a preview hit gains `"preview": true` and `"finalSince"` (null while still
preview), and an inherited answer gains an `inheritedBy` object (`type`, `since`,
`orEarlier`, `preview`, `finalSince`). A hit inherited before the type declared it gains
`"declaredSince"` (the override's release) and `"inheritedFrom"` (the supertype that declared
it in the reported release). Other hits keep exactly the v1.8.12 fields.

### The JDK release next to every member

`jdx members --since` and `jdx outline --since` put the release on each row, so one call
answers "which of these can I use on Java 11?"
([issue #27](https://github.com/MohammadMD1383/jdx/issues/27)):

```text
$ jdx members java.util.Optional --declared --since --grep '^(get|or|stream|isEmpty|orElseThrow)$'
members of java.util.Optional
methods declared on java.util.Optional:
  method public <X extends java.lang.Throwable> T orElseThrow(java.util.function.Supplier<? extends X> exceptionSupplier) throws X  [since 8 (or earlier)]
  method public T get()  [since 8 (or earlier)]
  method public T orElseThrow()  [since 10]
  method public boolean isEmpty()  [since 11]
  method public java.util.Optional<T> or(java.util.function.Supplier<? extends java.util.Optional<? extends T>> supplier)  [since 9]
  method public java.util.stream.Stream<T> stream()  [since 9]
source: java.base (jrt)
```

The label is the one `jdx since` prints for that exact overload, deprecations included
(`[since 8 (or earlier) (deprecated in 19)]` on `Thread#getId`). With `--json` each such row
gains `"since"`. Rows whose member is not a JDK API (a library type, or a member `ct.sym`
does not list) get no label, and without the flag the output is unchanged. The MCP tools
`jdx_members` and `jdx_outline` take `since: true`.

## Which library version added an API

A library has no `ct.sym`, so jdx compares the versions of its jar that you give it.
`--history` takes one jar per version, oldest first, or a directory whose `*.jar` files
are read in version order (`1.9` before `1.10`). Each version is labelled with the version in
its file name, so `gson-2.8.6.jar` is `2.8.6`
([issue #27](https://github.com/MohammadMD1383/jdx/issues/27)):

```text
$ ls gson/
gson-2.10.1.jar  gson-2.11.0.jar  gson-2.8.0.jar  gson-2.8.5.jar  gson-2.8.6.jar  gson-2.8.9.jar
$ jdx since com.google.gson.JsonParser#parseString --history gson
com.google.gson.JsonParser#parseString(java.lang.String)  since 2.8.6
source: 6 versions (2.8.0 .. 2.11.0) from gson-2.8.0.jar .. gson-2.11.0.jar
$ jdx since 'com.google.gson.JsonParser#<init>' --history gson
com.google.gson.JsonParser#<init>()  since 2.8.0 (or earlier) (deprecated in 2.8.6)
source: 6 versions (2.8.0 .. 2.11.0) from gson-2.8.0.jar .. gson-2.11.0.jar
$ jdx since com.google.gson.ToNumberPolicy --history gson
com.google.gson.ToNumberPolicy  since 2.8.9
source: 6 versions (2.8.0 .. 2.11.0) from gson-2.8.0.jar .. gson-2.11.0.jar
```

What the answer means:

- `since` is the first **listed** version that has the symbol. Versions you skip are not
  known, so `since 2.10.1` with no 2.10.0 jar means "in 2.10.1, maybe in 2.10.0".
  `(or earlier)` means the oldest jar already has it.
- `deprecated in` is the first listed version that marks it `@Deprecated` (Java's or
  Kotlin's), and `removed in` is the version after the last one that has it, when the newest
  jar no longer does.
- Only public and protected declarations on the type itself count. Inherited members are not
  walked, unlike the JDK answer, so ask the declaring type.
- jdx downloads nothing. Fetch the versions you care about first, for example from your
  Gradle or Maven cache.

`--json` gives each hit `since`, `orEarlier`, `deprecatedIn` and `removedIn` as version labels,
plus the `versions` it read. On the wire (MCP `jdx_since`, `GET /v1/since`, batch lines) the
same answer takes a `history` parameter: the jar paths joined by the platform path separator
(`:` on Linux and macOS, `;` on Windows), read by the server.

The same answer is on the wire ([issue #310](https://github.com/MohammadMD1383/jdx/issues/310)):
the MCP tool `jdx_since`, `GET /v1/since?query=java.lang.String%23isBlank` on `jdx serve`, and
`since` lines in `POST /v1/batch` and `jdx batch`. It needs no workspace or classpath. Over MCP
and HTTP the answer comes from the server's JDK, so its newest release is the server's JDK
release. `jdx since` itself always answers in-process from the JDK that runs it; it is not
forwarded to a daemon.

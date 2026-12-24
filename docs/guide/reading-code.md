# Reading code

Look at a type, list what you can call on it, read one method, or search the whole classpath — each with one command that returns only what was asked. This guide covers `show`, `members`, `outline`, `signature`, `doc`, `body`, `source`, `search`, `resolve`, `ls`, `tree`, and Kotlin.

The examples use Gson by Maven coordinate; any classpath works the same way
([Classpath & workspaces](classpath.md)).

## A type at a glance: `show`

```console exec
$ jdx show com.google.gson.JsonArray --coord com.google.code.gson:gson:2.14.0
```

## What can I call? `members` and `outline`

`members` is the `.` completion of an IDE: inherited members are included and grouped by the
type that declares them, with `java.lang.Object` collapsed to one line.

```console exec max-lines=16
$ jdx members com.google.gson.JsonArray --kind method --limit 10 --coord com.google.code.gson:gson:2.14.0
```

Narrow it down instead of reading more:

| Want | Flag |
|---|---|
| only this type's own members | `--declared` (or use `jdx outline`) |
| methods / fields / constructors | `--kind method\|field\|ctor\|property` |
| visibility | `--access public\|protected\|package\|private\|all` |
| statics or instances | `--static` / `--instance` |
| members from one supertype | `--from java.util.AbstractList` |
| names matching a regex | `--grep '^get'` |
| the first javadoc sentence per member | `--with-doc` |
| a hard token budget | `--brief`, `--max-lines N` |

```console exec
$ jdx members com.google.gson.JsonArray --grep '^as' --declared --coord com.google.code.gson:gson:2.14.0
```

`outline` prints one dense line per declared member — the file-structure view.

## One member: `signature`, `doc`, `body`

`signature` shows every overload with real parameter names, generics, `throws` and defaults:

```console exec
$ jdx signature 'com.google.gson.JsonParser#parseString' --coord com.google.code.gson:gson:2.14.0
```

`doc` renders the javadoc as plain text; an undocumented override falls back to the nearest
documented supertype (and says so):

```console exec max-lines=12
$ jdx doc 'com.google.gson.JsonParser#parseString(String)' --coord com.google.code.gson:gson:2.14.0
```

A Maven coordinate, a JDK class, and a jar with no `-sources.jar` are covered in [Read Javadoc from a jar in the terminal](read-javadoc-from-jar.md).

`body` shows exactly one method — tens of lines instead of a whole file:

```console exec
$ jdx body 'com.google.gson.JsonParser#parseString(String)' --coord com.google.code.gson:gson:2.14.0
```

Useful flags: `--line-numbers`, `--context N` (lines around the body), `--with-doc`,
`--with-signature`, `--max-lines N`.

## Where values and exceptions go: `jdx flow`

`flow` answers two questions about one method without reading its body: what can it throw,
and what can it return? It reads the bytecode (nothing is loaded or decompiled) and prints
one row per `throw` with the type that reaches it, one row per value `return` with every
value that can reach it, then the method's `try`/`catch` regions:

```console exec
$ jdx flow 'com.google.gson.JsonElement#getAsJsonObject()' --coord com.google.code.gson:gson:2.14.0
```

A value is one of `null`, `const 42` / `const "text"`, `new T`, `param name`, `this`,
`field Owner#name`, `call Owner#method(params)`, `caught T` (a rethrown exception), `lambda Iface`,
`concat`, `computed <opcode>` or `unknown`. When several paths reach the same `return`, the
values are joined with `|` (`null | field java.util.HashMap$Node#value`). A `catch any` row
is a `finally` or `synchronized` cleanup handler.

This is dataflow-lite: values are traced inside the one method through locals, `dup` and
`checkcast`, with no inter-procedural reasoning, no aliasing and no check of which branches
can run. A name that matches several overloads exits 2 with every candidate. The same
answer comes from a running daemon, MCP `jdx_flow`, `GET /v1/flow` and `flow` lines in
`jdx batch` ([issue #291](https://github.com/MohammadMD1383/jdx/issues/291)). With
`--mappings FILE` a method named in another namespace (Yarn, Mojang, MCP) is translated to the
jar's name first ([issue #308](https://github.com/MohammadMD1383/jdx/issues/308), see
[Mapping files](mappings.md)); the values and thrown types in the answer stay in the jar's names.

## A whole file, sliced: `source`

When you do need more than one member, slice the file instead of dumping it:

```bash
jdx source com.google.gson.Gson --lines 120:160
jdx source com.google.gson.Gson --around 'com.google.gson.Gson#toJson(Object)' --context 5
```

## Sources, decompilation, bytecode

jdx always prefers real sources (a paired `-sources.jar`, a source directory, the JDK's
`src.zip`). Without them it decompiles with Vineflower and marks the result
`⚠ reconstructed`; `--engine javap` shows raw bytecode instead. When Vineflower returns
only a `$VF: Could not decompile…` stub (common for suspend lambdas), the default ladder
falls through to `javap` automatically instead of serving the stub:

```console exec max-lines=12
$ jdx body 'java.util.HashMap#get(java.lang.Object)' --engine javap
```

A Kotlin class is decompiled to Kotlin, and the source line says `as Kotlin`. When a member
cannot be found in that text with certainty, `body` shows it from the same class decompiled
to Java (`as Java`) before it falls back to `javap`.

When sources and binary disagree, jdx warns `SOURCES_VERSION_MISMATCH` — bytecode is the
truth for structure, sources supply bodies, names and docs.

## Search the classpath: `search`, `resolve`, `ls`, `tree`

```console exec max-lines=10
$ jdx search 'JsonParser*' --coord com.google.code.gson:gson:2.14.0
$ jdx search 'parse*' --kind method --in 'gson*' --coord com.google.code.gson:gson:2.14.0
```

Globs by default, `--regex` for regular expressions; bare words match case-insensitively or as
camel humps (`HMap` finds `HashMap`); `--fuzzy` retries a miss by edit distance. Default
`--kind all` covers types, packages and modules — pass `--kind method` or `--kind field` to
scan members (a miss under the default hints at that flag).

- `jdx resolve <name>` — every candidate for a simple name, with kind and artifact.
- `jdx ls 'com.google.*'` — packages with type counts; an exact package lists its types.
- `jdx tree 'gson*'` — the package tree of an artifact (`--depth`, `--counts`).

Finding which jar holds a class, including a glob of `libs/*.jar` or a Maven coordinate, is [Find which JAR contains a class](find-class-in-jar.md).

## Kotlin

Kotlin binaries are read through their `@Metadata`, so jdx shows true Kotlin declarations —
`suspend` functions, properties, default arguments, `@JvmName` mappings — rather than the JVM
projection. `--view jvm` shows the raw JVM view (getters, `Continuation` parameters, mangled
names) when that is what you need. Suspend, nullability, and file facades are
[Read a Kotlin library API from a compiled jar](kotlin-jar-api.md).

Reading Kotlin *sources* (`body`, `source`, `doc` on `.kt` files) uses the Kotlin compiler's
parser, which is installed separately on demand to keep jdx small:

```bash
jdx kotlin install
```

Without it, Kotlin binaries still render from metadata and source queries degrade with a label.
`jdx body --kotlin-mode lexer` reads a `.kt` member without that install. The source line
says `lexer scan` and `⚠ brace-matched, not PSI`. `--kotlin-mode auto` uses the sidecar
when it is installed and that parse succeeds, and the lexer otherwise. The default
`--kotlin-mode psi` is unchanged: without the sidecar the body is reconstructed.
`jdx source` and `jdx doc` still need the sidecar. The lexer never contacts the network.

The lexer is not a Kotlin parse, but it is checked against one
([issue #180](https://github.com/MohammadMD1383/jdx/issues/180)). A test corpus of the shapes
most likely to confuse brace matching is sliced by the lexer and by the compiler's PSI, and
every function and property must end at the same offset. The corpus covers:

- string templates whose expressions hold braces, lambdas and nested strings
  (`"${items.joinToString { "[${it}]" }}"`), and `${'$'}` / `"${"$"}{"` escapes
- raw strings over several lines with lone `{`, `}` and `$`, and extra closing quotes
  (`"""ends with a quote""""`)
- Kotlin 2.1 multi-dollar strings (`$$"""{ "$schema": "${" }"""`, where a single `$` is text)
- trailing lambdas: chained, labelled (`forEach label@{ ... return@label }`), nested,
  lambdas returning lambdas, builder bodies (`= buildString { ... }`)
- expression bodies that continue on later lines (`.map { }`, `?:`, `&&`, `||`, a body that
  starts on the line after `=`), `when` branches with braces, `where` clauses
- delimiter-like char literals (`'{'`, `'\u007D'`, `'\''`), backticked names, and
  `@file:` annotations, including the bracketed `@file:[JvmName("A") JvmMultifileClass]` form
- a comment at the end of the declaration's last line, which PSI counts as part of it

Where the lexer still stops:

- **It does not understand the file.** It finds declarations and matches delimiters. It
  does not resolve overloads by type, read script (`.kts`) top-level statements, or check
  the code compiles.
- **Unbalanced input degrades.** If strings, comments or brackets cannot be balanced (a
  truncated or broken `.kt` file, or a construct it cannot scan), there is no lexer slice.
  The body is the reconstruction, and a `KOTLIN_LEXER_DEGRADED` warning says what could not
  be scanned, so a decompiled body is never mistaken for the source:

  ```text
  warning KOTLIN_LEXER_DEGRADED: kotlin lexer could not scan KotlinMembers.kt: unclosed string; showing the reconstruction instead (jdx kotlin install, then --kotlin-mode psi, reads it exactly)
  ```

- **Unknown top-level constructs make it cautious.** A balanced file with something it does
  not recognize still serves the members it recovered. A member it did not recover
  degrades the same way instead of reading as "not in the sources".

The source line of a lexer slice always says `lexer scan` and `⚠ brace-matched, not PSI`.
With the sidecar, file-facade type docs come from the KDoc before `package`, enum entries with
class bodies answer nested `$ENTRY` queries, and generic extension receivers (`List<T>`) narrow
against `List` / `java.util.List` parameter keys.

When the reader is an agent and the subject is a dependency, [Help AI coding agents understand Java dependencies](reduce-agent-tokens-java.md) is the short path: `show`, `outline`, `members`, then one `body`.

## Scala

Scala 2 and Scala 3 classes print as Scala, read from the signature the compiler leaves in the
jar. There is nothing to install.

```bash
jdx signature 'scala.collection.immutable.List#::' --coord org.scala-lang:scala-library:2.13.18 --fetch
```

An `object` is a type of its own, named with a trailing `$`: `jdx members 'scala.util.Try$'`. On the
class beside it, `static` marks the methods forwarded to that object. `--view jvm` shows the class
file. Scala 3 records where each definition sits, so `body` shows its real source from the sources
jar and `doc` works from the binary jar alone. For Scala 2, a lexer finds the declaration in the
sources jar and the slice is labelled as lexer output. If it cannot tie the member to
exactly one declaration, `body` says why and shows a labelled reconstruction.

## Groovy

Groovy classes print without what the compiler added: a property is one row, a method with default
arguments is one row with `= ...`, and the `metaClass` methods are hidden. Use `--view jvm` when you
need the real getters or overloads, for example to read a stack trace.

package dev.jdx.sources

import com.github.javaparser.JavaParser
import com.github.javaparser.ParseStart
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.Providers
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.BodyDeclaration
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.EnumConstantDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import dev.jdx.core.model.MemberSymbolRef
import dev.jdx.core.model.Origin
import dev.jdx.core.model.TypeName

/**
 * Kind of source declaration a [SourceBody] was sliced from. Initialiser
 * blocks (`<clinit>`) have no kind here: they are unreachable by member ref
 * and always resolve to [JavaBodyResult.MemberNotFound].
 */
public enum class SourceBodyKind {
    METHOD,
    CONSTRUCTOR,
    FIELD,
    ENUM_ENTRY,
}

/**
 * One verbatim member body sliced from a `.java` file: the AST node's
 * 1-based inclusive `[startLine, endLine]` range cut out of the original
 * text — ground-truth bytes, never pretty-printed.
 *
 * [parameterTypes] and [returnType] are source spellings (`List<? extends T>`,
 * `String...`, `void`); bytecode stays the authority on structure (D-009),
 * so callers pair these with `ClassInfo` rather than trusting them. [name] is
 * `<init>` for constructors and record compact constructors (whose record
 * components are implicit, so [parameterTypes] is empty), matching the ref
 * grammar; otherwise the declared name. Body-less declarations
 * (abstract/native methods, fields) slice to their declaration text, and a
 * multi-declarator field (`int a, b;`) slices to the whole declaration.
 *
 * [origin] is [Origin.SOURCES] for JavaParser and Kotlin PSI. The
 * brace-matching `.kt` fallback sets [Origin.LEXER] so a renderer can
 * label the slice without treating it as ground-truth PSI.
 */
public data class SourceBody(
    public val kind: SourceBodyKind,
    public val name: String,
    public val parameterTypes: List<String>,
    public val returnType: String?,
    public val file: String,
    public val startLine: Int,
    public val endLine: Int,
    public val text: String,
    public val origin: Origin = Origin.SOURCES,
)

/**
 * One member a `.java` file declares, for listings and for the
 * `SOURCES_VERSION_MISMATCH` pairing T-028 will build on this seam.
 */
public data class DeclaredSourceMember(
    public val kind: SourceBodyKind,
    public val name: String,
    public val parameterTypes: List<String>,
)

/**
 * Outcome of [findJavaBodies]: a value on every agent-reachable path, never
 * a throw. Malformed sources, hostile names and unreadable entries all land
 * in [ParseError] or a not-found case with the problem named.
 */
public sealed interface JavaBodyResult {
    /** Every source overload matching the ref; several when under-specified. */
    public data class Found(public val bodies: List<SourceBody>) : JavaBodyResult

    /** This root holds no `.java` file for the declaring type. */
    public data object NoSource : JavaBodyResult

    /** The declaring type only ships `.kt` here — Kotlin parsing is T-039. */
    public data object NotJava : JavaBodyResult

    /**
     * The `.kt` file needs the side-loaded Kotlin compiler, which is not
     * installed (or failed to initialise) — the caller degrades to
     * decompile/javap (T-039), never a failure. [detail] is the install hint.
     */
    public data class ParserUnavailable(public val detail: String) : JavaBodyResult

    /** The file parses, but declares no such member (or no such nested type). */
    public data object MemberNotFound : JavaBodyResult

    /** The file is unreadable or does not parse; [message] names the cause. */
    public data class ParseError(public val message: String) : JavaBodyResult
}

/**
 * Outcome of [listJavaMembers]: same root/parse cases as [JavaBodyResult],
 * plus [TypeNotFound] when the file parses but names no such (nested) type.
 */
public sealed interface JavaMemberList {
    public data class Listed(public val members: List<DeclaredSourceMember>) : JavaMemberList
    public data object NoSource : JavaMemberList
    public data object NotJava : JavaMemberList
    /**
     * The `.kt` file needs the side-loaded Kotlin compiler, which is not
     * installed (or failed to initialise) — the caller skips the pairing
     * check (T-039), never a failure. [detail] is the install hint.
     */
    public data class ParserUnavailable(public val detail: String) : JavaMemberList
    public data object TypeNotFound : JavaMemberList
    public data class ParseError(public val message: String) : JavaMemberList
}

/**
 * JavaParser integration over the T-071 [SourceRoot] seam (T-021, first M3
 * parsing slice): `.java` member bodies as verbatim text with line ranges.
 *
 * JavaParser only ever reads text — no inspected class is loaded, so the
 * D-017 never-execute rule holds trivially. Parsing is single-shot per call
 * (JavaParser is millisecond-scale, unlike the Kotlin PSI in D-008, so no
 * lazy classloader or daemon-warm state is needed); an instance parser is
 * built per call so no global `StaticJavaParser` configuration is touched.
 */
public fun findJavaBodies(root: SourceRoot, ref: MemberSymbolRef): JavaBodyResult {
    return when (val loaded = loadJavaUnit(root, ref.declaringType.binaryName)) {
        is JavaUnit.Unit -> {
            val target = navigateToType(loaded.compilationUnit, ref.declaringType.binaryName)
                ?: return JavaBodyResult.MemberNotFound
            val matches = narrowBySignature(matchByName(target, ref), ref)
            if (matches.isEmpty()) return JavaBodyResult.MemberNotFound
            val bodies = matches.mapNotNull { sliceBody(loaded, it, ref) }
            if (bodies.isEmpty()) {
                JavaBodyResult.ParseError(
                    "source read error: ${loaded.path} has no position for ${ref.name}",
                )
            } else {
                JavaBodyResult.Found(bodies)
            }
        }
        is JavaUnit.NoSource -> JavaBodyResult.NoSource
        is JavaUnit.NotJava -> JavaBodyResult.NotJava
        is JavaUnit.ParseError -> JavaBodyResult.ParseError(loaded.message)
    }
}

/**
 * Lenient member slice for reconstructed (decompiled) text: same as
 * [findJavaBodies] but parses through [parseJavaUnitLenient], so a single
 * Vineflower token JavaParser rejects no longer hides every member. Paired
 * sources never use this — only the T-026 reconstruction path, where the
 * whole-file `source` view already serves the same text unparsed.
 */
public fun findJavaBodiesLenient(root: SourceRoot, ref: MemberSymbolRef): JavaBodyResult {
    return when (val loaded = loadJavaUnitLenient(root, ref.declaringType.binaryName)) {
        is JavaUnit.Unit -> {
            val target = navigateToType(loaded.compilationUnit, ref.declaringType.binaryName)
                ?: return JavaBodyResult.MemberNotFound
            val matches = narrowBySignature(matchByName(target, ref), ref)
            if (matches.isEmpty()) return JavaBodyResult.MemberNotFound
            val bodies = matches.mapNotNull { sliceBody(loaded, it, ref) }
            if (bodies.isEmpty()) {
                JavaBodyResult.ParseError(
                    "source read error: ${loaded.path} has no position for ${ref.name}",
                )
            } else {
                JavaBodyResult.Found(bodies)
            }
        }
        is JavaUnit.NoSource -> JavaBodyResult.NoSource
        is JavaUnit.NotJava -> JavaBodyResult.NotJava
        is JavaUnit.ParseError -> JavaBodyResult.ParseError(loaded.message)
    }
}

/**
 * Every member the declaring type's `.java` file declares, in file order.
 * Overloads appear once per declaration and multi-declarator fields once per
 * variable; synthetic/bridge members never appear — they exist only in
 * bytecode, which is the point of the T-028 comparison this listing feeds.
 */
public fun listJavaMembers(root: SourceRoot, binaryName: String): JavaMemberList {
    return when (val loaded = loadJavaUnit(root, binaryName)) {
        is JavaUnit.Unit -> {
            val target = navigateToType(loaded.compilationUnit, binaryName)
                ?: return JavaMemberList.TypeNotFound
            JavaMemberList.Listed(declaredMembersOf(target))
        }
        is JavaUnit.NoSource -> JavaMemberList.NoSource
        is JavaUnit.NotJava -> JavaMemberList.NotJava
        is JavaUnit.ParseError -> JavaMemberList.ParseError(loaded.message)
    }
}

/**
 * The `binaryName → parsed `.java`` step shared by both queries: resolve the
 * source file through [findJavaSourcePath] (direct outer file, else a
 * same-file top-level sibling from the T-074 package-scoped scan; `.java`
 * wins by construction), read it, and parse it. `.kt`-only hits stop at
 * [JavaUnit.NotJava] — this slice never attempts Kotlin (T-039).
 */
internal sealed interface JavaUnit {
    public data class Unit(
        public val path: String,
        public val lines: List<String>,
        public val compilationUnit: CompilationUnit,
    ) : JavaUnit

    public data object NoSource : JavaUnit
    public data object NotJava : JavaUnit
    public data class ParseError(public val message: String) : JavaUnit
}

internal fun loadJavaUnit(root: SourceRoot, binaryName: String): JavaUnit {
    if (binaryName.isBlank()) return JavaUnit.NoSource
    val path = try {
        findJavaSourcePath(root, binaryName)
    } catch (e: Exception) {
        return JavaUnit.ParseError(
            "source read error: cannot list ${root.displayName}: ${e.message}",
        )
    } ?: return JavaUnit.NoSource
    if (!path.endsWith(".java")) return JavaUnit.NotJava
    val text = try {
        root.openSource(path).use { it.readBytes().toString(Charsets.UTF_8) }
    } catch (e: Exception) {
        return JavaUnit.ParseError("source read error: cannot read $path: ${e.message}")
    }
    return parseJavaUnit(path, text)
}

/**
 * Lenient `binaryName → parsed `.java`` for reconstructed text: same
 * resolution as [loadJavaUnit] but parses through [parseJavaUnitLenient].
 * Only the T-026 decompiled path uses this.
 */
internal fun loadJavaUnitLenient(root: SourceRoot, binaryName: String): JavaUnit {
    if (binaryName.isBlank()) return JavaUnit.NoSource
    val path = try {
        findJavaSourcePath(root, binaryName)
    } catch (e: Exception) {
        return JavaUnit.ParseError(
            "source read error: cannot list ${root.displayName}: ${e.message}",
        )
    } ?: return JavaUnit.NoSource
    if (!path.endsWith(".java")) return JavaUnit.NotJava
    val text = try {
        root.openSource(path).use { it.readBytes().toString(Charsets.UTF_8) }
    } catch (e: Exception) {
        return JavaUnit.ParseError("source read error: cannot read $path: ${e.message}")
    }
    return parseJavaUnitLenient(path, text)
}

/**
 * Parses one `.java` file; positions are sliced from [text] afterward, so
 * callers must pass the exact bytes that were parsed.
 */
internal fun parseJavaUnit(path: String, text: String): JavaUnit {
    // BLEEDING_EDGE, deliberately: this parser never compiles what it reads,
    // it only slices ranges — so the newest grammar accepts the most sources
    // (records, sealed types, text blocks) instead of failing them as syntax
    // errors. Fixtures using records pin this (JavaBodiesTest).
    val configuration = ParserConfiguration()
        .setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE)
    val parsed = try {
        JavaParser(configuration)
            .parse(ParseStart.COMPILATION_UNIT, Providers.provider(text))
    } catch (e: Exception) {
        return JavaUnit.ParseError("source read error: $path does not parse: ${e.message}")
    }
    if (!parsed.isSuccessful || !parsed.result.isPresent) {
        val first = parsed.problems.firstOrNull()?.message?.singleLine()?.take(200)
            ?: "unknown parse failure"
        return JavaUnit.ParseError("source read error: $path does not parse: $first")
    }
    // Split once: every body below is a verbatim sub-slice of these lines.
    val lines = text.split('\n').map { it.removeSuffix("\r") }
    return JavaUnit.Unit(path, lines, parsed.result.get())
}

/**
 * Lenient parse for reconstructed (decompiled) text: Vineflower occasionally
 * emits a single token JavaParser rejects (`import foo.1;`, `return this.1;`
 * for synthetic `$1` siblings — `.1` where `.`/`;` is expected). A whole-file
 * failure would then hide every member, even ones far from the bad token that
 * `jdx source` serves fine unparsed. Repair works on a copy and is always
 * length-preserving (line breaks and lengths survive, so ranges still
 * address the original lines):
 *
 * 1. [renameSyntheticClassNames] first rewrites every Vineflower synthetic
 *    anonymous-class name in identifier position (`Foo.1`, `this.12`,
 *    `new 1(this)`) to the same number of `$` characters, a legal Java
 *    identifier. A file with many anonymous classes (issue #335: `Player`
 *    has `import ...Player.1;` *and* `return new 1(this);`) therefore needs
 *    no per-token retries at all.
 * 2. Any remaining failure retries with the offending token rewritten (a
 *    numeric token becomes `$`s, anything else blanks to spaces) up to
 *    [MAX_PARSE_REPAIRS] times.
 * 3. A file that still fails is reduced to its declarations ([javaSkeleton],
 *    issue #373), so a broken place inside one body no longer costs the others.
 *
 * Slices always cut the original [text], so the shown body is ground truth
 * even when the parse needed a repair elsewhere. A repair that still fails
 * reports the error that remained after repair, not the first one. Paired
 * sources never use this — a corrupt `-sources.jar` stays an honest
 * `ParseError` (exit 5).
 */
internal fun parseJavaUnitLenient(path: String, text: String): JavaUnit =
    when (val repaired = parseJavaUnitRepaired(path, text)) {
        is JavaUnit.ParseError -> parseJavaDeclarations(path, text) ?: repaired
        else -> repaired
    }

/** Step 3 of [parseJavaUnitLenient]: the declarations alone, or `null` when they do not parse either. */
internal fun parseJavaDeclarations(path: String, text: String): JavaUnit.Unit? {
    val skeleton = javaSkeleton(text) ?: return null
    val parsed = parseJavaUnit(path, skeleton.text) as? JavaUnit.Unit ?: return null
    skeleton.restoreNames(parsed.compilationUnit)
    return parsed.copy(lines = text.split('\n').map { it.removeSuffix("\r") })
}

/** Steps 1 and 2 of [parseJavaUnitLenient]. */
private fun parseJavaUnitRepaired(path: String, text: String): JavaUnit {
    when (val strict = parseJavaUnit(path, text)) {
        is JavaUnit.Unit -> return strict
        is JavaUnit.NoSource -> return strict
        is JavaUnit.NotJava -> return strict
        is JavaUnit.ParseError -> Unit
    }
    val configuration = ParserConfiguration()
        .setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE)
    // The original lines stay the slicing ground truth; only the repair copy
    // is rewritten, so a successful repair still serves original bytes.
    val originalLines = text.split('\n').map { it.removeSuffix("\r") }
    val repair = StringBuilder(renameSyntheticClassNames(text))
    // The error to report if repair gives up: always the latest one, so the
    // message names what is actually still broken (issue #335).
    var lastMessage = "unknown parse failure"
    var repairs = 0
    fun failure(): JavaUnit.ParseError {
        val suffix = if (repairs > 0) " (after $repairs token repairs)" else ""
        return JavaUnit.ParseError("source read error: $path does not parse: $lastMessage$suffix")
    }
    repeat(MAX_PARSE_REPAIRS + 1) {
        val parsed = try {
            JavaParser(configuration)
                .parse(ParseStart.COMPILATION_UNIT, Providers.provider(repair.toString()))
        } catch (e: Exception) {
            lastMessage = e.message?.singleLine()?.take(200) ?: lastMessage
            return failure()
        }
        if (parsed.isSuccessful && parsed.result.isPresent) {
            return JavaUnit.Unit(path, originalLines, parsed.result.get())
        }
        val problem = parsed.problems.firstOrNull() ?: return failure()
        lastMessage = problem.message.singleLine().take(200)
        if (repairs == MAX_PARSE_REPAIRS) return failure()
        val token = offendingToken(problem) ?: return failure()
        if (!rewriteToken(repair, token.first, token.second)) return failure()
        repairs++
    }
    return failure()
}

/**
 * Vineflower names anonymous and local classes by their bare `$`-suffix
 * number (`Foo.1`, `new 1(this)`), which no Java parser accepts. Rewrites
 * each such number in identifier position to the same count of `$`
 * characters — a legal identifier of equal length, so every range in the
 * repaired copy still addresses the original text. A number counts as an
 * identifier only when it directly follows `identifier.` (a real float like
 * `1.5` or `0x1F.5` never starts with a letter) or `new `.
 */
internal fun renameSyntheticClassNames(text: String): String {
    val out = StringBuilder(text)
    for (match in SYNTHETIC_MEMBER_NAME.findAll(text)) rewriteDigits(out, match.groups[1]!!.range)
    for (match in SYNTHETIC_NEW_NAME.findAll(text)) rewriteDigits(out, match.groups[1]!!.range)
    return out.toString()
}

private val SYNTHETIC_MEMBER_NAME = Regex("""(?<![\w$])[A-Za-z_$][\w$]*\s*\.\s*(\d+)(?![\w$])""")
private val SYNTHETIC_NEW_NAME = Regex("""(?<![\w$])new\s+(\d+)(?![\w$])""")

private fun rewriteDigits(out: StringBuilder, range: IntRange) {
    for (i in range) out.setCharAt(i, '$')
}

/**
 * Rewrites one offending token in place: a numeric token (`1`, `.1`) turns
 * its digits into `$` so an identifier position stays filled (blanking
 * `new 1(this)` would only move the error to `(`); anything else blanks to
 * spaces via [maskRangeWithSpaces]. Returns false when nothing changed.
 */
private fun rewriteToken(repair: StringBuilder, text: String, range: com.github.javaparser.Range): Boolean {
    if (!NUMERIC_TOKEN.matches(text) || range.begin.line != range.end.line) {
        return maskRangeWithSpaces(repair, range)
    }
    var lineStart = 0
    var line = 1
    while (line < range.begin.line) {
        val next = repair.indexOf("\n", lineStart)
        if (next < 0) return false
        lineStart = next + 1
        line++
    }
    var changed = false
    for (col in range.begin.column..range.end.column) {
        val idx = lineStart + col - 1
        if (idx < 0 || idx >= repair.length) continue
        if (repair[idx].isDigit()) {
            repair.setCharAt(idx, '$')
            changed = true
        }
    }
    return changed
}

private val NUMERIC_TOKEN = Regex("""\.?\d+""")

/** Upper bound on single-token repair retries in [parseJavaUnitLenient]. */
internal const val MAX_PARSE_REPAIRS: Int = 10

/**
 * The single token that broke the parse, as its text and range, for
 * [rewriteToken]: the quoted `Found "..."` text's first occurrence inside the
 * problem's token window, else the window's first token (guaranteed progress
 * without ever blanking the window's whole run to EOF).
 */
internal fun offendingToken(problem: com.github.javaparser.Problem): Pair<String, com.github.javaparser.Range>? {
    val window = problem.location.orElse(null) ?: return null
    val quoted = Regex("Found\\s+\"([^\"]+)\"").find(problem.message)?.groupValues?.getOrNull(1)
        ?: Regex("Found\\s+'([^']+)'").find(problem.message)?.groupValues?.getOrNull(1)
    if (quoted != null) {
        for (token in window) {
            if (token.text == quoted) {
                token.range.orElse(null)?.let { return token.text to it }
            }
        }
    }
    // Fallback: the window's first real token (never whitespace, never the
    // whole window — blanking to EOF would erase the file).
    for (token in window) {
        if (token.text.isNotBlank()) {
            token.range.orElse(null)?.let { return token.text to it }
        }
    }
    return null
}

/**
 * Blanks [range] (1-based inclusive) to spaces, preserving `\n`/`\r` so line
 * breaks and line lengths — and therefore every other range — survive.
 * Returns false when nothing changed (already blank or out of bounds).
 */
internal fun maskRangeWithSpaces(repair: StringBuilder, range: com.github.javaparser.Range): Boolean {
    val lineStarts = mutableListOf(0)
    for (i in repair.indices) {
        if (repair[i] == '\n') lineStarts.add(i + 1)
    }
    fun lineLength(line: Int): Int {
        if (line < 1 || line > lineStarts.size) return -1
        val start = lineStarts[line - 1]
        val end = if (line < lineStarts.size) lineStarts[line] - 1 else repair.length
        // Exclude a trailing \r from the column math (split/\r parity above).
        return if (end > start && repair[end - 1] == '\r') end - 1 - start else end - start
    }
    var changed = false
    for (line in range.begin.line..range.end.line) {
        val len = lineLength(line)
        if (len < 0) continue
        val fromCol = if (line == range.begin.line) range.begin.column else 1
        val toCol = if (line == range.end.line) range.end.column else len + 1
        for (col in fromCol..toCol) {
            val idx = lineStarts[line - 1] + (col - 1)
            if (idx < 0 || idx >= repair.length) continue
            val ch = repair[idx]
            if (ch == '\n' || ch == '\r') continue
            if (ch != ' ') {
                repair.setCharAt(idx, ' ')
                changed = true
            }
        }
    }
    return changed
}

private fun String.singleLine(): String = replace('\n', ' ').replace('\r', ' ')

/**
 * Walks the `$`-nesting of [binaryName] down from the file's top-level
 * types. Anonymous and local classes have no binary-name segment to walk to,
 * so members declared inside them are unreachable and resolve to not-found.
 * A `$`-shape that cannot exist (empty segments, JFR-style `$$` names)
 * returns null instead of throwing.
 */
internal fun navigateToType(compilationUnit: CompilationUnit, binaryName: String): TypeDeclaration<*>? {
    val segments = binaryName.substringAfterLast('.', binaryName).split('$')
    if (segments.any { it.isEmpty() }) return null
    // A nested class decompiled alone is written as one top-level class `Outer$Inner`.
    compilationUnit.types.singleOrNull()
        ?.takeIf { segments.size > 1 && it.nameAsString == segments.joinToString("$") }
        ?.let { return it }
    var current = compilationUnit.types.firstOrNull { it.nameAsString == segments.first() }
        ?: return null
    for (nested in segments.drop(1)) {
        current = current.members.filterIsInstance<TypeDeclaration<*>>()
            .firstOrNull { it.nameAsString == nested }
            ?: return null
    }
    return current
}

/** Name-level match: methods, annotation elements and fields by declared name, `<init>` to every constructor. */
internal fun matchByName(target: TypeDeclaration<*>, ref: MemberSymbolRef): List<BodyDeclaration<*>> {
    if (ref.name == "<init>") {
        return target.members.filter {
            it.isConstructorDeclaration || it.isCompactConstructorDeclaration
        }
    }
    // Static initialisers (`<clinit>`) and anything else unnameable: no match.
    if (ref.name == "<clinit>") return emptyList()
    val found = target.members.filter { member ->
        member.isMethodDeclaration && member.asMethodDeclaration().nameAsString == ref.name ||
            member.isAnnotationMemberDeclaration &&
            member.asAnnotationMemberDeclaration().nameAsString == ref.name ||
            member.isFieldDeclaration &&
            member.asFieldDeclaration().variables.any { it.nameAsString == ref.name }
    }.toMutableList<BodyDeclaration<*>>()
    if (target.isEnumDeclaration) {
        target.asEnumDeclaration().entries
            .filter { it.nameAsString == ref.name }
            .mapTo(found) { it }
    }
    return found
}

/**
 * Signature narrowing over the name matches. An under-specified ref (no
 * parameter list) keeps every overload — the exit-2 candidate set T-022
 * renders. Otherwise arity decides first (compact record constructors take
 * their components implicitly, so arity cannot drop them; fields and enum
 * entries never match a parameterised ref at all); surviving overloads narrow further by
 * source-simple-name equality per parameter (FQ `java.lang.Object` matches
 * source `Object`) at the same array dimensions (`String...` is one; the
 * caller knows them from bytecode — issue #353), then by return type when the ref carries one (the
 * covariant/bridge disambiguator). Total disagreement with the declared
 * parameters is [JavaBodyResult.MemberNotFound], never a guess.
 */
internal fun narrowBySignature(
    candidates: List<BodyDeclaration<*>>,
    ref: MemberSymbolRef,
): List<BodyDeclaration<*>> {
    val wanted = ref.parameterTypes ?: return candidates
    val arityKept = candidates.filter { passesArity(it, wanted.size) }
    if (arityKept.size <= 1) return arityKept.filter { memberParamsMatch(it, wanted) }
    val paramsKept = preferQualified(arityKept.filter { memberParamsMatch(it, wanted) }) { member ->
        (member as? CallableDeclaration<*>)?.parameters.orEmpty().map { it.typeAsString }
    }
    if (paramsKept.isEmpty()) return emptyList()
    val returnType = ref.returnType
    if (paramsKept.size > 1 && returnType != null) {
        val returnKept = paramsKept.filter { memberReturnMatches(it, returnType.simpleName) }
        if (returnKept.isNotEmpty()) return returnKept
    }
    return paramsKept
}

/**
 * Arity gate for a parameterised ref. Compact record constructors always
 * pass — their record components are implicit, so arity cannot judge them
 * (the per-parameter check below keeps them too). Fields and enum entries
 * carry no parameter list per the grammar, so a parameterised ref never
 * matches them.
 */
private fun passesArity(member: BodyDeclaration<*>, wantedSize: Int): Boolean = when {
    member.isCompactConstructorDeclaration -> true
    member.isMethodDeclaration -> member.asMethodDeclaration().parameters.size == wantedSize
    member.isConstructorDeclaration -> member.asConstructorDeclaration().parameters.size == wantedSize
    // Annotation elements take no parameters by grammar — only a zero-arity
    // ref can name one (T-079).
    member.isAnnotationMemberDeclaration -> wantedSize == 0
    else -> false
}

private fun memberParamsMatch(member: BodyDeclaration<*>, wanted: List<TypeName>): Boolean {
    // Compact constructors take the record components implicitly: unprovable,
    // so they survive any parameterised `<init>` ref.
    if (member.isCompactConstructorDeclaration) return true
    // Annotation elements take no parameters by grammar (T-079).
    if (member.isAnnotationMemberDeclaration) return wanted.isEmpty()
    val declared = when {
        member.isMethodDeclaration -> member.asMethodDeclaration().parameters
        member.isConstructorDeclaration -> member.asConstructorDeclaration().parameters
        else -> return false
    }
    if (declared.size != wanted.size) return false
    return declared.zip(wanted).all { (source, want) ->
        // `int...` is an `int` type with a varargs flag: one dimension, like `int[]`.
        val dims = source.type.arrayLevel + if (source.isVarArgs) 1 else 0
        dims == arrayDimsOf(want) && sourceTypeKey(source.typeAsString) == typeKeyOf(want.simpleName) &&
            qualifierAgrees(source.typeAsString, want)
    }
}

/**
 * Whether the source spelling of a type can be [want]. Only a qualified spelling can say
 * no: `java.sql.Date` is not `java.util.Date`, while a bare `Date` depends on imports.
 */
internal fun qualifierAgrees(spelling: String, want: TypeName): Boolean {
    val name = sourceTypeName(spelling)
    val wanted = ((want as? TypeName.ArrayType)?.elementType ?: want).fqn
    return '.' !in name || '.' !in wanted || wanted == name || wanted.endsWith(".$name")
}

/**
 * Of overloads that all match, the ones spelled with the most qualified types. Java makes
 * one of two namesakes qualified, so for `java.sql.Date` the overload saying exactly that
 * wins over the one saying `Date`.
 */
internal fun <T> preferQualified(matches: List<T>, typesOf: (T) -> List<String>): List<T> {
    if (matches.size < 2) return matches
    val qualified = matches.map { match -> typesOf(match).count { '.' in sourceTypeName(it) } }
    return matches.filterIndexed { i, _ -> qualified[i] == qualified.max() }
}

/** Array dimensions of a ref's parameter type; 0 when it is no array. */
internal fun arrayDimsOf(type: TypeName): Int = (type as? TypeName.ArrayType)?.dimensions ?: 0

private fun memberReturnMatches(member: BodyDeclaration<*>, wantedSimpleName: String): Boolean {
    if (member.isMethodDeclaration) {
        return sourceTypeKey(member.asMethodDeclaration().typeAsString) == typeKeyOf(wantedSimpleName)
    }
    // Annotation elements are methods in bytecode with a declared return
    // type, so the same disambiguator applies (T-079).
    if (member.isAnnotationMemberDeclaration) {
        return sourceTypeKey(member.asAnnotationMemberDeclaration().typeAsString) ==
            typeKeyOf(wantedSimpleName)
    }
    return false
}

/**
 * Normalises one side of a source-vs-ref type comparison to a bare simple
 * name: strips annotations, generics, arrays and varargs, then keeps the last
 * segment (`java.lang.Object` and `Object` both key as `Object`;
 * `String...` and `String[]` both key as `String`).
 */
internal fun sourceTypeKey(sourceSpelling: String): String = typeKeyOf(sourceTypeName(sourceSpelling))

/** The type name as the source spells it, without annotations, generics, arrays and varargs. */
internal fun sourceTypeName(sourceSpelling: String): String =
    sourceSpelling.trim()
        .replace(Regex("@\\w+(\\([^)]*\\))?\\s*"), "")
        .substringBefore('<')
        .removeSuffix("...")
        .replace(Regex("(\\[\\])+$"), "")
        .trim()

internal fun typeKeyOf(spelling: String): String = spelling
    .trim()
    .removeSuffix("...")
    .replace(Regex("(\\[\\])+$"), "")
    .substringAfterLast('.')
    .substringAfterLast('$')

private fun declaredMembersOf(target: TypeDeclaration<*>): List<DeclaredSourceMember> {
    val executables = target.members.mapNotNull { member ->
        when {
            member.isMethodDeclaration -> {
                val method = member.asMethodDeclaration()
                DeclaredSourceMember(
                    SourceBodyKind.METHOD,
                    method.nameAsString,
                    method.parameters.map { it.typeAsString },
                )
            }
            member.isConstructorDeclaration -> {
                val ctor = member.asConstructorDeclaration()
                DeclaredSourceMember(
                    SourceBodyKind.CONSTRUCTOR,
                    "<init>",
                    ctor.parameters.map { it.typeAsString },
                )
            }
            member.isCompactConstructorDeclaration -> {
                DeclaredSourceMember(SourceBodyKind.CONSTRUCTOR, "<init>", emptyList())
            }
            member.isAnnotationMemberDeclaration -> {
                // Annotation elements (`String[] names() default {};`) are
                // methods in bytecode but annotation-member declarations in
                // JavaParser — without this branch every annotation type
                // would read as mismatched (T-028).
                val element = member.asAnnotationMemberDeclaration()
                DeclaredSourceMember(
                    SourceBodyKind.METHOD,
                    element.nameAsString,
                    emptyList(),
                )
            }
            else -> null
        }
    }
    // A multi-declarator field (`int a, b;`) lists one member per variable.
    val fields = target.members.filter { it.isFieldDeclaration }.flatMap { member ->
        member.asFieldDeclaration().variables.map { variable ->
            DeclaredSourceMember(SourceBodyKind.FIELD, variable.nameAsString, emptyList())
        }
    }
    val entries = if (target.isEnumDeclaration) {
        target.asEnumDeclaration().entries.map {
            DeclaredSourceMember(SourceBodyKind.ENUM_ENTRY, it.nameAsString, emptyList())
        }
    } else {
        emptyList()
    }
    // Record components (`record Point(int x, int y)`) live in the header,
    // not in the member list — but the compiler emits a field per component,
    // so the T-028 pairing lists them as fields (a removed component then
    // warns instead of passing silently).
    val components = if (target.isRecordDeclaration) {
        target.asRecordDeclaration().parameters.map {
            DeclaredSourceMember(SourceBodyKind.FIELD, it.nameAsString, emptyList())
        }
    } else {
        emptyList()
    }
    return executables + fields + entries + components
}

/** Slices one matched declaration to a verbatim [SourceBody]. */
internal fun sliceBody(loaded: JavaUnit.Unit, member: BodyDeclaration<*>, ref: MemberSymbolRef): SourceBody? {
    val range = member.range.orElse(null) ?: return null
    // Ranges are 1-based inclusive over the lines the parser itself saw, so
    // any violation is a parser invariant break, not caller error.
    if (range.begin.line < 1 || range.end.line < range.begin.line || range.end.line > loaded.lines.size) {
        return null
    }
    val text = loaded.lines.subList(range.begin.line - 1, range.end.line).joinToString("\n")
    return when {
        member.isMethodDeclaration -> {
            val method = member.asMethodDeclaration()
            SourceBody(
                SourceBodyKind.METHOD,
                method.nameAsString,
                method.parameters.map { it.typeAsString },
                method.typeAsString,
                loaded.path,
                range.begin.line,
                range.end.line,
                text,
            )
        }
        member.isConstructorDeclaration -> {
            val ctor = member.asConstructorDeclaration()
            SourceBody(
                SourceBodyKind.CONSTRUCTOR,
                "<init>",
                ctor.parameters.map { it.typeAsString },
                null,
                loaded.path,
                range.begin.line,
                range.end.line,
                text,
            )
        }
        member.isAnnotationMemberDeclaration -> {
            // Annotation elements (`String value();`) are methods in
            // bytecode but annotation-member declarations in JavaParser —
            // without this branch they slice to nothing (T-079). They take
            // no parameters by grammar; the declared type is the return.
            val element = member.asAnnotationMemberDeclaration()
            SourceBody(
                SourceBodyKind.METHOD,
                element.nameAsString,
                emptyList(),
                element.typeAsString,
                loaded.path,
                range.begin.line,
                range.end.line,
                text,
            )
        }
        member.isCompactConstructorDeclaration -> {
            SourceBody(
                SourceBodyKind.CONSTRUCTOR,
                "<init>",
                emptyList(),
                null,
                loaded.path,
                range.begin.line,
                range.end.line,
                text,
            )
        }
        member.isFieldDeclaration -> {
            SourceBody(
                SourceBodyKind.FIELD,
                ref.name,
                emptyList(),
                null,
                loaded.path,
                range.begin.line,
                range.end.line,
                text,
            )
        }
        member is EnumConstantDeclaration -> {
            SourceBody(
                SourceBodyKind.ENUM_ENTRY,
                member.nameAsString,
                emptyList(),
                null,
                loaded.path,
                range.begin.line,
                range.end.line,
                text,
            )
        }
        else -> null
    }
}

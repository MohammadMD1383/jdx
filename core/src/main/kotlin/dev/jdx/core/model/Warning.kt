package dev.jdx.core.model

/**
 * The closed set of `jdx` warning codes. Warnings are structural — agents and tests
 * branch on the code, never on message text. Adding a code is a public API change:
 * update `docs/PROPOSAL.md` §16 and the JSON envelope docs in the same commit.
 */
public enum class WarningCode {
    /** A sources jar disagrees with its binary jar's API surface (D-009). */
    SOURCES_VERSION_MISMATCH,

    /** The same FQN appears in more than one artifact (shading/relocation). */
    DUPLICATE_FQN,

    /** A class file's major version is newer than the bundled ASM can parse (the running JDK does not matter). */
    UNSUPPORTED_CLASS_VERSION,

    /** A class file failed to parse — skipped, the rest of the artifact survives. */
    CORRUPT_CLASS,

    /** A multi-release jar served a version-specific variant of a class. */
    MULTI_RELEASE_VARIANT,

    /** A supertype named by a class file is not in the workspace (T-010). */
    UNRESOLVED_SUPERTYPE,

    /**
     * A class file's own name cannot be modelled — an empty `$`-separated segment
     * (JFR `Exception$JB$$Assertion` and friends, T-065). The bytes are fine;
     * the model rejects empty nesting segments, so the class is skipped with
     * this warning instead of [CORRUPT_CLASS].
     */
    UNNAMEABLE_CLASS,

    /**
     * Project auto-discovery (T-016) found the project but could not determine its
     * dependency set from lock/metadata files, so dependency jars were omitted.
     * The project's own `build/classes`/`target/classes` roots still apply.
     */
    PROJECT_DISCOVERY_FALLBACK,

    /**
     * A jar-in-jar library (`META-INF/jars`, `META-INF/jarjar`, `BOOT-INF/lib`,
     * `WEB-INF/lib`) could not be opened — not a plain zip, or otherwise unreadable
     * (issue #188). The outer jar and the rest of the query are unaffected; the
     * subject names the nested jar as `outer.jar!path/in/jar.jar`.
     */
    NESTED_JAR_SKIPPED,

    /**
     * A line of a mapping file (`jdx mappings`, issue #230) could not be read —
     * wrong column count, a member before any class, an empty first-namespace
     * name. The line is skipped and the rest of the file is still read; the
     * message names the line number.
     */
    MAPPING_LINE_SKIPPED,

    /**
     * `jdx body --kotlin-mode lexer` (or `auto` after PSI) could not brace-match the
     * member's `.kt` file (issue #180): the body is the reconstruction instead, and
     * the message says what the lexer could not scan.
     */
    KOTLIN_LEXER_DEGRADED,

    /**
     * The default `body`/`source` ladder could not serve the class through Vineflower
     * (timeout, crash, unparseable reconstruction, `$VF:` stub — issue #335) and fell
     * back to `javap` disassembly. The message names the Vineflower failure, so the
     * downgrade is never silent; forced `--engine vineflower` exits 1 instead.
     */
    DECOMPILER_FALLBACK,

    /**
     * A Scala class's signature (its pickle, or the `.tasty` file beside it) is
     * missing, corrupt, or written in a newer format than this version reads
     * (issue #30). The class is shown as the JVM sees it; the message says why.
     * Reported once per artifact, since one cause usually affects the whole jar.
     */
    SCALA_SIGNATURE_UNREADABLE,

    /**
     * The native jdx binary (issue #31) cannot load the Kotlin compiler, so a `.kt`
     * source that the JVM build would show was not read. The answer is the
     * reconstruction or carries no KDoc, and the message says how to get the source.
     */
    KOTLIN_COMPILER_UNAVAILABLE,

    /**
     * The `.scala` lexer could not point at exactly one declaration for a Scala 2 member
     * (issue #351): none or several match, or its extent is not certain. The body is the
     * reconstruction instead, and the message says why.
     */
    SCALA_LEXER_DEGRADED,
}

/**
 * One warning emitted with a command's result. [subject] is the canonical ref of the
 * symbol the warning is about, when there is one — copy-pasteable (D-016).
 */
public data class Warning(
    public val code: WarningCode,
    public val message: String,
    public val subject: String? = null,
)

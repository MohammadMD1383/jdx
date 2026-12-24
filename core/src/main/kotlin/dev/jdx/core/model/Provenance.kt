package dev.jdx.core.model

/**
 * Where a piece of output came from — the confidence signal every answer carries (§3.5).
 * Ordered by trust: sources beat bytecode beats decompilation.
 */
public enum class Origin {
    /** Read directly from a class file via ASM — structural truth (D-009). */
    BYTECODE,

    /** Read from a `.java`/`.kt` source file — bodies, param names, docs. */
    SOURCES,

    /**
     * Brace-matched `.kt` text (`jdx body --kotlin-mode lexer|auto`), or Scala 2 source
     * found by the `.scala` lexer.
     * The bytes are the source file, but the span was not produced by PSI.
     */
    LEXER,

    /** Reconstructed by the bundled Vineflower engine. */
    DECOMPILED_VINEFLOWER,

    /** Reconstructed by the `javap` engine. */
    DECOMPILED_JAVAP,

    /** Read from the running JDK via `jrt:/` (paired with `src.zip` when present). */
    JRT,
}

/**
 * What a decompiled Kotlin class was written as, and how a member was found in it
 * (issue #358). Java classes have one form only, so their answers carry none.
 */
public enum class Reconstruction {
    /** Kotlin text of the whole class. */
    KOTLIN,

    /** Kotlin text, the member's range found by matching braces rather than by a parser. */
    KOTLIN_BRACE_MATCHED,

    /** The Kotlin class written as Java, the member's range found by the Java parser. */
    JAVA,
}

/**
 * The provenance of one answer or entity: which artifact it came from, through which
 * origin, and where in it (file and line range, when known — source-derived only).
 * Produced by every loader in `index`/`sources`/`decompile`.
 */
public data class Provenance(
    public val artifact: String,
    public val origin: Origin,
    public val file: String? = null,
    public val lineRange: IntRange? = null,
    /**
     * Multi-release feature of the class entry that answered, when that entry
     * lives under `META-INF/versions/N/`. `null` for a base entry, a non-MR
     * jar, a directory, or `jrt:/` — omitted from text and JSON so those
     * answers stay byte-identical.
     */
    public val release: Int? = null,
    /** Set for [Origin.DECOMPILED_VINEFLOWER] answers about a Kotlin class; else `null` and not printed. */
    public val reconstruction: Reconstruction? = null,
)

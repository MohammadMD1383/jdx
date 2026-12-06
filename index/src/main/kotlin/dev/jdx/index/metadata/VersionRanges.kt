package dev.jdx.index.metadata

/**
 * Version predicates for `resources --check` (issue #199): the Fabric/Quilt
 * predicate strings (`>=0.15`, `~1.20.1`, `^2.0`, `1.20.x`, `*`, several
 * terms joined by spaces) and the Maven ranges Forge and NeoForge use
 * (`[47,)`, `[1.20.1,1.21)`, `[1.0]`, several ranges joined by commas).
 *
 * Nothing is guessed: a spec this parser does not understand is a [Parsed.Bad]
 * with the reason, and the checker reports it instead of passing or failing
 * the dependency. Versions compare by their dot-separated numeric core (missing
 * parts count as 0), then a pre-release (`-beta.1`, or any other suffix) sorts
 * before the plain release; `+build` metadata is ignored.
 */
internal object VersionRanges {

    /** A parsed spec: [matches] answers whether one version satisfies it. */
    class Range(private val test: (Version) -> Boolean) {
        fun matches(version: Version): Boolean = test(version)
    }

    sealed interface Parsed {
        data class Ok(val range: Range) : Parsed
        data class Bad(val reason: String) : Parsed
    }

    /** A comparable version: numeric core plus optional pre-release identifiers. */
    data class Version(val core: List<Long>, val pre: List<String>) : Comparable<Version> {
        override fun compareTo(other: Version): Int {
            val n = maxOf(core.size, other.core.size)
            for (i in 0 until n) {
                val c = core.getOrElse(i) { 0L }.compareTo(other.core.getOrElse(i) { 0L })
                if (c != 0) return c
            }
            if (pre.isEmpty() || other.pre.isEmpty()) return other.pre.size.coerceAtMost(1) - pre.size.coerceAtMost(1)
            for (i in 0 until minOf(pre.size, other.pre.size)) {
                val c = compareIdentifier(pre[i], other.pre[i])
                if (c != 0) return c
            }
            return pre.size.compareTo(other.pre.size)
        }

        private fun compareIdentifier(a: String, b: String): Int {
            val x = a.toLongOrNull()
            val y = b.toLongOrNull()
            return when {
                x != null && y != null -> x.compareTo(y)
                x != null -> -1
                y != null -> 1
                else -> a.compareTo(b)
            }
        }
    }

    private val CORE = Regex("""^(\d+(?:\.\d+)*)(.*)$""")

    /** [text] as a [Version], or `null` when it does not start with a number (`${file.jarVersion}`, `23w13a`). */
    fun version(text: String): Version? {
        val m = CORE.matchEntire(text.trim().substringBefore('+')) ?: return null
        val core = m.groupValues[1].split('.').map { it.toLongOrNull() ?: return null }
        // A letter glued to the number (`23w13a`, a snapshot) is not a version we can order.
        if (m.groupValues[2].isNotEmpty() && m.groupValues[2][0] !in "-._") return null
        val rest = m.groupValues[2].trimStart('-', '.', '_')
        val pre = if (rest.isEmpty()) emptyList() else rest.split('.', '-').filter { it.isNotEmpty() }
        return Version(core, pre)
    }

    // -- Fabric / Quilt -------------------------------------------------------

    private val FABRIC_TERM = Regex("""^(>=|<=|>|<|=|~|\^)?(.+)$""")

    /** One Fabric/Quilt predicate string; terms separated by whitespace must all hold. */
    fun fabric(spec: String): Parsed {
        val terms = spec.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (terms.isEmpty()) return Parsed.Ok(Range { true })
        val parts = mutableListOf<(Version) -> Boolean>()
        for (term in terms) {
            if (term == "*") continue
            val m = FABRIC_TERM.matchEntire(term) ?: return Parsed.Bad("'$term' is not a version predicate")
            val op = m.groupValues[1]
            val body = m.groupValues[2]
            val pieces = body.substringBefore('+').substringBefore('-').split('.')
            val wildcard = pieces.indexOfFirst { it == "x" || it == "X" || it == "*" }
            if (wildcard >= 0) {
                if (op.isNotEmpty() && op != "=") return Parsed.Bad("'$term' mixes '$op' with a wildcard")
                if (pieces.drop(wildcard).any { it != "x" && it != "X" && it != "*" }) {
                    return Parsed.Bad("'$term' has a number after a wildcard")
                }
                val prefix = pieces.take(wildcard).map { it.toLongOrNull() ?: return Parsed.Bad("'$term' is not a version predicate") }
                if (prefix.isEmpty()) continue
                val low = Version(prefix, emptyList())
                val high = Version(prefix.dropLast(1) + (prefix.last() + 1), emptyList())
                parts.add { v -> v.release() >= low && v.release() < high }
                continue
            }
            val target = version(body) ?: return Parsed.Bad("'$body' is not a version number")
            parts.add(
                when (op) {
                    ">=" -> { v -> v >= target }
                    "<=" -> { v -> v <= target }
                    ">" -> { v -> v > target }
                    "<" -> { v -> v < target }
                    "", "=" -> { v -> v.compareTo(target) == 0 }
                    "~" -> {
                        val high = bump(target.core, if (target.core.size >= 2) 1 else 0)
                        ({ v -> v >= target && v.release() < high })
                    }
                    else -> {
                        val high = bump(target.core, 0)
                        ({ v -> v >= target && v.release() < high })
                    }
                },
            )
        }
        return Parsed.Ok(Range { v -> parts.all { it(v) } })
    }

    /** A Fabric `depends` value: one predicate string, or an array of them (any one may hold). */
    fun fabricAny(value: Any?): Parsed = when (value) {
        is String -> fabric(value)
        is List<*> -> anyOf(value.map { if (it is String) fabric(it) else Parsed.Bad("an entry is not a string") })
        else -> Parsed.Bad("the version must be a string or an array of strings")
    }

    /** A Quilt `versions` value: a string, an array (any of), or `{"any": [...]}` / `{"all": [...]}`. */
    fun quilt(value: Any?): Parsed = when (value) {
        is String -> fabric(value)
        is List<*> -> anyOf(value.map(::quilt))
        is Map<*, *> -> when {
            value.size == 1 && value["any"] is List<*> -> anyOf((value["any"] as List<*>).map(::quilt))
            value.size == 1 && value["all"] is List<*> -> allOf((value["all"] as List<*>).map(::quilt))
            else -> Parsed.Bad("a versions object must have exactly one of 'any' or 'all'")
        }
        else -> Parsed.Bad("'versions' must be a string, an array or an object")
    }

    private fun anyOf(parsed: List<Parsed>): Parsed {
        parsed.filterIsInstance<Parsed.Bad>().firstOrNull()?.let { return it }
        val ranges = parsed.map { (it as Parsed.Ok).range }
        return Parsed.Ok(Range { v -> ranges.any { it.matches(v) } })
    }

    private fun allOf(parsed: List<Parsed>): Parsed {
        parsed.filterIsInstance<Parsed.Bad>().firstOrNull()?.let { return it }
        val ranges = parsed.map { (it as Parsed.Ok).range }
        return Parsed.Ok(Range { v -> ranges.all { it.matches(v) } })
    }

    private fun Version.release(): Version = Version(core, emptyList())

    private fun bump(core: List<Long>, index: Int): Version =
        Version(core.take(index) + (core.getOrElse(index) { 0L } + 1), emptyList())

    // -- Maven (Forge / NeoForge) ---------------------------------------------

    /**
     * A Maven version range as Forge reads `versionRange`: `[a,b)`, `(,b]`,
     * `[a]`, several joined by commas (any one may hold). An empty spec, `*`,
     * or a bare version (a soft requirement in Maven) accepts every version.
     */
    fun maven(spec: String): Parsed {
        val s = spec.trim()
        if (s.isEmpty() || s == "*") return Parsed.Ok(Range { true })
        if (s[0] != '[' && s[0] != '(') {
            if (s.any { it in "[](),"} ) return Parsed.Bad("'$s' is not a Maven version range")
            return Parsed.Ok(Range { true })
        }
        val restrictions = mutableListOf<(Version) -> Boolean>()
        var i = 0
        while (i < s.length) {
            val open = s[i]
            if (open != '[' && open != '(') return Parsed.Bad("expected '[' or '(' at position ${i + 1} of '$s'")
            val close = s.indexOfAny(charArrayOf(']', ')'), i + 1)
            if (close < 0) return Parsed.Bad("'$s' has an unclosed range")
            val body = s.substring(i + 1, close)
            val lowInclusive = open == '['
            val highInclusive = s[close] == ']'
            val bounds = body.split(',')
            when (bounds.size) {
                1 -> {
                    if (!lowInclusive || !highInclusive) return Parsed.Bad("a single version '$body' must be written [$body]")
                    val exact = version(body) ?: return Parsed.Bad("'${body.trim()}' is not a version number")
                    restrictions.add { v -> v.compareTo(exact) == 0 }
                }
                2 -> {
                    val low = bounds[0].trim().takeIf { it.isNotEmpty() }
                        ?.let { version(it) ?: return Parsed.Bad("'$it' is not a version number") }
                    val high = bounds[1].trim().takeIf { it.isNotEmpty() }
                        ?.let { version(it) ?: return Parsed.Bad("'$it' is not a version number") }
                    if (low != null && high != null && low > high) return Parsed.Bad("'$s' has a lower bound above its upper bound")
                    restrictions.add { v ->
                        (low == null || if (lowInclusive) v >= low else v > low) &&
                            (high == null || if (highInclusive) v <= high else v < high)
                    }
                }
                else -> return Parsed.Bad("'[$body]' has more than two bounds")
            }
            i = close + 1
            while (i < s.length && s[i].isWhitespace()) i++
            if (i < s.length) {
                if (s[i] != ',') return Parsed.Bad("expected ',' between ranges in '$s'")
                i++
                while (i < s.length && s[i].isWhitespace()) i++
                if (i == s.length) return Parsed.Bad("'$s' ends with ','")
            }
        }
        return Parsed.Ok(Range { v -> restrictions.any { it(v) } })
    }
}

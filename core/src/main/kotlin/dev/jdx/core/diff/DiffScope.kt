package dev.jdx.core.diff

import dev.jdx.core.search.SymbolSearch

/**
 * `jdx diff --package` / `--exclude-package` (issue #338): which part of the two
 * artifacts the comparison is *about*. A Fabric API module jar ships its `mixin` and
 * `impl` packages next to the API, and a version bump that reshuffles them is not a
 * breaking change for anyone — so the scope narrows the comparison itself: the
 * counts and the `--fail-on` gate only see in-scope findings, unlike `--severity`,
 * which only narrows what is printed. The report says how many findings the scope
 * left out, so nothing disappears silently.
 *
 * A finding is in scope when its declaring type's package matches at least one
 * [packages] pattern (or [packages] is empty) and no [excludePackages] pattern.
 * A pattern matches a package and every package below it: `net.fabricmc.fabric.impl`
 * covers `net.fabricmc.fabric.impl.item`. A pattern with glob characters (`*`, `?`,
 * `[`, `{`) is matched with [SymbolSearch.matchesGlob] (`*` spans dots) against the
 * package or any of its ancestors, so `*.mixin` covers `net.fabricmc.fabric.mixin.item`.
 */
public data class DiffScope(
    public val packages: List<String> = emptyList(),
    public val excludePackages: List<String> = emptyList(),
) {
    /** True when no filter is set: every finding is in scope. */
    public val isUnscoped: Boolean get() = packages.isEmpty() && excludePackages.isEmpty()

    /** Whether [finding] belongs to the comparison this scope describes. */
    public fun includes(finding: DiffFinding): Boolean {
        if (isUnscoped) return true
        val pkg = packageOf(finding.type)
        if (packages.isNotEmpty() && packages.none { matches(it, pkg) }) return false
        return excludePackages.none { matches(it, pkg) }
    }

    public companion object {
        /** The scope that keeps everything — the default. */
        public val ALL: DiffScope = DiffScope()

        /** The package of a binary type name; the default package is the empty string. */
        internal fun packageOf(binaryName: String): String =
            binaryName.substringBefore('$').substringBeforeLast('.', missingDelimiterValue = "")

        internal fun matches(pattern: String, pkg: String): Boolean {
            if (!SymbolSearch.isGlobPattern(pattern)) return pkg == pattern || pkg.startsWith("$pattern.")
            val regex = SymbolSearch.globToRegex(pattern)
            var candidate = pkg
            while (true) {
                if (regex.matches(candidate)) return true
                if ('.' !in candidate) return false
                candidate = candidate.substringBeforeLast('.')
            }
        }
    }
}

/**
 * Display labels for the two sides of a diff (issue #338): each side's file name,
 * unless both sides share it (`26.3/minecraft-common.jar` vs
 * `26.4/minecraft-common.jar`), in which case both grow by parent directories until
 * they differ — the shortest suffix that tells them apart, never the absolute path
 * (default output must not leak the machine's layout). Segments are given leaf-last.
 * Identical paths (a self-diff) keep the bare file name on both sides.
 */
public fun distinctSideLabels(oldSegments: List<String>, newSegments: List<String>): Pair<String, String> {
    val oldLeaf = oldSegments.lastOrNull().orEmpty()
    val newLeaf = newSegments.lastOrNull().orEmpty()
    if (oldLeaf != newLeaf || oldSegments == newSegments) return oldLeaf to newLeaf
    var depth = 1
    while (true) {
        val oldLabel = oldSegments.takeLast(depth)
        val newLabel = newSegments.takeLast(depth)
        val exhausted = depth >= oldSegments.size && depth >= newSegments.size
        if (oldLabel != newLabel || exhausted) {
            return oldLabel.joinToString("/") to newLabel.joinToString("/")
        }
        depth++
    }
}

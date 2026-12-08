package dev.jdx.core.mappings

import dev.jdx.core.model.Warning

/** The mapping file formats `jdx mappings` reads (issue #230, part 1 of #227). */
public enum class MappingFormat(public val label: String) {
    /** Fabric Tiny v1: `v1\t<ns...>` header, `CLASS` / `FIELD` / `METHOD` rows. */
    TINY_V1("tiny v1"),

    /** Fabric Tiny v2: `tiny\t2\t<minor>\t<ns...>` header, indented `c` / `f` / `m` rows. */
    TINY_V2("tiny v2"),

    /** ProGuard / R8 / Mojang: `a.b.C -> x:` class rows, indented member rows. */
    PROGUARD("proguard"),

    /** Forge/MCP SRG: `PK:` / `CL:` / `FD:` / `MD:` rows (issue #261). */
    SRG("srg"),

    /** Forge/MCP TSRG v1: `a net/x/Foo` class rows, tab-indented member rows (issue #261). */
    TSRG_V1("tsrg v1"),

    /** Forge/MCP TSRG v2: `tsrg2 <ns...>` header, tab-indented member rows (issue #261). */
    TSRG_V2("tsrg v2"),
}

/** Whether a [MappedMember] is a field or a method. */
public enum class MemberKind { FIELD, METHOD }

/**
 * One field or method. [descriptor] is the JVM descriptor in the table's first
 * namespace, or `""` for a field whose file gives no descriptor (SRG, TSRG v1); [names] has one entry per namespace, `null` where the file gives no
 * name in that namespace (never a guess). `names[0]` is never null.
 */
public data class MappedMember(
    public val kind: MemberKind,
    public val descriptor: String,
    public val names: List<String?>,
)

/**
 * One class. [names] are internal names (`net/minecraft/class_1297`,
 * `a/b/Outer$Inner`), one per namespace, `null` where the file gives none.
 * `names[0]` is never null.
 */
public data class MappedClass(
    public val names: List<String?>,
    public val fields: List<MappedMember> = emptyList(),
    public val methods: List<MappedMember> = emptyList(),
)

/**
 * A parsed mapping file: its format, its namespaces in file order, every class
 * with its members, and one warning per line that was skipped.
 */
public data class MappingTable(
    public val format: MappingFormat,
    public val namespaces: List<String>,
    public val classes: List<MappedClass>,
    public val warnings: List<Warning> = emptyList(),
) {
    private val byFirstName: Map<String, MappedClass> by lazy {
        classes.associateBy { it.names[0] ?: "" }
    }

    /**
     * The class name in namespace [ns] for the first-namespace internal name
     * [firstName], or `null` when the table has no name for it there. A class
     * the table does not list at all (`java/lang/String`) keeps its name.
     */
    public fun className(firstName: String, ns: Int): String? {
        val mapped = byFirstName[firstName] ?: return firstName
        return mapped.names.getOrNull(ns)
    }

    /**
     * [descriptor] (first namespace) rewritten into namespace [ns]: every
     * `L<class>;` the table maps is replaced; a class with no name in [ns] keeps
     * its first-namespace name. Malformed text is returned unchanged.
     */
    public fun remapDescriptor(descriptor: String, ns: Int): String {
        if (ns == 0) return descriptor
        val out = StringBuilder(descriptor.length)
        var i = 0
        while (i < descriptor.length) {
            val c = descriptor[i]
            if (c == 'L') {
                val end = descriptor.indexOf(';', i)
                if (end < 0) return descriptor
                val name = descriptor.substring(i + 1, end)
                out.append('L').append(className(name, ns) ?: name).append(';')
                i = end + 1
            } else {
                out.append(c)
                i++
            }
        }
        return out.toString()
    }
}

/** A reader's answer: a table (possibly with warnings), or why the file cannot be read at all. */
public sealed interface MappingParseResult {
    /** The file parsed; skipped lines are in [MappingTable.warnings]. */
    public data class Ok(public val table: MappingTable) : MappingParseResult

    /** The header is not a mapping format jdx reads; [message] says what was seen. */
    public data class Unrecognized(public val message: String) : MappingParseResult
}

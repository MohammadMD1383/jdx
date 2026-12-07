package dev.jdx.core.mappings

import dev.jdx.core.model.Warning
import dev.jdx.core.model.WarningCode

/**
 * Reads Tiny v1, Tiny v2 and ProGuard mapping text into one [MappingTable]
 * (issue #230, part 1 of #227). Pure string work, no IO. The format is detected
 * from the first non-empty line. A bad line becomes a [WarningCode.MAPPING_LINE_SKIPPED]
 * warning naming its line number; nothing here throws on hostile input.
 *
 * Out of scope and skipped silently: Tiny parameter / local-variable / comment
 * rows, ProGuard inline frames (a member name qualified with another class).
 */
public object MappingReader {

    /** ProGuard namespaces: the original (deobfuscated) name and the obfuscated name. */
    public val PROGUARD_NAMESPACES: List<String> = listOf("original", "obfuscated")

    /** Detects the format from the header line and parses [text]. */
    public fun parse(text: String): MappingParseResult {
        val lines = text.split('\n').map { it.removeSuffix("\r") }
        val first = lines.indexOfFirst { it.isNotBlank() }
        if (first < 0) return MappingParseResult.Unrecognized("the file is empty")
        val header = lines[first]
        return when {
            header.startsWith("tiny\t") -> parseTinyV2(lines, first)
            header.startsWith("v1\t") -> parseTinyV1(lines, first)
            looksLikeProguard(lines) -> MappingParseResult.Ok(parseProguard(lines))
            else -> MappingParseResult.Unrecognized(
                "not a Tiny v1, Tiny v2 or ProGuard mapping file (first line: '${header.take(60)}')",
            )
        }
    }

    // -- Tiny v2 ----------------------------------------------------------------

    private fun parseTinyV2(lines: List<String>, headerIndex: Int): MappingParseResult {
        val header = lines[headerIndex].split('\t')
        if (header.size < 5 || header[1] != "2") {
            return MappingParseResult.Unrecognized(
                "unsupported Tiny header (expected 'tiny<TAB>2<TAB><minor><TAB><namespace><TAB><namespace>...')",
            )
        }
        val namespaces = header.drop(3)
        if (namespaces.any { it.isEmpty() } || namespaces.toSet().size != namespaces.size) {
            return MappingParseResult.Unrecognized("Tiny header has an empty or repeated namespace name")
        }
        val n = namespaces.size
        val warnings = mutableListOf<Warning>()
        val classes = mutableListOf<ClassBuilder>()
        var current: ClassBuilder? = null
        var escaped = false
        var seenClass = false
        for (index in headerIndex + 1 until lines.size) {
            val line = lines[index]
            if (line.isEmpty()) continue
            val lineNo = index + 1
            val indent = line.takeWhile { it == '\t' }.length
            val cols = line.substring(indent).split('\t')
            when (indent) {
                0 -> {
                    seenClass = true
                    if (cols[0] != "c") {
                        current = null
                        warnings += skipped(lineNo, "unknown row '${cols[0].take(20)}'")
                        continue
                    }
                    val names = names(cols.drop(1), n, escaped)
                    current = if (names == null) {
                        warnings += skipped(lineNo, "class row needs $n names with a non-empty first name, found ${cols.size - 1}")
                        null
                    } else {
                        ClassBuilder(names).also { classes += it }
                    }
                }
                1 -> {
                    if (!seenClass) {
                        if (cols[0] == "escaped-names") escaped = true
                        continue // header property
                    }
                    val kind = when (cols[0]) {
                        "f" -> MemberKind.FIELD
                        "m" -> MemberKind.METHOD
                        "c" -> continue // class comment
                        else -> {
                            warnings += skipped(lineNo, "unknown member row '${cols[0].take(20)}'")
                            continue
                        }
                    }
                    val owner = current
                    if (owner == null) {
                        warnings += skipped(lineNo, "member row without a readable class row above it")
                        continue
                    }
                    val desc = cols.getOrNull(1)?.let { if (escaped) unescape(it) else it }
                    val names = names(cols.drop(2), n, escaped)
                    if (desc.isNullOrEmpty() || names == null) {
                        warnings += skipped(lineNo, "member row needs a descriptor and $n names with a non-empty first name")
                        continue
                    }
                    owner.add(MappedMember(kind, desc, names))
                }
                else -> Unit // parameters, locals, comments: not read in this slice
            }
        }
        return MappingParseResult.Ok(
            MappingTable(MappingFormat.TINY_V2, namespaces, classes.map { it.build() }, warnings),
        )
    }

    // -- Tiny v1 ----------------------------------------------------------------

    private fun parseTinyV1(lines: List<String>, headerIndex: Int): MappingParseResult {
        val namespaces = lines[headerIndex].split('\t').drop(1)
        if (namespaces.size < 2 || namespaces.any { it.isEmpty() } || namespaces.toSet().size != namespaces.size) {
            return MappingParseResult.Unrecognized(
                "unsupported Tiny v1 header (expected 'v1<TAB><namespace><TAB><namespace>...')",
            )
        }
        val n = namespaces.size
        val warnings = mutableListOf<Warning>()
        val byName = linkedMapOf<String, ClassBuilder>()
        fun owner(name: String): ClassBuilder =
            byName.getOrPut(name) { ClassBuilder(listOf(name) + List(n - 1) { null }) }
        for (index in headerIndex + 1 until lines.size) {
            val line = lines[index]
            if (line.isBlank() || line.startsWith("#")) continue
            val lineNo = index + 1
            val cols = line.split('\t')
            when (cols[0]) {
                "CLASS" -> {
                    val names = names(cols.drop(1), n, escaped = false)
                    if (names == null) {
                        warnings += skipped(lineNo, "CLASS row needs $n names with a non-empty first name, found ${cols.size - 1}")
                        continue
                    }
                    val existing = byName[names[0]!!]
                    if (existing == null) byName[names[0]!!] = ClassBuilder(names) else existing.names = names
                }
                "FIELD", "METHOD" -> {
                    val ownerName = cols.getOrNull(1).orEmpty()
                    val desc = cols.getOrNull(2).orEmpty()
                    val names = names(cols.drop(3), n, escaped = false)
                    if (ownerName.isEmpty() || desc.isEmpty() || names == null) {
                        warnings += skipped(lineNo, "${cols[0]} row needs an owner, a descriptor and $n names with a non-empty first name")
                        continue
                    }
                    val kind = if (cols[0] == "FIELD") MemberKind.FIELD else MemberKind.METHOD
                    owner(ownerName).add(MappedMember(kind, desc, names))
                }
                else -> warnings += skipped(lineNo, "unknown row '${cols[0].take(20)}'")
            }
        }
        return MappingParseResult.Ok(
            MappingTable(MappingFormat.TINY_V1, namespaces, byName.values.map { it.build() }, warnings),
        )
    }

    // -- ProGuard ---------------------------------------------------------------

    private val CLASS_ROW = Regex("""^(\S+) -> (\S+):$""")
    private val MEMBER_ROW = Regex("""^(?:\d+:\d+:)?(\S+) ([^\s(]+)(\(([^)]*)\))?(?::\d+(?::\d+)?)? -> (\S+)$""")

    private fun looksLikeProguard(lines: List<String>): Boolean =
        lines.firstOrNull { it.isNotBlank() && !it.trimStart().startsWith("#") }
            ?.let { CLASS_ROW.matches(it.trimEnd()) } ?: false

    private fun parseProguard(lines: List<String>): MappingTable {
        val warnings = mutableListOf<Warning>()
        val classes = mutableListOf<ClassBuilder>()
        var current: ClassBuilder? = null
        for ((index, raw) in lines.withIndex()) {
            val line = raw.trimEnd()
            val trimmed = line.trimStart()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
            val lineNo = index + 1
            if (line.length == trimmed.length) {
                val m = CLASS_ROW.matchEntire(line)
                current = if (m == null) {
                    warnings += skipped(lineNo, "class row is not 'original -> obfuscated:'")
                    null
                } else {
                    ClassBuilder(listOf(internal(m.groupValues[1]), internal(m.groupValues[2])))
                        .also { classes += it }
                }
                continue
            }
            val owner = current
            if (owner == null) {
                warnings += skipped(lineNo, "member row without a readable class row above it")
                continue
            }
            val m = MEMBER_ROW.matchEntire(trimmed)
            if (m == null) {
                warnings += skipped(lineNo, "member row is not '[a:b:]type name[(params)][:c:d] -> obfuscated'")
                continue
            }
            val type = m.groupValues[1]
            val name = m.groupValues[2]
            val isMethod = m.groupValues[3].isNotEmpty()
            if ('.' in name) continue // inline frame from another class: not a member of this one
            val desc = if (isMethod) {
                val params = m.groupValues[4].split(',').map { it.trim() }.filter { it.isNotEmpty() }
                "(" + params.joinToString("") { javaTypeToDescriptor(it) } + ")" + javaTypeToDescriptor(type)
            } else {
                javaTypeToDescriptor(type)
            }
            owner.add(
                MappedMember(
                    if (isMethod) MemberKind.METHOD else MemberKind.FIELD,
                    desc,
                    listOf(name, m.groupValues[5]),
                ),
            )
        }
        return MappingTable(MappingFormat.PROGUARD, PROGUARD_NAMESPACES, classes.map { it.build() }, warnings)
    }

    private val PRIMITIVES = mapOf(
        "void" to "V", "boolean" to "Z", "byte" to "B", "char" to "C", "short" to "S",
        "int" to "I", "long" to "J", "float" to "F", "double" to "D",
    )

    /** `int[]` → `[I`, `java.lang.String` → `Ljava/lang/String;`. */
    internal fun javaTypeToDescriptor(type: String): String {
        var base = type
        var dims = 0
        while (base.endsWith("[]")) {
            base = base.dropLast(2)
            dims++
        }
        val element = PRIMITIVES[base] ?: "L${internal(base)};"
        return "[".repeat(dims) + element
    }

    private fun internal(name: String): String = name.replace('.', '/')

    // -- shared -----------------------------------------------------------------

    /** Exactly [n] names, the first non-empty; empty later names become null. */
    private fun names(cols: List<String>, n: Int, escaped: Boolean): List<String?>? {
        if (cols.size != n) return null
        val names = cols.map { col -> if (col.isEmpty()) null else if (escaped) unescape(col) else col }
        return if (names[0] == null) null else names
    }

    /** Tiny v2 `escaped-names`: `\\`, `\n`, `\r`, `\0`, `\t`. An unknown escape is kept as written. */
    internal fun unescape(text: String): String {
        if ('\\' !in text) return text
        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '\\' && i + 1 < text.length) {
                val replacement = when (text[i + 1]) {
                    '\\' -> '\\'
                    'n' -> '\n'
                    'r' -> '\r'
                    '0' -> '\u0000'
                    't' -> '\t'
                    else -> null
                }
                if (replacement != null) {
                    out.append(replacement)
                    i += 2
                    continue
                }
            }
            out.append(c)
            i++
        }
        return out.toString()
    }

    private fun skipped(lineNo: Int, why: String): Warning =
        Warning(WarningCode.MAPPING_LINE_SKIPPED, "line $lineNo skipped: $why")

    private class ClassBuilder(var names: List<String?>) {
        private val fields = mutableListOf<MappedMember>()
        private val methods = mutableListOf<MappedMember>()
        private val seen = HashSet<MappedMember>()

        fun add(member: MappedMember) {
            if (!seen.add(member)) return // R8 repeats a method once per line range
            if (member.kind == MemberKind.FIELD) fields += member else methods += member
        }

        fun build(): MappedClass = MappedClass(names, fields.toList(), methods.toList())
    }
}

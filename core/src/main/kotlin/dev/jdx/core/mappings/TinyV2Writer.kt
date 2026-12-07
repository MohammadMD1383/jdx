package dev.jdx.core.mappings

/**
 * Prints a [MappingTable] as Tiny v2 text: `tiny 2 0 <namespaces>`, then one
 * `c` row per class with its `f` / `m` rows. A missing name prints as an empty
 * column. When any name or descriptor holds a character Tiny cannot carry raw
 * (tab, newline, carriage return, NUL, backslash), the `escaped-names` property
 * is written and those characters are escaped. [MappingReader.parse] of the
 * output gives back the same classes, members and namespaces (pinned by a
 * property test); the format label becomes [MappingFormat.TINY_V2].
 */
public object TinyV2Writer {

    public fun write(table: MappingTable): String {
        val escape = needsEscaping(table)
        val sb = StringBuilder()
        sb.append("tiny\t2\t0\t").append(table.namespaces.joinToString("\t")).append('\n')
        if (escape) sb.append("\tescaped-names\n")
        fun col(text: String?): String = when {
            text == null -> ""
            escape -> escapeText(text)
            else -> text
        }
        for (cls in table.classes) {
            sb.append("c\t").append(cls.names.joinToString("\t") { col(it) }).append('\n')
            for (member in cls.fields + cls.methods) {
                sb.append('\t').append(if (member.kind == MemberKind.FIELD) "f" else "m")
                sb.append('\t').append(col(member.descriptor))
                sb.append('\t').append(member.names.joinToString("\t") { col(it) }).append('\n')
            }
        }
        return sb.toString()
    }

    private fun needsEscaping(table: MappingTable): Boolean {
        fun bad(text: String?): Boolean = text != null && text.any { it in "\t\n\r\u0000\\" }
        return table.classes.any { cls ->
            cls.names.any(::bad) || (cls.fields + cls.methods).any { m -> bad(m.descriptor) || m.names.any(::bad) }
        }
    }

    private fun escapeText(text: String): String = buildString(text.length) {
        for (c in text) {
            when (c) {
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\u0000' -> append("\\0")
                '\t' -> append("\\t")
                else -> append(c)
            }
        }
    }
}

package dev.jdx.index.scala

/** Renders constant types the same way for both signature formats. */
internal object ScalaLiterals {
    fun unit(): ScalaType = ScalaType.Ref("scala.Unit")

    fun boolean(value: Boolean): ScalaType = literal(value.toString(), "Boolean")

    fun integral(value: Long, type: String): ScalaType = literal(if (type == "Long") "${value}L" else "$value", type)

    fun float(value: Float): ScalaType = literal("${value}f", "Float")

    fun double(value: Double): ScalaType = literal("$value", "Double")

    fun char(value: Char): ScalaType = literal("'" + escape(value.toString()) + "'", "Char")

    fun string(value: String): ScalaType =
        ScalaType.Literal("\"" + escape(value) + "\"", ScalaType.Ref("java.lang.String"))

    private fun literal(text: String, type: String) = ScalaType.Literal(text, ScalaType.Ref("scala.$type"))

    private fun escape(text: String): String = buildString {
        for (char in text) {
            when {
                char == '\n' -> append("\\n")
                char == '\r' -> append("\\r")
                char == '\t' -> append("\\t")
                char == '\\' || char == '"' || char == '\'' -> append('\\').append(char)
                char.isISOControl() -> append("\\u").append(char.code.toString(16).padStart(4, '0'))
                else -> append(char)
            }
        }
    }
}

/** Renders a class, trait or object header, shared by both signature formats. */
internal object ScalaClassText {

    fun render(
        prefix: String,
        name: String,
        header: List<ScalaClause>,
        parents: List<ScalaType>,
        isCase: Boolean,
    ): String = buildString {
        append(prefix).append(' ').append(quoteScalaName(name))
        // An empty lone parameter list is how the compiler writes "no parameters".
        val lists = if (header.all { it is ScalaClause.Terms && it.parameters.isEmpty() }) emptyList() else header
        append(ScalaTypeText.clauses(lists))
        val shown = parents.filterNot { it is ScalaType.Ref && (it.path in IMPLIED || isCase && it.path in IMPLIED_BY_CASE) }
        if (shown.isNotEmpty()) {
            append(" extends ")
            append(shown.joinToString(" with ") { ScalaTypeText.type(it) })
        }
    }

    private val IMPLIED = setOf("scala.AnyRef", "java.lang.Object")
    private val IMPLIED_BY_CASE = setOf("scala.Product", "scala.Serializable", "java.io.Serializable")
}

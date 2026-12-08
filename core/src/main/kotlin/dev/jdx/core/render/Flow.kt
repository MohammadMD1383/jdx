package dev.jdx.core.render

import dev.jdx.core.model.Provenance
import dev.jdx.core.model.Warning

/** Default cap on `jdx flow` exit rows; the footer names `--limit` to see more. */
public const val DEFAULT_FLOW_LIMIT: Int = 50

/**
 * One value that can reach a method exit (issue #288, slice of #28): where the
 * returned or thrown value was produced, traced back through locals, `dup` and
 * `checkcast` inside the one method (no inter-procedural, no aliasing, no heap).
 *
 * [kind] is one word an agent can branch on: `null`, `const`, `new`, `param`,
 * `this`, `field`, `call`, `caught`, `lambda`, `concat`, `indy`, `array`,
 * `computed` or `unknown`. [detail] is the copy-pasteable part (a canonical
 * ref for `field`/`call`, a type for `new`/`caught`/`lambda`, a parameter name,
 * a rendered constant, an opcode for `computed`), `null` when the kind says
 * it all. [type] is the static type the value carries when known.
 */
public data class FlowValue(
    public val kind: String,
    public val detail: String? = null,
    public val type: String? = null,
) {
    /** `call java.lang.String#trim()`, `null`, `param s`, … */
    public fun text(): String = if (detail == null) kind else "$kind $detail"

    /** Every text fact, structurally (D-007). */
    public fun toJson(): String = buildString {
        append("{\"kind\":").append(JsonEscape.quote(kind))
        if (detail != null) append(",\"detail\":").append(JsonEscape.quote(detail))
        if (type != null) append(",\"type\":").append(JsonEscape.quote(type))
        append("}")
    }
}

/**
 * One method exit: a `throw` (`athrow`) or a value `return`. [values] are the
 * possible producers in bytecode order (more than one when paths merge).
 * [type] is the thrown type for `throw` rows (the producers' static types,
 * `|`-joined when they differ; `null` when no producer carries one) and the
 * method's return type for `return` rows. [line] is the `LineNumberTable`
 * entry when the class kept debug info.
 */
public data class FlowExit(
    public val kind: String,
    public val values: List<FlowValue>,
    public val type: String?,
    public val line: Int? = null,
) {
    /** `throw  java.lang.IllegalStateException  new java.lang.IllegalStateException  Foo.java:12`. */
    public fun textLine(file: String?): String = buildString {
        append("  ").append(kind)
        if (kind == "throw") append("  ").append(type ?: "?")
        append("  ").append(values.joinToString(" | ") { it.text() })
        location(file, line)?.let { append("  ").append(it) }
    }

    /** Every text fact, structurally (D-007). */
    public fun toJson(): String = buildString {
        append("{\"kind\":").append(JsonEscape.quote(kind))
        if (type != null) append(",\"type\":").append(JsonEscape.quote(type))
        append(",\"values\":[").append(values.joinToString(",") { it.toJson() }).append("]")
        if (line != null) append(",\"line\":").append(line)
        append("}")
    }
}

/**
 * One `try`/`catch` region of the method: the caught [type] (`any` for a
 * `finally` or `synchronized` cleanup handler), the covered line span and the
 * handler's first line, each `null` without debug info.
 */
public data class FlowHandler(
    public val type: String,
    public val startLine: Int? = null,
    public val endLine: Int? = null,
    public val handlerLine: Int? = null,
) {
    /** `catch  java.io.IOException  lines 17-18 -> Foo.java:20`. */
    public fun textLine(file: String?): String = buildString {
        append("  catch  ").append(type)
        if (startLine != null && endLine != null) {
            append("  lines ").append(startLine)
            if (endLine != startLine) append("-").append(endLine)
        }
        location(file, handlerLine)?.let { append(" -> ").append(it) }
    }

    /** Every text fact, structurally (D-007). */
    public fun toJson(): String = buildString {
        append("{\"type\":").append(JsonEscape.quote(type))
        if (startLine != null) append(",\"startLine\":").append(startLine)
        if (endLine != null) append(",\"endLine\":").append(endLine)
        if (handlerLine != null) append(",\"handlerLine\":").append(handlerLine)
        append("}")
    }
}

private fun location(file: String?, line: Int?): String? = when {
    line == null -> null
    file == null -> "line $line"
    else -> "$file:$line"
}

/**
 * The answer to `jdx flow <method>` (issue #288, slice of #28): the method's
 * declared `throws`, every `throw` site with the type it throws, every value
 * `return` with what can reach it, and the method's `try`/`catch` regions —
 * read from bytecode only (ASM, nothing loaded), one method, no
 * inter-procedural reasoning. [hasCode] is `false` for abstract and native
 * methods, which have nothing to analyse.
 */
public data class FlowReport(
    public val query: String,
    public val declaringType: String,
    public val file: String?,
    public val hasCode: Boolean,
    public val declaredThrows: List<String>,
    public val exits: List<FlowExit>,
    public val handlers: List<FlowHandler>,
    public val truncation: Truncation?,
    public val warnings: List<Warning>,
    public val provenance: List<Provenance>,
) {
    /** Text layout: header, declared throws, exit rows, catch rows, provenance, next hint. */
    public fun renderText(color: Boolean = false): String {
        val out = mutableListOf("flow of $query")
        if (declaredThrows.isNotEmpty()) out.add("declared throws: ${declaredThrows.joinToString(", ")}")
        if (!hasCode) {
            out.add("  no bytecode body (abstract or native method)")
        } else if (exits.isEmpty() && truncation == null) {
            out.add("  no throw sites and no value returns")
        }
        for (exit in exits) out.add(exit.textLine(file))
        truncation?.let { out.add("${it.shown} of ${it.total} exits shown (${it.hint} to see more)") }
        for (handler in handlers) out.add(handler.textLine(file))
        for (warning in warnings) out.add("warning ${warning.code}: ${warning.message}")
        out.add(if (provenance.isEmpty()) "source: no provenance recorded" else provenance.joinToString("\n") { it.sourceLine() })
        out.add("next: jdx body '$query'")
        val plain = out.joinToString("\n")
        return if (color) Ansi.colorizeListing(plain) else plain
    }

    /** Full JSON envelope; every text row appears here structurally (D-007). */
    public fun toJson(command: String): String {
        val resultJson = buildString {
            append("{\"query\":").append(JsonEscape.quote(query))
            append(",\"declaring\":").append(JsonEscape.quote(declaringType))
            if (file != null) append(",\"file\":").append(JsonEscape.quote(file))
            append(",\"hasCode\":").append(hasCode)
            append(",\"throws\":[").append(declaredThrows.joinToString(",") { JsonEscape.quote(it) }).append("]")
            append(",\"exits\":[").append(exits.joinToString(",") { it.toJson() }).append("]")
            append(",\"handlers\":[").append(handlers.joinToString(",") { it.toJson() }).append("]")
            append("}")
        }
        return envelopeJson(
            ok = true,
            command = command,
            query = query,
            resultJson = resultJson,
            truncation = truncation,
            warnings = warnings,
            provenance = provenance,
        )
    }
}

/**
 * Builds the report from exits in bytecode order, cutting the tail to whole
 * rows at [limit] (handlers are never cut: a method has few). An exact fit is
 * not truncation; a negative limit behaves as zero.
 */
public fun buildFlowReport(
    query: String,
    declaringType: String,
    file: String?,
    hasCode: Boolean,
    declaredThrows: List<String>,
    exits: List<FlowExit>,
    handlers: List<FlowHandler>,
    provenance: List<Provenance>,
    warnings: List<Warning> = emptyList(),
    limit: Int = DEFAULT_FLOW_LIMIT,
): FlowReport {
    val (kept, truncation) = truncateEntities(exits, limit) { total -> "--limit $total" }
    return FlowReport(
        query = query,
        declaringType = declaringType,
        file = file,
        hasCode = hasCode,
        declaredThrows = declaredThrows,
        exits = kept,
        handlers = handlers,
        truncation = truncation,
        warnings = warnings,
        provenance = provenance,
    )
}

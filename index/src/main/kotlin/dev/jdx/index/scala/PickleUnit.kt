package dev.jdx.index.scala

import dev.jdx.core.model.ScalaNames

/**
 * Reads a Scala 2 signature: the "pickle" in `@ScalaSignature` / `@ScalaLongSignature`
 * (issue #30). The format is `scala.reflect.internal.pickling.PickleFormat`: a flat
 * table of tagged, length-prefixed entries that refer to each other by index.
 *
 * Hand-written on purpose: the official reader (scalap / scala-reflect) would drag
 * scala-library into a tool that needs a few hundred lines of it.
 *
 * Input is untrusted. Every length is checked against the bytes that are there,
 * every index against the table, and all recursion runs under a [ScalaBudget].
 */
internal class PickleUnit private constructor(private val bytes: ByteArray) : ScalaUnit {

    private class Entry(val tag: Int, val start: Int, val end: Int)

    private class Symbol(
        val index: Int,
        val tag: Int,
        /** Encoded, as stored (`$plus`); a trailing space marks a private field. */
        val name: String,
        val owner: Int,
        val flags: Long,
        val privateWithin: Int?,
        val info: Int,
    ) {
        fun has(flag: Long): Boolean = flags and flag != 0L
        val decodedName: String get() = ScalaNames.decode(name)
    }

    private val budget = ScalaBudget()
    private var position = 0
    private val table: List<Entry>
    private val symbolCache = HashMap<Int, Symbol>()

    init {
        val major = nat(bytes.size)
        val minor = nat(bytes.size)
        if (major != MAJOR_VERSION || minor > MAX_MINOR_VERSION) {
            throw ScalaFormatException("Scala signature version $major.$minor is not supported")
        }
        val count = nat(bytes.size)
        // An entry is at least two bytes, so a larger count is a lie, not a big table.
        if (count > (bytes.size - position) / 2) throw ScalaFormatException("entry count $count exceeds the data")
        table = List(count) {
            if (position >= bytes.size) throw ScalaFormatException("truncated entry table")
            val tag = bytes[position++].toInt() and 0xFF
            val length = nat(bytes.size)
            if (length > bytes.size - position) throw ScalaFormatException("entry runs past the end")
            val start = position
            position += length
            Entry(tag, start, position)
        }
    }

    /** Declared symbols by owner, in file order. */
    private val declarationsByOwner: Map<Int, List<Symbol>> =
        table.indices.filter { table[it].tag in FIRST_SYMBOL..LAST_LOCAL_SYMBOL }.map(::symbol).groupBy { it.owner }

    private val classesByInternalName: Map<String, Symbol> = buildMap {
        for (index in table.indices) {
            if (table[index].tag != CLASS_SYMBOL) continue
            val symbol = symbol(index)
            internalNameOf(symbol, 0)?.let { putIfAbsent(it, symbol) }
        }
    }

    override fun declaration(internalName: String): ScalaDeclaration? {
        val symbol = classesByInternalName[internalName] ?: return null
        val declared = declarationsByOwner[symbol.index].orEmpty()
        val names = declared.mapTo(HashSet()) { it.name }
        val members = declared.mapNotNull { member ->
            try {
                memberOf(member, names)
            } catch (_: ScalaUnsupportedException) {
                null
            }
        }
        val text = try {
            classText(symbol, declared)
        } catch (_: ScalaUnsupportedException) {
            null
        }
        val (typeParameters, parents) = headerOf(symbol)
        return ScalaDeclaration(text, members, typeParameters.map { symbol(it).decodedName }, parents)
    }

    // -- table access --------------------------------------------------------------

    private fun nat(limit: Int): Int = longNat(limit).let {
        if (it > Int.MAX_VALUE) throw ScalaFormatException("number out of range")
        it.toInt()
    }

    private fun longNat(limit: Int): Long {
        var value = 0L
        var digits = 0
        while (true) {
            if (position >= limit) throw ScalaFormatException("truncated number")
            if (++digits > MAX_NAT_BYTES) throw ScalaFormatException("number too long")
            val byte = bytes[position++].toInt()
            value = (value shl 7) or (byte and 0x7F).toLong()
            if (byte and 0x80 == 0) break
        }
        if (value < 0) throw ScalaFormatException("number out of range")
        return value
    }

    private fun entry(index: Int): Entry =
        table.getOrNull(index) ?: throw ScalaFormatException("reference $index is outside the table")

    /** The entry's payload as references; only for entries that hold nothing else. */
    private fun references(index: Int): List<Int> {
        val entry = entry(index)
        budget.spend()
        position = entry.start
        return buildList { while (position < entry.end) add(nat(entry.end)) }
    }

    private fun name(index: Int): String {
        val entry = entry(index)
        if (entry.tag != TERM_NAME && entry.tag != TYPE_NAME) throw ScalaFormatException("expected a name")
        return String(bytes, entry.start, entry.end - entry.start, Charsets.UTF_8)
    }

    private fun isLocalSymbol(index: Int): Boolean = entry(index).tag in FIRST_SYMBOL..LAST_LOCAL_SYMBOL

    private fun isExternal(index: Int): Boolean = entry(index).tag.let { it == EXTERNAL || it == EXTERNAL_MODULE_CLASS }

    private fun symbol(index: Int): Symbol = symbolCache.getOrPut(index) {
        val entry = entry(index)
        if (entry.tag !in FIRST_SYMBOL..LAST_LOCAL_SYMBOL) throw ScalaFormatException("expected a symbol")
        position = entry.start
        val name = nat(entry.end)
        val owner = nat(entry.end)
        val flags = longNat(entry.end)
        val next = nat(entry.end)
        // The optional private-within reference is told apart by what it points at.
        val hasBoundary = entry(next).tag in NO_SYMBOL..EXTERNAL_MODULE_CLASS
        Symbol(index, entry.tag, name(name), owner, flags, next.takeIf { hasBoundary }, if (hasBoundary) nat(entry.end) else next)
    }

    // -- names and paths -----------------------------------------------------------

    /** `a/b/Outer$Inner`, or `null` for a class owned by a method. */
    private fun internalNameOf(symbol: Symbol, depth: Int): String? {
        budget.checkDepth(depth)
        val suffix = if (symbol.has(MODULE)) "$" else ""
        if (isExternal(symbol.owner)) {
            val packagePath = externalPath(symbol.owner, 0, decode = false).replace('.', '/')
            return (if (packagePath.isEmpty()) "" else "$packagePath/") + symbol.name + suffix
        }
        if (!isLocalSymbol(symbol.owner)) return symbol.name + suffix
        val owner = symbol(symbol.owner)
        if (owner.tag != CLASS_SYMBOL) return null
        val outer = internalNameOf(owner, depth + 1) ?: return null
        return outer + (if (outer.endsWith("$")) "" else "$") + symbol.name + suffix
    }

    private fun externalPath(index: Int, depth: Int, decode: Boolean = true): String {
        budget.checkDepth(depth)
        if (!isExternal(index)) return if (isLocalSymbol(index)) localPath(symbol(index), depth) else ""
        val parts = references(index)
        val raw = name(parts.firstOrNull() ?: throw ScalaFormatException("external reference without a name"))
        val owner = parts.getOrNull(1)?.let { externalPath(it, depth + 1, decode) } ?: ""
        return joinScalaPath(owner, if (decode) ScalaNames.decode(raw) else raw)
    }

    /** Dotted source path of a class or object in this file; a bare name for anything else. */
    private fun localPath(symbol: Symbol, depth: Int): String {
        budget.checkDepth(depth)
        if (symbol.tag != CLASS_SYMBOL && symbol.tag != MODULE_SYMBOL) return symbol.decodedName
        val owner = if (isExternal(symbol.owner) || isLocalClass(symbol.owner)) externalPath(symbol.owner, depth + 1) else ""
        return joinScalaPath(owner, symbol.decodedName)
    }

    private fun isLocalClass(index: Int): Boolean = entry(index).tag == CLASS_SYMBOL

    private fun pathOf(index: Int): String = externalPath(index, 0)

    // -- types ---------------------------------------------------------------------

    private fun type(index: Int, depth: Int = 0): ScalaType {
        budget.checkDepth(depth)
        val entry = entry(index)
        return when (entry.tag) {
            THIS_TYPE -> ScalaType.Singleton(thisPath(only(index)))
            SINGLE_TYPE -> {
                val (prefix, symbol) = pair(index)
                ScalaType.Singleton(selection(prefix, symbol, depth))
            }
            CONSTANT_TYPE -> literal(only(index))
            TYPE_REF -> typeRef(index, depth)
            REFINED_TYPE -> {
                val parts = references(index)
                val refinement = parts.firstOrNull() ?: throw ScalaFormatException("empty refinement")
                val parents = parts.drop(1).map { type(it, depth + 1) }
                val named = parents.filterNot { it is ScalaType.Ref && it.path == "scala.AnyRef" }
                val hasMembers = declarationsByOwner[refinement].orEmpty().isNotEmpty()
                if (parents.size == 1 && !hasMembers) parents.single() else ScalaType.Refined(named, hasMembers)
            }
            ANNOTATED_TYPE -> {
                // Old pickles put a symbol before the type; annotations themselves are not shown.
                val inner = references(index).firstOrNull { entry(it).tag in TYPE_TAGS }
                    ?: throw ScalaFormatException("annotated type without a type")
                type(inner, depth + 1)
            }
            EXISTENTIAL_TYPE -> existential(index, depth)
            TYPE_BOUNDS -> {
                val (low, high) = pair(index)
                wildcard(type(low, depth + 1), type(high, depth + 1))
            }
            POLY_TYPE -> {
                val parts = references(index)
                val body = type(parts.firstOrNull() ?: throw ScalaFormatException("empty polymorphic type"), depth + 1)
                if (parts.size == 1) body else ScalaType.Lambda(parts.drop(1).map { typeParameter(it, depth + 1) }, body)
            }
            NO_TYPE, NO_PREFIX, SUPER_TYPE, METHOD_TYPE, IMPLICIT_METHOD_TYPE, CLASS_INFO ->
                throw ScalaUnsupportedException("type tag ${entry.tag}")
            else -> throw ScalaFormatException("expected a type, found tag ${entry.tag}")
        }
    }

    private fun only(index: Int): Int =
        references(index).singleOrNull() ?: throw ScalaFormatException("malformed entry $index")

    private fun pair(index: Int): Pair<Int, Int> {
        val parts = references(index)
        if (parts.size != 2) throw ScalaFormatException("malformed entry $index")
        return parts[0] to parts[1]
    }

    private fun wildcard(low: ScalaType, high: ScalaType): ScalaType.Wildcard = ScalaType.Wildcard(
        low.takeUnless { it is ScalaType.Ref && it.path == "scala.Nothing" },
        high.takeUnless { it is ScalaType.Ref && it.path == "scala.Any" },
    )

    private fun thisPath(symbol: Int): String =
        if (isLocalSymbol(symbol) && !symbol(symbol).has(MODULE)) "this" else pathOf(symbol)

    /** `prefix.symbol` as a stable path. */
    private fun selection(prefix: Int, symbol: Int, depth: Int): String {
        budget.checkDepth(depth)
        val local = isLocalSymbol(symbol)
        // Modules and packages have one global path; a parameter or val is named from its prefix.
        if (!local || symbol(symbol).tag == MODULE_SYMBOL) return pathOf(symbol)
        val name = symbol(symbol).decodedName.trim()
        if (entry(prefix).tag != SINGLE_TYPE) return name
        val (outerPrefix, outer) = pair(prefix)
        return joinScalaPath(selection(outerPrefix, outer, depth + 1), name)
    }

    private fun typeRef(index: Int, depth: Int): ScalaType {
        val parts = references(index)
        if (parts.size < 2) throw ScalaFormatException("malformed type reference")
        val (prefix, target) = parts
        val arguments = parts.drop(2).map { type(it, depth + 1) }
        if (isExternal(target)) {
            val path = pathOf(target)
            if (path == "scala.<byname>" && arguments.size == 1) return ScalaType.ByName(arguments.single())
            if ((path == "scala.<repeated>" || path == "scala.<repeated...>") && arguments.size == 1) {
                return ScalaType.Repeated(arguments.single())
            }
            val viaValue = entry(prefix).tag == SINGLE_TYPE && isLocalSymbol(pair(prefix).second)
            if (viaValue) {
                val (outer, value) = pair(prefix)
                return ScalaType.Ref(selection(outer, value, depth + 1) + "." + path.substringAfterLast('.'), arguments, UNKNOWN)
            }
            if (entry(prefix).tag == TYPE_REF) {
                val owner = ScalaTypeText.type(type(prefix, depth + 1))
                return ScalaType.Ref("$owner#" + path.substringAfterLast('.'), arguments, UNKNOWN)
            }
            // A type member seen through `this` of an outside class: only its own name reads as Scala.
            if (entry(prefix).tag == THIS_TYPE && entry(only(prefix)).tag == EXTERNAL) {
                return ScalaType.Ref(path.substringAfterLast('.'), arguments, UNKNOWN)
            }
            return ScalaType.Ref(path, arguments)
        }
        val symbol = symbol(target)
        if (symbol.tag == CLASS_SYMBOL) {
            return if (symbol.has(MODULE)) ScalaType.Singleton(localPath(symbol, 0)) else ScalaType.Ref(localPath(symbol, 0), arguments)
        }
        if (symbol.tag != TYPE_SYMBOL && symbol.tag != ALIAS_SYMBOL) throw ScalaFormatException("expected a type symbol")
        val name = when (entry(prefix).tag) {
            SINGLE_TYPE -> pair(prefix).let { (outer, value) -> joinScalaPath(selection(outer, value, depth + 1), symbol.decodedName) }
            TYPE_REF -> ScalaTypeText.type(type(prefix, depth + 1)) + "#" + symbol.decodedName
            else -> symbol.decodedName
        }
        return ScalaType.Ref(name, arguments, { resolve(symbol) })
    }

    /** What a type parameter, abstract type or alias erases through. */
    private fun resolve(symbol: Symbol): ScalaType? = try {
        type(symbol.info)
    } catch (_: ScalaUnsupportedException) {
        null
    }

    private fun existential(index: Int, depth: Int): ScalaType {
        val parts = references(index)
        val body = type(parts.firstOrNull() ?: throw ScalaFormatException("empty existential"), depth + 1)
        val quantified = parts.drop(1).map(::symbol)
        // `List[_ <: Shape]` is stored as `List[_$1] forSome { type _$1 <: Shape }`.
        val wildcards = quantified.filter { it.name.startsWith("_$") }.associate { it.decodedName to type(it.info, depth + 1) }
        val replaced = replace(body, wildcards, depth)
        val rest = quantified.filterNot { it.name.startsWith("_$") }
        if (rest.isEmpty()) return replaced
        val clause = rest.joinToString("; ") { "type " + ScalaTypeText.typeParameter(typeParameter(it.index, depth + 1)) }
        return ScalaType.Existential(replaced, clause)
    }

    private fun replace(type: ScalaType, wildcards: Map<String, ScalaType>, depth: Int): ScalaType {
        budget.spend()
        budget.checkDepth(depth)
        if (type !is ScalaType.Ref) return type
        if (type.arguments.isEmpty()) return wildcards[type.path] ?: type
        return ScalaType.Ref(type.path, type.arguments.map { replace(it, wildcards, depth + 1) }, type.resolves)
    }

    private fun literal(index: Int): ScalaType {
        val entry = entry(index)
        var value = 0L
        if (entry.tag in LITERAL_BOOLEAN..LITERAL_DOUBLE) {
            if (entry.end - entry.start > Long.SIZE_BYTES) throw ScalaFormatException("constant too wide")
            // Signed big-endian: the first byte carries the sign.
            for (at in entry.start until entry.end) {
                value = if (at == entry.start) bytes[at].toLong() else (value shl 8) or (bytes[at].toLong() and 0xFF)
            }
        }
        return when (entry.tag) {
            LITERAL_UNIT -> ScalaLiterals.unit()
            LITERAL_BOOLEAN -> ScalaLiterals.boolean(value != 0L)
            LITERAL_BYTE -> ScalaLiterals.integral(value, "Byte")
            LITERAL_SHORT -> ScalaLiterals.integral(value, "Short")
            LITERAL_CHAR -> ScalaLiterals.char(value.toInt().toChar())
            LITERAL_INT -> ScalaLiterals.integral(value, "Int")
            LITERAL_LONG -> ScalaLiterals.integral(value, "Long")
            LITERAL_FLOAT -> ScalaLiterals.float(Float.fromBits(value.toInt()))
            LITERAL_DOUBLE -> ScalaLiterals.double(Double.fromBits(value))
            LITERAL_STRING -> ScalaLiterals.string(name(only(index)))
            LITERAL_NULL -> ScalaType.Ref("scala.Null")
            LITERAL_CLASS -> ScalaType.Ref("java.lang.Class", listOf(type(only(index))))
            else -> throw ScalaUnsupportedException("constant tag ${entry.tag}")
        }
    }

    // -- declarations --------------------------------------------------------------

    private fun typeParameter(index: Int, depth: Int): ScalaTypeParameter {
        val symbol = symbol(index)
        val variance = when {
            symbol.has(COVARIANT) -> "+"
            symbol.has(CONTRAVARIANT) -> "-"
            else -> ""
        }
        return ScalaTypeParameter(symbol.decodedName, variance, type(symbol.info, depth + 1))
    }

    private fun memberOf(symbol: Symbol, siblingNames: Set<String>): ScalaMember? {
        if (symbol.tag == MODULE_SYMBOL) {
            val path = localPath(symbol, 0)
            return ScalaMember(symbol.decodedName, symbol.name, ScalaMemberKind.VAL, modifiers(symbol) + "object", emptyList(), ScalaType.Singleton(path))
        }
        // Private fields end in a space; the accessor of the same name is the declaration.
        if (symbol.tag != VALUE_SYMBOL || symbol.name.endsWith(" ") || symbol.name.endsWith("\$init$")) return null
        val isAccessor = symbol.has(ACCESSOR)
        if (isAccessor && symbol.name.endsWith(SETTER_SUFFIX)) return null
        val isConstructor = symbol.name == "<init>"
        if (!symbol.has(METHOD) && !symbol.has(LAZY)) return null // private[this] field: no method behind it
        val (clauses, result) = signature(symbol.info)
        val isVar = isAccessor && (symbol.name + SETTER_SUFFIX) in siblingNames
        val (kind, keyword) = when {
            isConstructor -> ScalaMemberKind.CONSTRUCTOR to "def"
            isVar -> ScalaMemberKind.VAR to "var"
            isAccessor || symbol.has(LAZY) -> ScalaMemberKind.VAL to "val"
            else -> ScalaMemberKind.DEF to "def"
        }
        return ScalaMember(
            name = if (isConstructor) "this" else symbol.decodedName,
            jvmName = symbol.name,
            kind = kind,
            prefix = modifiers(symbol) + keyword,
            clauses = clauses,
            result = result,
        )
    }

    /** Unrolls `[A](a)(b): R`, which is stored outermost list first. */
    private fun signature(info: Int): Pair<List<ScalaClause>, ScalaType> {
        val clauses = mutableListOf<ScalaClause>()
        var current = info
        while (true) {
            budget.checkDepth(clauses.size)
            val tag = entry(current).tag
            if (tag != POLY_TYPE && tag != METHOD_TYPE && tag != IMPLICIT_METHOD_TYPE) break
            val parts = references(current)
            val next = parts.firstOrNull() ?: throw ScalaFormatException("empty method type")
            // A cycle would add clauses forever; a well-formed table always moves to another entry.
            if (next == current) throw ScalaFormatException("method type contains itself")
            val symbols = parts.drop(1)
            when {
                tag != POLY_TYPE -> clauses.add(termClause(symbols))
                symbols.isNotEmpty() -> clauses.add(ScalaClause.Types(symbols.map { typeParameter(it, 0) }))
            }
            current = next
        }
        return clauses to type(current)
    }

    private fun termClause(symbols: List<Int>): ScalaClause.Terms {
        val parameters = symbols.map(::symbol)
        return ScalaClause.Terms(
            parameters.map { ScalaParameter(it.decodedName, type(it.info), hasDefault = it.has(DEFAULT_PARAMETER)) },
            keyword = if (parameters.firstOrNull()?.has(IMPLICIT) == true) "implicit" else "",
        )
    }

    /** Modifiers in source order, each followed by a space. */
    private fun modifiers(symbol: Symbol): String = buildString {
        val boundary = symbol.privateWithin?.let { pathOf(it).substringAfterLast('.') }?.takeIf { it.isNotEmpty() }
        val scope = when {
            boundary != null -> "[$boundary]"
            symbol.has(LOCAL) -> "[this]"
            else -> ""
        }
        when {
            symbol.has(PROTECTED) -> append("protected").append(scope).append(' ')
            symbol.has(PRIVATE) || boundary != null -> append("private").append(scope).append(' ')
        }
        if (symbol.has(ABSTRACT_OVERRIDE)) append("abstract override ") else if (symbol.has(OVERRIDE)) append("override ")
        if (symbol.tag != CLASS_SYMBOL && symbol.has(DEFERRED)) append("abstract ")
        if (symbol.has(FINAL) && !symbol.has(MODULE)) append("final ")
        if (symbol.has(SEALED)) append("sealed ")
        if (symbol.has(IMPLICIT)) append("implicit ")
        if (symbol.tag != CLASS_SYMBOL && symbol.has(LAZY)) append("lazy ")
        if (symbol.tag == CLASS_SYMBOL && symbol.has(ABSTRACT) && !symbol.has(TRAIT)) append("abstract ")
        // Synthetic `apply`/`unapply` carry the flag too; only a class or object is written `case`.
        if (symbol.has(CASE) && symbol.tag != VALUE_SYMBOL) append("case ")
    }

    /** The class's type parameters (as references) and its parents. */
    private fun headerOf(symbol: Symbol): Pair<List<Int>, List<ScalaType>> {
        var info = symbol.info
        var typeParameters = emptyList<Int>()
        if (entry(info).tag == POLY_TYPE) {
            val parts = references(info)
            info = parts.firstOrNull() ?: throw ScalaFormatException("empty class type")
            typeParameters = parts.drop(1)
        }
        if (entry(info).tag != CLASS_INFO) throw ScalaFormatException("class without a class type")
        val parents = references(info).drop(1).mapNotNull { parent ->
            try {
                type(parent)
            } catch (_: ScalaUnsupportedException) {
                null
            }
        }
        return typeParameters to parents
    }

    private fun classText(symbol: Symbol, declared: List<Symbol>): String {
        val (typeParameters, parents) = headerOf(symbol)
        val keyword = when {
            symbol.has(MODULE) -> "object"
            symbol.has(TRAIT) -> "trait"
            else -> "class"
        }
        val header = buildList {
            if (typeParameters.isNotEmpty()) add(ScalaClause.Types(typeParameters.map { typeParameter(it, 0) }))
            if (keyword == "class") addAll(constructorHeader(symbol, declared))
        }
        return ScalaClassText.render(modifiers(symbol) + keyword, symbol.decodedName, header, parents, symbol.has(CASE))
    }

    /** The primary constructor's lists, each parameter marked `val`/`var` when it is a member. */
    private fun constructorHeader(symbol: Symbol, declared: List<Symbol>): List<ScalaClause> {
        val primary = declared.firstOrNull { it.name == "<init>" } ?: return emptyList()
        val clauses = try {
            signature(primary.info).first.filterIsInstance<ScalaClause.Terms>()
        } catch (_: ScalaUnsupportedException) {
            return emptyList()
        }
        val accessors = declared.filter { it.has(PARAMETER_ACCESSOR) && it.has(ACCESSOR) }.associateBy { it.decodedName }
        val setters = declared.mapTo(HashSet()) { it.name }
        return clauses.mapIndexed { index, clause ->
            clause.copy(
                parameters = clause.parameters.map { parameter ->
                    val accessor = accessors[parameter.name] ?: return@map parameter
                    val isVar = (accessor.name + SETTER_SUFFIX) in setters
                    val implied = symbol.has(CASE) && index == 0 && !isVar
                    val modifiers = modifiers(accessor) + (if (isVar) "var" else "val")
                    parameter.copy(isMember = true, modifier = if (implied) modifiers.removeSuffix("val").trim() else modifiers)
                },
            )
        }
    }

    internal companion object {
        /** Reads the raw pickle in [bytes]; throws [ScalaFormatException] when it is not one. */
        fun read(bytes: ByteArray): PickleUnit = PickleUnit(bytes)

        /**
         * Undoes the annotation encoding (`scala.reflect.internal.pickling.ByteCodecs`):
         * the pickle is cut into 7-bit groups, each stored as `group + 1` so that no
         * character is NUL, with 0x7F wrapping round to 0.
         */
        fun decodeAnnotation(parts: List<String>): ByteArray {
            val out = java.io.ByteArrayOutputStream(parts.sumOf { it.length })
            var pending = 0
            var bits = 0
            for (part in parts) {
                for (char in part) {
                    if (char.code > 0x7F) throw ScalaFormatException("signature holds a non-ASCII character")
                    val group = if (char.code == 0) 0x7F else char.code - 1
                    pending = pending or (group shl bits)
                    bits += 7
                    if (bits >= 8) {
                        out.write(pending and 0xFF)
                        pending = pending ushr 8
                        bits -= 8
                    }
                }
            }
            return out.toByteArray()
        }

        private val UNKNOWN: () -> ScalaType? = { null }

        private const val MAJOR_VERSION = 5
        private const val MAX_MINOR_VERSION = 2
        private const val MAX_NAT_BYTES = 10
        private const val SETTER_SUFFIX = "_\$eq"

        // Entry tags (PickleFormat).
        private const val TERM_NAME = 1
        private const val TYPE_NAME = 2
        private const val NO_SYMBOL = 3
        private const val TYPE_SYMBOL = 4
        private const val FIRST_SYMBOL = TYPE_SYMBOL
        private const val ALIAS_SYMBOL = 5
        private const val CLASS_SYMBOL = 6
        private const val MODULE_SYMBOL = 7
        private const val VALUE_SYMBOL = 8
        private const val LAST_LOCAL_SYMBOL = VALUE_SYMBOL
        private const val EXTERNAL = 9
        private const val EXTERNAL_MODULE_CLASS = 10
        private const val NO_TYPE = 11
        private const val NO_PREFIX = 12
        private const val THIS_TYPE = 13
        private const val SINGLE_TYPE = 14
        private const val CONSTANT_TYPE = 15
        private const val TYPE_REF = 16
        private const val TYPE_BOUNDS = 17
        private const val REFINED_TYPE = 18
        private const val CLASS_INFO = 19
        private const val METHOD_TYPE = 20
        private const val POLY_TYPE = 21
        private const val IMPLICIT_METHOD_TYPE = 22
        private const val LITERAL_UNIT = 24
        private const val LITERAL_BOOLEAN = 25
        private const val LITERAL_BYTE = 26
        private const val LITERAL_SHORT = 27
        private const val LITERAL_CHAR = 28
        private const val LITERAL_INT = 29
        private const val LITERAL_LONG = 30
        private const val LITERAL_FLOAT = 31
        private const val LITERAL_DOUBLE = 32
        private const val LITERAL_STRING = 33
        private const val LITERAL_NULL = 34
        private const val LITERAL_CLASS = 35
        private const val ANNOTATED_TYPE = 42
        private const val SUPER_TYPE = 46
        private const val EXISTENTIAL_TYPE = 48
        private val TYPE_TAGS = (NO_TYPE..IMPLICIT_METHOD_TYPE).toSet() + setOf(ANNOTATED_TYPE, SUPER_TYPE, EXISTENTIAL_TYPE)

        // Symbol flags as pickled: the low twelve are renumbered, the rest are the compiler's own.
        private const val IMPLICIT = 1L shl 0
        private const val FINAL = 1L shl 1
        private const val PRIVATE = 1L shl 2
        private const val PROTECTED = 1L shl 3
        private const val SEALED = 1L shl 4
        private const val OVERRIDE = 1L shl 5
        private const val CASE = 1L shl 6
        private const val ABSTRACT = 1L shl 7
        private const val DEFERRED = 1L shl 8
        private const val METHOD = 1L shl 9
        private const val MODULE = 1L shl 10
        private const val COVARIANT = 1L shl 16
        private const val CONTRAVARIANT = 1L shl 17
        private const val ABSTRACT_OVERRIDE = 1L shl 18
        private const val LOCAL = 1L shl 19
        private const val DEFAULT_PARAMETER = 1L shl 25
        private const val TRAIT = 1L shl 25
        private const val ACCESSOR = 1L shl 27
        private const val PARAMETER_ACCESSOR = 1L shl 29
        private const val LAZY = 1L shl 31
    }
}

package dev.jdx.index.scala

import dev.jdx.core.model.ScalaNames

/**
 * Reads the declarations out of a Scala 3 `.tasty` file (issue #30). The format is
 * `dotty.tools.tasty.TastyFormat`: a name table, then sections, of which only
 * `ASTs` matters here. Trees are tagged, and the tag's range says how to step over
 * one, so method bodies are skipped without being understood.
 *
 * Only released versions of the format are read: TASTy is backward compatible
 * within major 28, but a newer minor may use tags this reader would misread, so it
 * is refused (and the class keeps its JVM view) rather than guessed at.
 *
 * Untrusted input: lengths are checked against the enclosing tree, addresses
 * against the section, and shared-type jumps run under the [ScalaBudget].
 */
internal class TastyUnit private constructor(private val bytes: ByteArray) : ScalaUnit {

    /** A class or object definition: where its template is and what it is called. */
    private class ClassDefinition(
        val internalName: String,
        val path: String,
        val name: String,
        val isModule: Boolean,
        val template: Int,
        val modifiers: Modifiers,
        val address: Int,
    )

    private class Modifiers(val tags: Set<Int>, val within: String?) {
        operator fun contains(tag: Int): Boolean = tag in tags
    }

    private val budget = ScalaBudget()
    private var position = 0
    private val names = mutableListOf<String>()

    /** Start and end of the `ASTs` section; tree addresses are relative to the start. */
    private var astStart = 0
    private var astEnd = 0

    /** Start and end of every section, by name. */
    private val sections = HashMap<String, IntRange>()

    private val classes = LinkedHashMap<String, ClassDefinition>()

    /** Source path of every class, object and object value, by definition address. */
    private val pathsByAddress = HashMap<Int, String>()
    private val moduleClassAddresses = HashSet<Int>()

    init {
        readHeader()
        readNames()
        findTrees()
        position = astStart
        while (position < astEnd) scanStatement(astEnd, packageName = "", outer = null, outerPath = "", depth = 0)
    }

    override fun declaration(internalName: String): ScalaDeclaration? = classes[internalName]?.let(::declarationOf)

    // -- raw reading ---------------------------------------------------------------

    private fun byte(limit: Int): Int {
        if (position >= limit) throw ScalaFormatException("truncated TASTy")
        return bytes[position++].toInt() and 0xFF
    }

    private fun peek(): Int = bytes[position].toInt() and 0xFF

    /** A big-endian base-128 number whose *last* byte has the high bit set. */
    private fun longNat(limit: Int): Long {
        var value = 0L
        var digits = 0
        while (true) {
            if (++digits > MAX_NAT_BYTES) throw ScalaFormatException("number too long")
            val next = byte(limit)
            value = (value shl 7) or (next and 0x7F).toLong()
            if (next and 0x80 != 0) return value
        }
    }

    /** The signed form: the first digit's sixth bit is the sign. */
    private fun longInt(limit: Int): Long {
        val first = if (position < limit) peek() else throw ScalaFormatException("truncated TASTy")
        val start = position
        val unsigned = longNat(limit)
        val width = 7 * (position - start)
        return if (first and 0x40 != 0 && width < Long.SIZE_BITS) unsigned or (-1L shl width) else unsigned
    }

    private fun nat(limit: Int): Int {
        val value = longNat(limit)
        if (value < 0 || value > Int.MAX_VALUE) throw ScalaFormatException("number out of range")
        return value.toInt()
    }

    /** Reads a length and returns the position just past the payload. */
    private fun end(limit: Int): Int {
        val length = nat(limit)
        if (length > limit - position) throw ScalaFormatException("length runs past the end")
        return position + length
    }

    private fun name(limit: Int): String {
        val index = nat(limit)
        return names.getOrNull(index) ?: throw ScalaFormatException("name $index is outside the table")
    }

    // -- file structure ------------------------------------------------------------

    private fun readHeader() {
        for (expected in MAGIC) if (byte(bytes.size) != expected) throw ScalaFormatException("not a TASTy file")
        val major = nat(bytes.size)
        val minor = nat(bytes.size)
        val experimental = nat(bytes.size)
        if (major != MAJOR_VERSION || minor > MAX_MINOR_VERSION || experimental != 0) {
            val suffix = if (experimental != 0) "-experimental-$experimental" else ""
            throw ScalaFormatException(
                "TASTy version $major.$minor$suffix is not supported (reads up to $MAJOR_VERSION.$MAX_MINOR_VERSION)",
            )
        }
        position = end(bytes.size) // the compiler's version string
        if (bytes.size - position < UUID_BYTES) throw ScalaFormatException("truncated TASTy header")
        position += UUID_BYTES
    }

    /**
     * Names are stored decoded and may be built from earlier ones. Only forward
     * references are impossible, so resolving while reading needs no recursion.
     */
    private fun readNames() {
        val tableEnd = end(bytes.size)
        var characters = 0L
        while (position < tableEnd) {
            val tag = byte(tableEnd)
            val end = end(tableEnd)
            val text = when (tag) {
                NAME_UTF8 -> String(bytes, position, end - position, Charsets.UTF_8)
                NAME_QUALIFIED -> name(end) + "." + name(end)
                NAME_EXPANDED -> name(end) + "$$" + name(end)
                NAME_EXPAND_PREFIX -> name(end) + "$" + name(end)
                NAME_UNIQUE -> {
                    val separator = name(end)
                    val number = nat(end)
                    (if (position < end) name(end) else "") + separator + number
                }
                NAME_DEFAULT_GETTER -> name(end) + "\$default$" + (nat(end) + 1L)
                NAME_OBJECT_CLASS -> name(end) + OBJECT_MARK
                NAME_SIGNED, NAME_TARGET_SIGNED -> name(end)
                else -> "?" // accessor names of generated members, never shown
            }
            // Names that keep doubling an earlier one grow without a long input.
            characters += text.length
            if (characters > MAX_NAME_CHARACTERS) throw ScalaFormatException("name table expands too far")
            names.add(text)
            position = end
        }
    }

    private fun findTrees() {
        while (position < bytes.size) {
            val name = name(bytes.size)
            val end = end(bytes.size)
            sections.putIfAbsent(name, position until end)
            position = end
        }
        val trees = sections["ASTs"] ?: throw ScalaFormatException("no ASTs section")
        astStart = trees.first
        astEnd = trees.last + 1
    }

    /** Steps over one tree without recursion: tags 60–127 end in whatever follows them. */
    private fun skipTree(limit: Int) {
        while (true) {
            budget.spend()
            val tag = byte(limit)
            when {
                tag >= FIRST_LENGTH_TAG -> {
                    position = end(limit)
                    return
                }
                tag >= FIRST_NAT_AST_TAG -> longNat(limit)
                tag >= FIRST_AST_TAG -> Unit
                tag >= FIRST_NAT_TAG -> {
                    longNat(limit)
                    return
                }
                else -> return
            }
        }
    }

    private inline fun <T> at(address: Int, read: () -> T): T {
        if (address < 0 || address >= astEnd - astStart) throw ScalaFormatException("address $address is outside the trees")
        val saved = position
        position = astStart + address
        try {
            return read()
        } finally {
            position = saved
        }
    }

    // -- source positions (issue #351) -----------------------------------------------

    private class Positions(
        val sourceFile: String,
        val lineSizes: List<Int>,
        /** Character offsets, end exclusive, by definition address. */
        val spans: Map<Int, IntRange>,
        /** Where a definition's name is, for those that recorded it. */
        val namePoints: Map<Int, Int>,
        val docs: Map<Int, Pair<String, IntRange>>,
    ) {
        /** Offset of the first character of each line; a line's size leaves out its newline. */
        private val lineStarts: List<Int> = lineSizes.runningFold(0) { start, size -> start + size + 1 }

        fun lineOf(offset: Int): Int {
            val found = lineStarts.binarySearch(offset)
            return (if (found >= 0) found + 1 else -found - 1).coerceIn(1, maxOf(1, lineSizes.size))
        }
    }

    /** Positions are extra: a file compiled without them, or with damaged ones, has none. */
    private val positions: Positions? by lazy {
        val saved = position
        try {
            readPositions()
        } catch (_: ScalaFormatException) {
            null
        } finally {
            position = saved
        }
    }

    private fun readPositions(): Positions? {
        val section = sections["Positions"] ?: return null
        val limit = section.last + 1
        position = section.first
        val lineCount = nat(limit)
        if (lineCount > limit - position) throw ScalaFormatException("line count exceeds the data")
        val lineSizes = List(lineCount) { nat(limit) }
        val spans = HashMap<Int, IntRange>()
        val namePoints = HashMap<Int, Int>()
        var sourceFile: String? = null
        var address = 0
        var start = 0
        var end = 0
        while (position < limit) {
            budget.spend()
            val header = longInt(limit).toInt()
            if (header == SOURCE_MARKER) {
                val name = names.getOrNull(longInt(limit).toInt()) ?: throw ScalaFormatException("source name is outside the table")
                // Later markers belong to code inlined from other files.
                if (sourceFile == null) sourceFile = name
                continue
            }
            address += header shr 3
            if (header and 4 != 0) start += longInt(limit).toInt()
            if (header and 2 != 0) end += longInt(limit).toInt()
            if (header and 1 != 0) namePoints[address] = start + longInt(limit).toInt()
            if (start in 0..end) spans[address] = start until end
        }
        val file = (sourceFile ?: return null).replace('\\', '/')
        val isAbsolute = file.startsWith("/") || file.getOrNull(1) == ':'
        return Positions(if (isAbsolute) file.substringAfterLast('/') else file, lineSizes, spans, namePoints, readComments())
    }

    private fun readComments(): Map<Int, Pair<String, IntRange>> {
        val section = sections["Comments"] ?: return emptyMap()
        val limit = section.last + 1
        position = section.first
        val comments = HashMap<Int, Pair<String, IntRange>>()
        while (position < limit) {
            val address = nat(limit)
            val end = end(limit)
            val text = String(bytes, position, end - position, Charsets.UTF_8)
            position = end
            // Start and end offsets share one number, 26 bits each.
            val coordinates = longInt(limit)
            val from = (coordinates and OFFSET_MASK).toInt()
            comments[address] = text to (from until from + text.length)
        }
        return comments
    }

    /** The place of the class or object compiled to [internalName]. */
    fun typeSpan(internalName: String): ScalaSourceSpan? {
        val definition = classes[internalName] ?: return null
        return spanAt(definition.address, positions?.spans?.get(definition.address))
    }

    /** The place of [member], one of the members of [internalName]'s declaration. */
    fun memberSpan(internalName: String, member: ScalaMember): ScalaSourceSpan? {
        val known = positions ?: return null
        val own = known.spans[member.address]
        val typeAddress = classes[internalName]?.address ?: -1
        val type = known.spans[typeAddress]
        // A primary constructor is written as the class header, so that is what its span becomes.
        val isPrimary = member.kind == ScalaMemberKind.CONSTRUCTOR && member.address == primaryConstructor(internalName)
        val range = when {
            !isPrimary -> own
            type == null || type.isEmpty() -> null
            // No parameter list: from the class's annotations to its name.
            own == null || own.isEmpty() -> type.first..(known.namePoints[typeAddress] ?: type.first).coerceIn(type)
            else -> type.first..own.last
        }
        return spanAt(member.address, range)
    }

    private fun spanAt(address: Int, range: IntRange?): ScalaSourceSpan? {
        val known = positions ?: return null
        val lines = range?.takeUnless { it.isEmpty() }?.let { known.lineOf(it.first)..known.lineOf(it.last) }
        val doc = known.docs[address]?.let { (raw, at) ->
            ScalaDoc(raw.removePrefix("/**").removeSuffix("*/"), known.lineOf(at.first)..known.lineOf(at.last))
        }
        return ScalaSourceSpan(known.sourceFile, lines, doc, known.lineSizes)
    }

    private fun primaryConstructor(internalName: String): Int =
        classes[internalName]?.let { declarationOf(it).members.firstOrNull { member -> member.kind == ScalaMemberKind.CONSTRUCTOR }?.address } ?: -1

    // -- finding the classes -------------------------------------------------------

    private fun scanStatement(limit: Int, packageName: String, outer: String?, outerPath: String, depth: Int) {
        budget.checkDepth(depth)
        budget.spend()
        val address = position - astStart
        val start = position
        when (byte(limit)) {
            PACKAGE -> {
                val end = end(limit)
                val name = termPath(end, depth + 1)
                while (position < end) scanStatement(end, name, null, name, depth + 1)
                position = end
            }
            TYPEDEF -> {
                val end = end(limit)
                val stored = name(end)
                if (position < end && peek() == TEMPLATE) {
                    scanClass(end, address, stored, packageName, outer, outerPath, depth)
                }
                position = end
            }
            VALDEF -> {
                val end = end(limit)
                val name = name(end)
                skipTree(end)
                if (position < end && !isModifier(peek())) skipTree(end)
                if (OBJECT in modifiers(end)) pathsByAddress[address] = joinScalaPath(outerPath, name)
                position = end
            }
            else -> {
                position = start
                skipTree(limit)
            }
        }
    }

    private fun scanClass(
        end: Int,
        address: Int,
        stored: String,
        packageName: String,
        outer: String?,
        outerPath: String,
        depth: Int,
    ) {
        val template = position
        skipTree(end)
        val modifiers = modifiers(end)
        val isModule = OBJECT in modifiers
        val name = stored.removeSuffix(OBJECT_MARK)
        val path = joinScalaPath(outerPath, name)
        val prefix = when {
            outer == null -> if (packageName.isEmpty()) "" else packageName.split('.').joinToString("/", postfix = "/") { ScalaNames.encode(it) }
            outer.endsWith("$") -> outer
            else -> "$outer$"
        }
        val internalName = prefix + ScalaNames.encode(name) + if (isModule) "$" else ""
        pathsByAddress[address] = path
        if (isModule) moduleClassAddresses.add(address)
        classes.putIfAbsent(internalName, ClassDefinition(internalName, path, name, isModule, template, modifiers, address))

        position = template + 1
        val templateEnd = end(end)
        while (position < templateEnd) {
            when (peek()) {
                TYPEDEF, VALDEF -> scanStatement(templateEnd, packageName, internalName, path, depth + 1)
                else -> skipTree(templateEnd)
            }
        }
    }

    private fun isModifier(tag: Int): Boolean =
        tag in FIRST_MODIFIER..LAST_SIMPLE_MODIFIER || tag == TRACKED || tag == INTO ||
            tag == PRIVATE_QUALIFIED || tag == PROTECTED_QUALIFIED || tag == ANNOTATION

    private fun modifiers(limit: Int): Modifiers {
        val tags = HashSet<Int>()
        var within: String? = null
        while (position < limit) {
            val tag = peek()
            if (!isModifier(tag)) throw ScalaFormatException("expected a modifier, found tag $tag")
            if (tag == PRIVATE_QUALIFIED || tag == PROTECTED_QUALIFIED) {
                position++
                val start = position
                within = typePath(limit).substringAfterLast('.')
                position = start
                skipTree(limit)
            } else {
                skipTree(limit)
            }
            tags.add(tag)
        }
        return Modifiers(tags, within)
    }

    // -- paths ---------------------------------------------------------------------

    /** The dotted path of a class or package named by a type tree; best effort, for modifiers. */
    private fun typePath(limit: Int): String = when (val type = type(limit, 0)) {
        is ScalaType.Ref -> type.path
        is ScalaType.Singleton -> type.path
        else -> throw ScalaFormatException("expected a named type")
    }

    /** A stable path as source text: `scala.Predef`, `x`, `this`. Consumes one tree. */
    private fun termPath(limit: Int, depth: Int): String {
        budget.checkDepth(depth)
        budget.spend()
        return when (val tag = byte(limit)) {
            TERM_REF_PACKAGE, TYPE_REF_PACKAGE -> packagePath(name(limit))
            SHARED_TERM, SHARED_TYPE -> nat(limit).let { address -> at(address) { termPath(astEnd, depth + 1) } }
            TERM_REF, SELECT, SELECT_TYPE_TREE, TYPE_REF -> {
                val name = name(limit)
                joinScalaPath(termPath(limit, depth + 1).let { if (it == "this") "" else it }, name.removeSuffix(OBJECT_MARK))
            }
            TERM_REF_IN, SELECT_IN -> {
                val end = end(limit)
                val name = name(end)
                val prefix = termPath(end, depth + 1)
                position = end
                joinScalaPath(if (prefix == "this") "" else prefix, name)
            }
            TERM_REF_DIRECT, TYPE_REF_DIRECT -> definitionPath(nat(limit))
            TERM_REF_SYMBOL, TYPE_REF_SYMBOL -> {
                val address = nat(limit)
                skipTree(limit)
                definitionPath(address)
            }
            IDENT, IDENT_TYPE_TREE -> {
                name(limit)
                termPath(limit, depth + 1)
            }
            SINGLETON_TYPE_TREE -> termPath(limit, depth + 1)
            THIS, QUALIFIED_THIS -> thisPath(limit, depth)
            else -> throw ScalaUnsupportedException("path tag $tag")
        }
    }

    /** `this` of an object is that object's path; `this` of a class has no path. */
    private fun thisPath(limit: Int, depth: Int): String {
        val type = type(limit, depth + 1)
        return if (type is ScalaType.Singleton) type.path else "this"
    }

    private fun packagePath(name: String): String = name.split('.').fold("") { path, part -> joinScalaPath(path, part) }

    private fun definitionPath(address: Int): String =
        pathsByAddress[address] ?: at(address) { definitionName() }

    /** The name of the definition at the current position. */
    private fun definitionName(): String {
        val tag = byte(astEnd)
        if (tag !in setOf(VALDEF, DEFDEF, TYPEDEF, TYPE_PARAMETER, PARAMETER, BIND)) {
            throw ScalaFormatException("reference to tag $tag, which defines nothing")
        }
        return name(end(astEnd))
    }

    // -- types ---------------------------------------------------------------------

    /** Reads one type or type tree. */
    private fun type(limit: Int, depth: Int): ScalaType {
        budget.checkDepth(depth)
        budget.spend()
        val start = position
        val tag = byte(limit)
        return when (tag) {
            SHARED_TYPE, SHARED_TERM -> nat(limit).let { address -> at(address) { type(astEnd, depth + 1) } }
            IDENT, IDENT_TYPE_TREE -> {
                name(limit)
                type(limit, depth + 1)
            }
            TYPE_REF_PACKAGE -> named(packagePath(name(limit)))
            TYPE_REF, SELECT_TYPE_TREE -> {
                val name = name(limit)
                member(name, limit, depth)
            }
            TYPE_REF_IN -> {
                val end = end(limit)
                val name = name(end)
                member(name, end, depth).also { position = end }
            }
            TYPE_REF_DIRECT -> localType(nat(limit), prefix = "")
            TYPE_REF_SYMBOL -> {
                val address = nat(limit)
                localType(address, if (address in pathsByAddress) "".also { skipTree(limit) } else memberPrefix(limit, depth))
            }
            APPLIED_TYPE, APPLIED_TYPE_TREE -> applied(limit, depth)
            BY_NAME_TYPE, BY_NAME_TYPE_TREE -> ScalaType.ByName(type(limit, depth + 1))
            SINGLETON_TYPE_TREE -> ScalaType.Singleton(termPath(limit, depth + 1))
            TERM_REF_PACKAGE, TERM_REF, TERM_REF_IN, TERM_REF_DIRECT, TERM_REF_SYMBOL -> {
                position = start
                ScalaType.Singleton(termPath(limit, depth + 1))
            }
            THIS, QUALIFIED_THIS -> ScalaType.Singleton(thisPath(limit, depth))
            TYPE_BOUNDS, TYPE_BOUNDS_TREE -> bounds(limit, depth)
            ANNOTATED_TYPE, ANNOTATED_TYPE_TREE -> annotated(limit, depth)
            REFINED_TYPE, REFINED_TYPE_TREE -> refined(tag, limit, depth)
            RECURSIVE_TYPE -> type(limit, depth + 1)
            AND_TYPE, OR_TYPE -> {
                val end = end(limit)
                val left = type(end, depth + 1)
                val right = type(end, depth + 1)
                position = end
                ScalaType.Infix(if (tag == AND_TYPE) "&" else "|", left, right)
            }
            LAMBDA_TYPE_TREE -> {
                val end = end(limit)
                val parameters = buildList { while (position < end && peek() == TYPE_PARAMETER) add(typeParameter(end, depth + 1)) }
                val body = type(end, depth + 1)
                position = end
                ScalaType.Lambda(parameters, body)
            }
            LAMBDA_TYPE -> lambda(limit, depth)
            PARAMETER_TYPE -> {
                val end = end(limit)
                val binder = nat(end)
                val index = nat(end)
                position = end
                binderParameter(binder, index)
            }
            MATCH_TYPE, MATCH_TYPE_TREE -> matchType(tag, limit, depth)
            FLEXIBLE_TYPE -> {
                val end = end(limit)
                type(end, depth + 1).also { position = end }
            }
            BIND -> {
                val end = end(limit)
                ScalaType.Ref(name(end), resolves = UNKNOWN).also { position = end }
            }
            in UNIT_CONSTANT..NULL_CONSTANT, in BYTE_CONSTANT..STRING_CONSTANT, CLASS_CONSTANT -> constant(tag, limit, depth)
            else -> throw ScalaUnsupportedException("type tag $tag")
        }
    }

    private fun named(path: String): ScalaType =
        if (path.endsWith(OBJECT_MARK)) ScalaType.Singleton(path.removeSuffix(OBJECT_MARK)) else ScalaType.Ref(path)

    /** `qualifier.name`, where the qualifier is the next tree. */
    private fun member(name: String, limit: Int, depth: Int): ScalaType {
        val start = position
        val qualifier = if (position < limit) resolvedTag(depth) else throw ScalaFormatException("truncated TASTy")
        // A member of a *type* rather than of a value: `Outer#Inner`.
        if (qualifier in TYPE_QUALIFIERS) {
            val owner = type(limit, depth + 1)
            if (owner !is ScalaType.Singleton) return ScalaType.Ref(ScalaTypeText.type(owner) + "#" + name, resolves = UNKNOWN)
            return named(joinScalaPath(owner.path, name))
        }
        position = start
        val prefix = termPath(limit, depth + 1)
        if (prefix == "this") return ScalaType.Ref(name.removeSuffix(OBJECT_MARK), resolves = UNKNOWN)
        val path = joinScalaPath(prefix, name)
        // Selected from a local value (`x.Out`): what it erases to depends on the value's type.
        if (qualifier == TERM_REF_DIRECT) return ScalaType.Ref(path, resolves = UNKNOWN)
        return named(path)
    }

    /** The tag of the next tree, looking through shared references. */
    private fun resolvedTag(depth: Int): Int {
        budget.checkDepth(depth)
        budget.spend()
        val tag = peek()
        if (tag != SHARED_TYPE && tag != SHARED_TERM) return tag
        val saved = position
        position++
        val address = nat(astEnd)
        position = saved
        return at(address) { resolvedTag(depth + 1) }
    }

    /** What to print before a type member of a local value; empty for `this`. */
    private fun memberPrefix(limit: Int, depth: Int): String {
        val start = position
        return try {
            termPath(limit, depth + 1).let { if (it == "this") "" else it }
        } catch (_: ScalaUnsupportedException) {
            position = start
            skipTree(limit)
            ""
        }
    }

    /** A reference to a definition in this file. */
    private fun localType(address: Int, prefix: String): ScalaType {
        pathsByAddress[address]?.let { path ->
            return if (address in moduleClassAddresses) ScalaType.Singleton(path) else ScalaType.Ref(path)
        }
        val name = at(address) { definitionName() }
        // Members of the enclosing object need no prefix; a value's member does (`x.Out`).
        val path = if (prefix.isEmpty() || prefix in pathsByAddress.values) name else "$prefix.$name"
        return ScalaType.Ref(path, resolves = { at(address) { definitionTarget() } })
    }

    /** The bounds or alias in the type definition at the current position. */
    private fun definitionTarget(): ScalaType? {
        val tag = byte(astEnd)
        val end = end(astEnd)
        name(end)
        if (tag != TYPEDEF && tag != TYPE_PARAMETER) return null
        return try {
            type(end, 0)
        } catch (_: ScalaUnsupportedException) {
            null
        }
    }

    private fun applied(limit: Int, depth: Int): ScalaType {
        val end = end(limit)
        val constructor = type(end, depth + 1)
        val arguments = buildList { while (position < end) add(type(end, depth + 1)) }
        if (constructor !is ScalaType.Ref) throw ScalaUnsupportedException("applied type of an unnamed constructor")
        val path = constructor.path
        return when {
            arguments.size == 2 && path == "scala.|" -> ScalaType.Infix("|", arguments[0], arguments[1])
            arguments.size == 2 && path == "scala.&" -> ScalaType.Infix("&", arguments[0], arguments[1])
            arguments.size == 1 && path == "scala.<repeated>" -> ScalaType.Repeated(arguments.single())
            arguments.size == 1 && path == "scala.<byname>" -> ScalaType.ByName(arguments.single())
            else -> ScalaType.Ref(path, arguments, constructor.resolves)
        }
    }

    private fun bounds(limit: Int, depth: Int): ScalaType {
        val end = end(limit)
        val low = type(end, depth + 1)
        // One type is an alias; a second one, before any variances, is the upper bound.
        val high = if (position < end && peek() !in VARIANCES) type(end, depth + 1) else null
        position = end
        if (high == null) return low
        return ScalaType.Wildcard(
            low.takeUnless { it is ScalaType.Ref && it.path == "scala.Nothing" },
            high.takeUnless { it is ScalaType.Ref && it.path == "scala.Any" },
        )
    }

    /** Annotations are not shown, except the one that spells a vararg (`A*`). */
    private fun annotated(limit: Int, depth: Int): ScalaType {
        val end = end(limit)
        val underlying = type(end, depth + 1)
        val annotation = if (position < end) constructedType(end, depth + 1) else null
        position = end
        val isRepeated = annotation is ScalaType.Ref && annotation.path == "scala.annotation.internal.Repeated"
        val element = (underlying as? ScalaType.Ref)?.arguments?.singleOrNull()
        return if (isRepeated && element != null) ScalaType.Repeated(element) else underlying
    }

    /** The class behind `new C(…)`, read down the call's first children; `null` for any other tree. */
    private fun constructedType(limit: Int, depth: Int): ScalaType? {
        budget.checkDepth(depth)
        budget.spend()
        if (position >= limit) return null
        return when (byte(limit)) {
            APPLY, TYPE_APPLY, BLOCK -> constructedType(end(limit), depth + 1)
            SELECT_IN -> {
                val end = end(limit)
                name(end)
                constructedType(end, depth + 1)
            }
            SELECT -> {
                name(limit)
                constructedType(limit, depth + 1)
            }
            NEW -> type(limit, depth + 1)
            SHARED_TERM, SHARED_TYPE -> nat(limit).let { address -> at(address) { constructedType(astEnd, depth + 1) } }
            else -> null
        }
    }

    private fun refined(tag: Int, limit: Int, depth: Int): ScalaType {
        val end = end(limit)
        if (tag == REFINED_TYPE) name(end)
        val underlying = type(end, depth + 1)
        position = end
        return when {
            underlying is ScalaType.Refined -> underlying.copy(hasMembers = true)
            underlying is ScalaType.Ref && underlying.path in ROOT_TYPES -> ScalaType.Refined(emptyList(), true)
            else -> ScalaType.Refined(listOf(underlying), true)
        }
    }

    /** `[X] =>> body`, stored body first with the parameters behind it. */
    private fun lambda(limit: Int, depth: Int): ScalaType {
        val end = end(limit)
        val body = type(end, depth + 1)
        val parameters = buildList {
            while (position < end) {
                val bounds = type(end, depth + 1)
                add(ScalaTypeParameter(name(end), "", bounds))
            }
        }
        return ScalaType.Lambda(parameters, body)
    }

    /** The name of parameter [index] of the lambda or method type at [binder]. */
    private fun binderParameter(binder: Int, index: Int): ScalaType = at(binder) {
        val tag = byte(astEnd)
        if (tag != LAMBDA_TYPE && tag != POLY_TYPE && tag != METHOD_TYPE) throw ScalaFormatException("tag $tag binds no parameters")
        val end = end(astEnd)
        skipTree(end)
        // Each parameter is its bounds, then its name.
        repeat(index) {
            skipTree(end)
            nat(end)
        }
        skipTree(end)
        ScalaType.Ref(name(end), resolves = UNKNOWN)
    }

    private fun matchType(tag: Int, limit: Int, depth: Int): ScalaType {
        val end = end(limit)
        val leading = mutableListOf<ScalaType>()
        if (tag == MATCH_TYPE) {
            repeat(2) { leading.add(type(end, depth + 1)) }
        } else {
            while (position < end && peek() != CASE_DEFINITION) leading.add(type(end, depth + 1))
        }
        position = end
        return ScalaType.Match(leading.lastOrNull() ?: throw ScalaFormatException("match type without a scrutinee"))
    }

    private fun constant(tag: Int, limit: Int, depth: Int): ScalaType = when (tag) {
        UNIT_CONSTANT -> ScalaLiterals.unit()
        FALSE_CONSTANT -> ScalaLiterals.boolean(false)
        TRUE_CONSTANT -> ScalaLiterals.boolean(true)
        NULL_CONSTANT -> ScalaType.Ref("scala.Null")
        BYTE_CONSTANT -> ScalaLiterals.integral(longInt(limit), "Byte")
        SHORT_CONSTANT -> ScalaLiterals.integral(longInt(limit), "Short")
        CHAR_CONSTANT -> ScalaLiterals.char(nat(limit).toChar())
        INT_CONSTANT -> ScalaLiterals.integral(longInt(limit), "Int")
        LONG_CONSTANT -> ScalaLiterals.integral(longInt(limit), "Long")
        FLOAT_CONSTANT -> ScalaLiterals.float(Float.fromBits(longInt(limit).toInt()))
        DOUBLE_CONSTANT -> ScalaLiterals.double(Double.fromBits(longInt(limit)))
        STRING_CONSTANT -> ScalaLiterals.string(name(limit))
        else -> ScalaType.Ref("java.lang.Class", listOf(type(limit, depth + 1)))
    }

    // -- declarations --------------------------------------------------------------

    private fun declarationOf(definition: ClassDefinition): ScalaDeclaration {
        position = definition.template + 1
        val end = end(astEnd)
        val headerStart = position
        val header = mutableListOf<ScalaClause>()
        val parents = mutableListOf<ScalaType>()
        val text = try {
            headerText(definition, end, header, parents)
        } catch (_: ScalaUnsupportedException) {
            null
        }
        // The members follow the header whether or not the header could be read.
        position = headerStart
        while (position < end && peek() !in STATEMENTS) skipTree(end)
        val members = mutableListOf<ScalaMember>()
        while (position < end) {
            val start = position
            val member = try {
                statement(end)
            } catch (_: ScalaUnsupportedException) {
                position = start
                skipTree(end)
                null
            }
            member?.let(members::add)
        }
        // A trait or class parameter that is a member has an accessor but no VALDEF of its own.
        val fromHeader = header.filterIsInstance<ScalaClause.Terms>().flatMap { it.parameters }.mapNotNull(::accessorOf)
        val typeParameters = header.filterIsInstance<ScalaClause.Types>().flatMap { it.parameters }.map { it.name }
        return ScalaDeclaration(text, fromHeader + members, typeParameters, parents)
    }

    /** Reads the parameters into [header], then the [parents], and renders the declaration line. */
    private fun headerText(definition: ClassDefinition, end: Int, header: MutableList<ScalaClause>, parents: MutableList<ScalaType>): String {
        clauses(end, isClassHeader = true, isCase = CASE in definition.modifiers, into = header)
        parents.addAll(parents(end))
        val keyword = when {
            definition.isModule -> "object"
            TRAIT in definition.modifiers -> "trait"
            ENUM in definition.modifiers && CASE !in definition.modifiers -> "enum"
            else -> "class"
        }
        val shownParents = if (keyword == "enum") parents.filterNot { it is ScalaType.Ref && it.path == "scala.reflect.Enum" } else parents
        return ScalaClassText.render(
            modifiers(definition.modifiers, isClass = true, isEnum = keyword == "enum") + keyword,
            definition.name,
            header,
            shownParents,
            CASE in definition.modifiers,
        )
    }

    private fun accessorOf(parameter: ScalaParameter): ScalaMember? {
        if (!parameter.isMember) return null
        val isVar = parameter.modifier.endsWith("var")
        val prefix = parameter.modifier.removeSuffix("var").removeSuffix("val").trim()
        return ScalaMember(
            name = parameter.name,
            jvmName = ScalaNames.encode(parameter.name),
            kind = if (isVar) ScalaMemberKind.VAR else ScalaMemberKind.VAL,
            prefix = (if (prefix.isEmpty()) "" else "$prefix ") + if (isVar) "var" else "val",
            clauses = emptyList(),
            result = parameter.type,
            address = parameter.address,
        )
    }

    private fun parents(end: Int): List<ScalaType> {
        val parents = mutableListOf<ScalaType>()
        while (position < end) {
            when (peek()) {
                SELF_DEFINITION -> {
                    skipTree(end)
                    if (position < end && peek() == SPLIT_CLAUSE) position++
                    break
                }
                SPLIT_CLAUSE -> {
                    position++
                    break
                }
                in STATEMENTS -> break
            }
            val start = position
            val parent = try {
                constructedType(end, 0) ?: run {
                    position = start
                    type(end, 0)
                }
            } catch (_: ScalaUnsupportedException) {
                null
            }
            parent?.let(parents::add)
            position = start
            skipTree(end)
        }
        return parents
    }

    /** One template statement as a member, or `null` when it is not one the class file shows. */
    private fun statement(limit: Int): ScalaMember? {
        val start = position
        val tag = byte(limit)
        if (tag != DEFDEF && tag != VALDEF) {
            position = start
            skipTree(limit)
            return null
        }
        val end = end(limit)
        val name = name(end)
        val clauses = mutableListOf<ScalaClause>()
        if (tag == DEFDEF) clauses(end, isClassHeader = false, isCase = false, into = clauses)
        // The result type needs the position back even when it is a shape this reader skips.
        val resultStart = position
        skipTree(end)
        val afterResult = position
        val hasBody = position < end && !isModifier(peek())
        if (hasBody) skipTree(end)
        val modifiers = modifiers(end)
        position = resultStart
        val result = type(afterResult, 0)
        position = end
        // The setter of a var folds into the var; its getter has the same name without `_=`.
        if (FIELD_ACCESSOR in modifiers && name.endsWith("_=")) return null
        val isConstructor = name == "<init>"
        val isObject = OBJECT in modifiers
        val kind = when {
            isConstructor -> ScalaMemberKind.CONSTRUCTOR
            tag == DEFDEF -> ScalaMemberKind.DEF
            MUTABLE in modifiers -> ScalaMemberKind.VAR
            else -> ScalaMemberKind.VAL
        }
        val keyword = when {
            isConstructor -> "def"
            GIVEN in modifiers -> "given"
            isObject -> "object"
            tag == DEFDEF -> "def"
            kind == ScalaMemberKind.VAR -> "var"
            else -> "val"
        }
        val isAbstract = !hasBody && !isConstructor && !isObject
        val prefix = modifiers(modifiers, isClass = false, isEnum = false, isAbstract = isAbstract) + keyword
        return ScalaMember(
            name = if (isConstructor) "this" else name,
            jvmName = if (isConstructor) name else ScalaNames.encode(name),
            kind = kind,
            prefix = prefix,
            clauses = if (isConstructor) clauses.filterIsInstance<ScalaClause.Terms>() else clauses,
            result = result,
            extensionClauses = if (EXTENSION in modifiers) receiverClauses(clauses) else 0,
            address = start - astStart,
        )
    }

    /** `extension [A](xs: List[A])` ends with its first list that is not `using`. */
    private fun receiverClauses(clauses: List<ScalaClause>): Int =
        clauses.indexOfFirst { it is ScalaClause.Terms && it.keyword != "using" } + 1

    /** Reads parameter lists up to the first tree that is not one. */
    private fun clauses(limit: Int, isClassHeader: Boolean, isCase: Boolean, into: MutableList<ScalaClause>) {
        val types = mutableListOf<ScalaTypeParameter>()
        val terms = mutableListOf<ScalaParameter>()
        var keyword = ""
        fun flush() {
            if (types.isNotEmpty()) into.add(ScalaClause.Types(types.toList()))
            if (terms.isNotEmpty()) into.add(ScalaClause.Terms(terms.toList(), keyword))
            types.clear()
            terms.clear()
            keyword = ""
        }
        while (position < limit) {
            when (peek()) {
                TYPE_PARAMETER -> {
                    if (terms.isNotEmpty()) flush()
                    types.add(typeParameter(limit, 0))
                }
                PARAMETER -> {
                    if (types.isNotEmpty()) flush()
                    val address = position - astStart
                    position++
                    val end = end(limit)
                    val name = name(end)
                    val type = type(end, 0)
                    val modifiers = modifiers(end)
                    if (ERASED in modifiers) throw ScalaUnsupportedException("erased parameter")
                    if (GIVEN in modifiers) keyword = "using" else if (IMPLICIT in modifiers) keyword = "implicit"
                    val isFirstList = into.none { it is ScalaClause.Terms }
                    val isMember = isClassHeader && !(PRIVATE in modifiers && LOCAL in modifiers && MUTABLE !in modifiers)
                    val modifier = when {
                        isMember -> memberModifier(modifiers, isCase && isFirstList)
                        INLINE in modifiers -> "inline"
                        else -> ""
                    }
                    terms.add(ScalaParameter(name, type, HAS_DEFAULT in modifiers, modifier, isMember, address))
                }
                EMPTY_CLAUSE -> {
                    flush()
                    position++
                    into.add(ScalaClause.Terms(emptyList()))
                }
                SPLIT_CLAUSE -> {
                    // In a class header this may instead end the header; `parents` accepts that too.
                    flush()
                    position++
                }
                else -> break
            }
        }
        flush()
    }

    /** `val`, `private var`, …; empty for a public case class parameter, whose `val` is implied. */
    private fun memberModifier(modifiers: Modifiers, impliesVal: Boolean): String {
        val access = modifiers(modifiers, isClass = false, isEnum = false).trim()
            .removeSuffix("implicit").trim() // the list says `implicit` once for all of them
        val keyword = if (MUTABLE in modifiers) "var" else if (impliesVal) "" else "val"
        return listOf(access, keyword).filter { it.isNotEmpty() }.joinToString(" ")
    }

    private fun typeParameter(limit: Int, depth: Int): ScalaTypeParameter {
        position++ // the TYPE_PARAMETER tag, which every caller has just seen
        val end = end(limit)
        val name = name(end)
        val bounds = type(end, depth + 1)
        val modifiers = modifiers(end)
        val variance = if (COVARIANT in modifiers) "+" else if (CONTRAVARIANT in modifiers) "-" else ""
        return ScalaTypeParameter(name, variance, bounds)
    }

    /** Modifiers in source order, each followed by a space. */
    private fun modifiers(
        modifiers: Modifiers,
        isClass: Boolean,
        isEnum: Boolean,
        isAbstract: Boolean = false,
    ): String = buildString {
        val scope = modifiers.within?.let { "[$it]" } ?: if (LOCAL in modifiers) "[this]" else ""
        when {
            PROTECTED in modifiers || PROTECTED_QUALIFIED in modifiers -> append("protected").append(scope).append(' ')
            PRIVATE in modifiers || PRIVATE_QUALIFIED in modifiers -> append("private").append(scope).append(' ')
        }
        if (OVERRIDE in modifiers) append("override ")
        if (isAbstract) append("abstract ")
        if (FINAL in modifiers && OBJECT !in modifiers && !isEnum) append("final ")
        if (SEALED in modifiers && !isEnum) append("sealed ")
        if (OPEN in modifiers) append("open ")
        if (IMPLICIT in modifiers) append("implicit ")
        if (TRANSPARENT in modifiers) append("transparent ")
        if (INLINE in modifiers) append("inline ")
        if (LAZY in modifiers && GIVEN !in modifiers) append("lazy ")
        if (isClass && ABSTRACT in modifiers && TRAIT !in modifiers && !isEnum) append("abstract ")
        // Synthetic members carry the flag too; only a class or object is written `case`.
        if (CASE in modifiers && (isClass || OBJECT in modifiers)) append("case ")
    }

    internal companion object {
        /** Reads a whole `.tasty` file; throws [ScalaFormatException] when it cannot. */
        fun read(bytes: ByteArray): TastyUnit = try {
            TastyUnit(bytes)
        } catch (failure: ScalaUnsupportedException) {
            // Package and boundary names have one shape; another one means damage, not a newer feature.
            throw ScalaFormatException("unexpected ${failure.message}")
        }

        /** Marks an object's class in a name; not a character any Scala name can hold. */
        private const val OBJECT_MARK = "\u0000object"

        private val UNKNOWN: () -> ScalaType? = { null }
        private val ROOT_TYPES = setOf("scala.AnyRef", "java.lang.Object")

        private val MAGIC = intArrayOf(0x5C, 0xA1, 0xAB, 0x1F)
        private const val MAJOR_VERSION = 28
        private const val MAX_MINOR_VERSION = 10
        private const val UUID_BYTES = 16
        private const val MAX_NAT_BYTES = 10
        /** In the `Positions` section: the next number names a source file. */
        private const val SOURCE_MARKER = 4
        private const val OFFSET_MASK = (1L shl 26) - 1
        private const val MAX_NAME_CHARACTERS = 16_000_000L

        // Name tags.
        private const val NAME_UTF8 = 1
        private const val NAME_QUALIFIED = 2
        private const val NAME_EXPANDED = 3
        private const val NAME_EXPAND_PREFIX = 4
        private const val NAME_UNIQUE = 10
        private const val NAME_DEFAULT_GETTER = 11
        private const val NAME_OBJECT_CLASS = 23
        private const val NAME_TARGET_SIGNED = 62
        private const val NAME_SIGNED = 63

        // Tree tags, by category: bare tag; tag + number; tag + tree; tag + number + tree; tag + length.
        private const val UNIT_CONSTANT = 2
        private const val FALSE_CONSTANT = 3
        private const val TRUE_CONSTANT = 4
        private const val NULL_CONSTANT = 5
        private const val PRIVATE = 6
        private const val FIRST_MODIFIER = PRIVATE
        private const val PROTECTED = 8
        private const val ABSTRACT = 9
        private const val FINAL = 10
        private const val SEALED = 11
        private const val CASE = 12
        private const val IMPLICIT = 13
        private const val LAZY = 14
        private const val OVERRIDE = 15
        private const val INLINE = 17
        private const val OBJECT = 19
        private const val TRAIT = 20
        private const val ENUM = 21
        private const val LOCAL = 22
        private const val MUTABLE = 25
        private const val FIELD_ACCESSOR = 26
        private const val COVARIANT = 28
        private const val CONTRAVARIANT = 29
        private const val HAS_DEFAULT = 31
        private const val STABLE = 32
        private const val ERASED = 34
        private const val EXTENSION = 36
        private const val GIVEN = 37
        private const val OPEN = 40
        private const val TRANSPARENT = 42
        private const val LAST_SIMPLE_MODIFIER = 44
        private const val EMPTY_CLAUSE = 45
        private const val SPLIT_CLAUSE = 46
        private const val TRACKED = 47
        private const val INTO = 49
        private val VARIANCES = setOf(STABLE, COVARIANT, CONTRAVARIANT)

        private const val FIRST_NAT_TAG = 60
        private const val SHARED_TERM = 60
        private const val SHARED_TYPE = 61
        private const val TERM_REF_DIRECT = 62
        private const val TYPE_REF_DIRECT = 63
        private const val TERM_REF_PACKAGE = 64
        private const val TYPE_REF_PACKAGE = 65
        private const val BYTE_CONSTANT = 67
        private const val SHORT_CONSTANT = 68
        private const val CHAR_CONSTANT = 69
        private const val INT_CONSTANT = 70
        private const val LONG_CONSTANT = 71
        private const val FLOAT_CONSTANT = 72
        private const val DOUBLE_CONSTANT = 73
        private const val STRING_CONSTANT = 74

        private const val FIRST_AST_TAG = 90
        private const val THIS = 90
        private const val QUALIFIED_THIS = 91
        private const val CLASS_CONSTANT = 92
        private const val BY_NAME_TYPE = 93
        private const val BY_NAME_TYPE_TREE = 94
        private const val NEW = 95
        private const val PRIVATE_QUALIFIED = 98
        private const val PROTECTED_QUALIFIED = 99
        private const val RECURSIVE_TYPE = 100
        private const val SINGLETON_TYPE_TREE = 101

        private const val FIRST_NAT_AST_TAG = 110
        private const val IDENT = 110
        private const val IDENT_TYPE_TREE = 111
        private const val SELECT = 112
        private const val SELECT_TYPE_TREE = 113
        private const val TERM_REF_SYMBOL = 114
        private const val TERM_REF = 115
        private const val TYPE_REF_SYMBOL = 116
        private const val TYPE_REF = 117
        private const val SELF_DEFINITION = 118

        private const val FIRST_LENGTH_TAG = 128
        private const val PACKAGE = 128
        private const val VALDEF = 129
        private const val DEFDEF = 130
        private const val TYPEDEF = 131
        private const val IMPORT = 132
        private const val TYPE_PARAMETER = 133
        private const val PARAMETER = 134
        private const val APPLY = 136
        private const val TYPE_APPLY = 137
        private const val BLOCK = 140
        private const val BIND = 150
        private const val ANNOTATED_TYPE = 153
        private const val ANNOTATED_TYPE_TREE = 154
        private const val CASE_DEFINITION = 155
        private const val TEMPLATE = 156
        private const val REFINED_TYPE = 159
        private const val REFINED_TYPE_TREE = 160
        private const val APPLIED_TYPE = 161
        private const val APPLIED_TYPE_TREE = 162
        private const val TYPE_BOUNDS = 163
        private const val TYPE_BOUNDS_TREE = 164
        private const val AND_TYPE = 165
        private const val OR_TYPE = 167
        private const val POLY_TYPE = 169
        private const val LAMBDA_TYPE = 170
        private const val LAMBDA_TYPE_TREE = 171
        private const val PARAMETER_TYPE = 172
        private const val ANNOTATION = 173
        private const val TERM_REF_IN = 174
        private const val TYPE_REF_IN = 175
        private const val SELECT_IN = 176
        private const val EXPORT = 177
        private const val METHOD_TYPE = 180
        private const val MATCH_TYPE = 190
        private const val MATCH_TYPE_TREE = 191
        private const val FLEXIBLE_TYPE = 193

        /** What can follow a class header; no parameter or parent starts with one of these. */
        private val STATEMENTS = setOf(DEFDEF, VALDEF, TYPEDEF, IMPORT, EXPORT)

        private val TYPE_QUALIFIERS = setOf(
            TYPE_REF_DIRECT, TYPE_REF_PACKAGE, TYPE_REF_SYMBOL, TYPE_REF, TYPE_REF_IN, IDENT_TYPE_TREE,
            SELECT_TYPE_TREE, APPLIED_TYPE, APPLIED_TYPE_TREE,
        )
    }
}

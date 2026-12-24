package dev.jdx.sources

import dev.jdx.core.model.Origin
import dev.jdx.core.model.TypeName

/**
 * Whether [text] is Kotlin rather than Java, as Vineflower writes either (issue #358): its
 * first `package` or `import` line ends in a semicolon only in Java. Text without such a
 * line reads as Java, so the caller goes on with the Java parser.
 */
public fun isDecompiledKotlin(text: String): Boolean {
    val header = text.lineSequence().firstOrNull { it.startsWith("package ") || it.startsWith("import ") } ?: return false
    return !header.trimEnd().endsWith(";")
}

/** The one class-file member to look for in decompiled Kotlin text. */
public sealed interface DecompiledMember {
    /**
     * A method by its Kotlin [name]. [spellings] are its parameter lists, erased and generic.
     * [overloads] is how many methods of the class have that name and as many parameters.
     * [getter] is the JVM name when it may be a property's getter.
     */
    public data class Function(
        val name: String,
        val spellings: List<List<TypeName>>,
        val overloads: Int = 1,
        val getter: String? = null,
    ) : DecompiledMember

    /** A field or property by name. */
    public data class Property(val name: String) : DecompiledMember
}

/**
 * Finds [member] in the Kotlin [text] Vineflower wrote for the single class [binaryName].
 *
 * There is no Kotlin parser for this text, which often is not even valid Kotlin, so the
 * brace-matching lexer finds declarations and everything uncertain is `null`: no scan, a
 * file of another shape than one class or one facade, no match, two matches, more overloads
 * than the class has (a value class's static `-impl` methods are written under the name of
 * the method that calls them), a declaration at the wrong indent (a local one), a getter
 * without its body. A wrong member would be worse than none, because the caller has the
 * Java text to fall back on.
 */
public fun findDecompiledKotlin(
    text: String,
    path: String,
    binaryName: String,
    member: DecompiledMember,
): SourceBody? {
    val file = (lexKotlinFile(text, path.substringAfterLast('/')) as? KotlinParse.Parsed)?.file ?: return null
    val types = file.declarations.filter { isKotlinTypeScope(it.kind) }
    val (scope, indent) = when {
        // Nested classes are written as one top-level class named `Outer$Inner`.
        types.size == 1 && types.single().name == binaryName.substringAfterLast('.') -> types.single().children to MEMBER_INDENT
        types.isEmpty() -> file.declarations to 0
        else -> return null
    }
    if (member is DecompiledMember.Function) {
        val arity = member.spellings.first().size
        val written = scope.count { it.kind == KotlinDeclKind.FUNCTION && it.name == member.name && jvmArity(it) == arity }
        if (written > member.overloads) return null
    }
    val decl = scope.filter { matches(it, member) }.singleOrNull() ?: return null
    val lineStart = text.lastIndexOf('\n', decl.startOffset - 1) + 1
    if (decl.startOffset - lineStart != indent || text.substring(lineStart, decl.startOffset).isNotBlank()) return null
    val body = sliceKotlinBody(path, splitKotlinLines(text), text, decl, Origin.DECOMPILED_VINEFLOWER) ?: return null
    val wantsAccessor = member is DecompiledMember.Function && decl.kind == KotlinDeclKind.PROPERTY
    return body.takeIf { !wantsAccessor || GETTER.containsMatchIn(it.text) }
}

private const val MEMBER_INDENT = 3
private val GETTER = Regex("""^\s*(\w+ )*get\(\)""", RegexOption.MULTILINE)

private fun matches(decl: KotlinDecl, member: DecompiledMember): Boolean = when (member) {
    is DecompiledMember.Property ->
        (decl.kind == KotlinDeclKind.PROPERTY || decl.kind == KotlinDeclKind.ENUM_ENTRY) &&
            decl.name == member.name && decl.receiverType == null
    is DecompiledMember.Function -> when (decl.kind) {
        KotlinDeclKind.FUNCTION ->
            decl.name == member.name && member.spellings.any { takesExactly(decl, it) }
        KotlinDeclKind.PROPERTY ->
            member.getter != null && decl.receiverType == null &&
                (member.getter == "get" + decl.name.replaceFirstChar { it.uppercaseChar() } ||
                    decl.name.startsWith("is") && member.getter == decl.name)
        else -> false
    }
}

/** Parameters in the class file: a receiver is one, and `suspend` adds its continuation. */
private fun jvmArity(decl: KotlinDecl): Int = decl.matchParams().size + (if (decl.isSuspend) 1 else 0)

/** Every parameter written out and matching; defaults do not stand in for a missing one. */
private fun takesExactly(decl: KotlinDecl, wanted: List<TypeName>): Boolean {
    val params = decl.matchParams()
    if (params.any { it.typeText == null }) return false
    if (wanted.size != jvmArity(decl)) return false
    return kotlinParamsMatch(decl, wanted)
}

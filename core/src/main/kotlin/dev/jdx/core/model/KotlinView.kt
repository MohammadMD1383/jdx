package dev.jdx.core.model

/**
 * The Kotlin view of one JVM method, derived from `@Metadata` (T-077, extended T-078).
 *
 * Produced by `index` (which reads the metadata) and applied by `core`
 * renderers; `core` never reads metadata itself. A missing entry in
 * [ClassInfo.kotlinMethodViews] is the JVM projection — every Java method and
 * every unmapped Kotlin method (constructors, `$default` stubs, corrupt
 * metadata) renders exactly as today. File-facade and multi-file-part members
 * map through `KmPackage` the same way class members map through `KmClass`
 * (issue #12).
 *
 * [displayName] is the Kotlin declaration name (`originalName` for a
 * `@JvmName("renamedForJvm")` function, `internalHelper` for a mangled
 * `internalHelper$module` one). [stripTrailingContinuation] drops the hidden
 * `Continuation` parameter of a `suspend` function from the rendered
 * parameter list (ignored unless the tail parameter really is
 * `kotlin.coroutines.Continuation` — degrade, don't fail). [displayReturn]
 * is the metadata return type as rendered text (`java.lang.String` for a
 * `suspend` function whose JVM erasure is `Object`, `java.lang.String?` when
 * `KmType.isNullable`); `null` keeps the JVM return type. [markSuspend] prints
 * the `suspend` keyword.
 *
 * [displayParameters] (issue #13) is the per-Kotlin-parameter metadata type text
 * (`java.lang.String?` for a nullable `String` param). Indexed in Kotlin order
 * (pre-`Continuation`-strip); a `null` entry or a short list keeps the JVM type
 * for that slot. Empty (the default) keeps every JVM parameter type. Nullability
 * markers (`?`) are display-only — canonical refs strip them (AGENTS.md §5).
 *
 * [defaultArgIndices] (T-078) marks the zero-based Kotlin parameter positions
 * that declare a default value (`KmValueParameter.declaresDefaultValue`).
 * Renderers suffix those parameters with `= ...`; empty (the default) renders
 * exactly as T-077. Indices are Kotlin positions (post-`Continuation`-strip);
 * out-of-range entries are ignored, never a throw.
 *
 * [declaration] (issue #30) is set only on **Scala** and **Groovy** views: the whole
 * member as text, which renderers print as it is. Scala's syntax (curried and
 * implicit lists, by-name types) has no Java-shaped rendering to adjust. Such a view
 * leaves the canonical ref in its JVM spelling ([refName]), because that is the one
 * spelling every command and every overload accepts.
 */
public data class KotlinMethodView(
    public val displayName: String,
    public val stripTrailingContinuation: Boolean = false,
    public val displayReturn: String? = null,
    public val markSuspend: Boolean = false,
    public val defaultArgIndices: Set<Int> = emptySet(),
    public val displayParameters: List<String?> = emptyList(),
    public val declaration: String? = null,
) {
    /** The name a canonical ref uses for the method called [jvmName]. */
    public fun refName(jvmName: String): String = if (declaration != null) jvmName else displayName

    /**
     * Whether the Continuation strip applies to [parameters]: the flag must be
     * set, a parameter must exist, and the tail must be the (erased)
     * `kotlin.coroutines.Continuation`. Anything else keeps the JVM list.
     */
    public fun stripAppliesTo(parameters: List<TypeName>): Boolean {
        if (!stripTrailingContinuation || parameters.isEmpty()) return false
        return (parameters.last() as? TypeName.ClassType)?.binaryName ==
            "kotlin.coroutines.Continuation"
    }
}

/** Map key joining a JVM method name with its descriptor string. */
public fun kotlinViewKey(jvmName: String, jvmDescriptor: String): String =
    jvmName + jvmDescriptor

/**
 * The Kotlin view of one property, derived from `@Metadata` (T-078).
 *
 * Produced by `index` from `KmProperty` getter/setter/field signatures and
 * applied by `core` renderers; `core` never reads metadata itself. The JVM
 * accessors named in [ClassInfo.kotlinHiddenMethods] (and the backing field in
 * [ClassInfo.kotlinHiddenFields]) hide in listings unless `--include-synthetic`;
 * this view renders the single folded `property` row instead.
 *
 * [propertyName] is the Kotlin declaration name (`name` for `getName`/`setName`).
 * [isVar] is true for `var` (a setter exists), false for `val`. [displayType] is
 * the metadata return type as rendered text; `null` keeps the getter's JVM return.
 * [access] is the getter's JVM access (modifiers for the row); defaults to
 * public-final when the getter is unavailable (e.g. inherited rows whose
 * declaring `ClassInfo` is not retained).
 * [constructorDeclared] (issue #14) is true when the property is a primary-
 * constructor parameter (`val name` in the header): those pair through
 * `<init>` in the sources-mismatch detector, never as a body-declared field.
 *
 * [declaration] (issue #30) is the finished text of a **Scala** or **Groovy** property.
 * [isAccessorNamed] is true for Scala, whose accessor has the property's own name: the
 * canonical ref is then the accessor's (`Type#name()`), which overloads cannot make ambiguous.
 */
public data class KotlinPropertyView(
    public val propertyName: String,
    public val isVar: Boolean,
    public val displayType: String? = null,
    public val access: Access = Access(0x0001 or 0x0010),
    public val constructorDeclared: Boolean = false,
    public val declaration: String? = null,
    public val isAccessorNamed: Boolean = false,
) {
    /** The canonical member ref of this property on [declaringType]. */
    public fun ref(declaringType: TypeName): MemberSymbolRef =
        MemberSymbolRef(declaringType, propertyName, parameterTypes = if (isAccessorNamed) emptyList() else null)
}

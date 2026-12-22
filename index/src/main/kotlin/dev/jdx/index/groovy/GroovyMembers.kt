package dev.jdx.index.groovy

import dev.jdx.core.model.Access
import dev.jdx.core.model.AccessFlag
import dev.jdx.core.model.AnnotationInfo
import dev.jdx.core.model.ClassInfo
import dev.jdx.core.model.FieldInfo
import dev.jdx.core.model.KotlinMethodView
import dev.jdx.core.model.KotlinPropertyView
import dev.jdx.core.model.MethodInfo
import dev.jdx.core.model.kotlinViewKey
import dev.jdx.core.render.SignatureLines
import org.objectweb.asm.tree.ClassNode

/**
 * The Groovy view (issue #30): what groovyc's own markers say about a class file.
 *
 * Groovy writes no signature of its own, so this view adds no types. It removes what
 * the compiler added and marked (`@Generated`, `@Internal`, `Traits.Implemented`) and
 * corrects the one thing the JVM view gets wrong: a trait's implemented method is
 * `abstract` in the class file. `def` (compiled to `Object`) and `@CompileStatic`
 * (not kept) leave no trace, so nothing is claimed about either.
 *
 * Pure functions over [ClassInfo]; a class without the markers gets no views.
 */
internal object GroovyMembers {

    private const val GENERATED = "groovy.transform.Generated"
    private const val INTERNAL = "groovy.transform.Internal"
    private const val TRAIT = "groovy.transform.Trait"
    private const val IMPLEMENTED = "org.codehaus.groovy.transform.trait.Traits\$Implemented"

    /** Groovy 4's unmarked runtime switch field; later versions mark it `@Internal`. */
    private const val RUNTIME_SWITCH_FIELD = "__\$stMC"

    /** `pkg_Trait__field$get`: the accessors a class carries for a trait's fields. */
    private val TRAIT_FIELD_ACCESSOR = Regex(".+__.+\\$(get|set)")

    /** Longest parameter list searched for default values; anything longer keeps its rows. */
    private const val MAX_PARAMETERS = 32

    /** Whether groovyc wrote this class file. */
    fun isGroovy(node: ClassNode): Boolean =
        node.interfaces?.contains("groovy/lang/GroovyObject") == true ||
            node.fields?.any { it.name == "\$staticClassInfo" } == true ||
            node.visibleAnnotations?.any { it.desc == "Lgroovy/transform/Trait;" } == true

    fun isTrait(annotations: List<AnnotationInfo>): Boolean = annotations.any { it.type.binaryName == TRAIT }

    /** [info] with its Groovy views attached. */
    fun withViews(info: ClassInfo): ClassInfo {
        val hiddenMethods = LinkedHashSet<String>()
        val hiddenFields = LinkedHashSet<String>()
        info.methods.filter { it.isMarked(INTERNAL) || it.isMarked(GENERATED) && TRAIT_FIELD_ACCESSOR.matches(it.name) }
            .mapTo(hiddenMethods, ::keyOf)
        info.fields.filter { it.isMarked(INTERNAL) || it.name == RUNTIME_SWITCH_FIELD }.mapTo(hiddenFields) { it.name }

        val properties = LinkedHashMap<String, KotlinPropertyView>()
        for (getter in info.methods) {
            val property = propertyOf(info, getter) ?: continue
            if (property.view.propertyName in properties) {
                // A boolean has both `isX` and `getX`.
                hiddenMethods.add(keyOf(getter))
                continue
            }
            properties[property.view.propertyName] = property.view
            (listOf(getter) + property.setters).mapTo(hiddenMethods, ::keyOf)
            property.field?.let { hiddenFields.add(it.name) }
        }

        val methods = LinkedHashMap<String, KotlinMethodView>()
        for (method in info.methods) {
            if (keyOf(method) in hiddenMethods || method.isMarked(GENERATED)) continue
            val defaults = defaultsOf(method, info.methods.filter { keyOf(it) !in hiddenMethods })
            defaults.overloads.mapTo(hiddenMethods, ::keyOf)
            viewOf(method, defaults.indices)?.let { methods[keyOf(method)] = it }
        }
        // Overloads whose defaults could not be told apart stay visible, but not as `abstract`.
        for (method in info.methods) {
            if (method.isMarked(GENERATED) && keyOf(method) !in hiddenMethods) {
                viewOf(method, emptySet())?.let { methods[keyOf(method)] = it }
            }
        }
        return info.copy(
            kotlinMethodViews = methods,
            kotlinProperties = properties,
            kotlinHiddenMethods = hiddenMethods,
            kotlinHiddenFields = hiddenFields,
        )
    }

    private fun keyOf(method: MethodInfo): String = kotlinViewKey(method.name, method.descriptor.descriptor)

    private fun MethodInfo.isMarked(annotation: String) = annotations.any { it.type.binaryName == annotation }

    private fun FieldInfo.isMarked(annotation: String) = annotations.any { it.type.binaryName == annotation }

    private fun viewOf(method: MethodInfo, defaults: Set<Int>): KotlinMethodView? {
        val view = if (defaults.isEmpty()) null else KotlinMethodView(method.name, defaultArgIndices = defaults)
        // The body lives in the trait's helper class; the interface method only looks abstract.
        if (!method.isMarked(IMPLEMENTED) || !method.access.has(AccessFlag.ABSTRACT)) return view
        val concrete = method.copy(access = Access(method.access.mask and AccessFlag.ABSTRACT.mask.inv()))
        return KotlinMethodView(method.name, declaration = SignatureLines.methodLine(concrete, kotlinView = view))
    }

    // -- properties ----------------------------------------------------------------

    private class Property(val view: KotlinPropertyView, val setters: List<MethodInfo>, val field: FieldInfo?)

    /**
     * The property behind a generated getter: the private field it reads or, in a trait
     * (whose fields live elsewhere), the generated setter beside it. A getter somebody
     * wrote is a method and stays one.
     */
    private fun propertyOf(info: ClassInfo, getter: MethodInfo): Property? {
        if (!getter.isMarked(GENERATED) || getter.isMarked(INTERNAL) || getter.descriptor.parameters.isNotEmpty()) return null
        val type = getter.descriptor.returnType
        val capitalised = when {
            getter.name.startsWith("get") -> getter.name.removePrefix("get")
            getter.name.startsWith("is") && type.binaryName == "boolean" -> getter.name.removePrefix("is")
            else -> return null
        }
        if (capitalised.isEmpty()) return null
        val isStatic = getter.access.has(AccessFlag.STATIC)
        val setters = info.methods.filter {
            it.isMarked(GENERATED) && it.name == "set$capitalised" && it.descriptor.parameters == listOf(type) &&
                it.access.has(AccessFlag.STATIC) == isStatic
        }
        // Groovy leaves `aName` as `getaName`, so the field name is tried both ways.
        val names = listOf(capitalised.replaceFirstChar(Char::lowercaseChar), capitalised)
        val field = info.fields.firstOrNull {
            it.name in names && it.type == type && it.access.has(AccessFlag.PRIVATE) && it.access.has(AccessFlag.STATIC) == isStatic
        }
        if (field == null && !(isTrait(info.annotations) && setters.isNotEmpty())) return null
        val name = field?.name ?: names.first()
        val typeText = field?.genericSignature?.let { SignatureLines.renderReferenceType(it.type) }
            ?: getter.genericSignature?.let { SignatureLines.renderTypeSignature(it.returnType) }
            ?: SignatureLines.renderTypeName(type)
        val text = (if (isStatic) "static " else "") + (if (setters.isEmpty()) "final " else "") + typeText + " " + name
        val view = KotlinPropertyView(name, isVar = setters.isNotEmpty(), displayType = typeText, access = getter.access, declaration = text)
        return Property(view, setters, field)
    }

    // -- default arguments -----------------------------------------------------------

    internal class Defaults(val indices: Set<Int>, val overloads: List<MethodInfo>)

    private val NO_DEFAULTS = Defaults(emptySet(), emptyList())

    /**
     * Which parameters of [method] have default values. groovyc compiles
     * `greet(who, int times = 1, String sep = ', ')` to the full method plus one
     * generated overload per default, dropping defaults from the right.
     *
     * The answer is given only when the overloads can have come from exactly one choice
     * of defaults; otherwise every overload keeps its own row.
     */
    internal fun defaultsOf(method: MethodInfo, all: List<MethodInfo>): Defaults {
        val size = method.descriptor.parameters.size
        if (method.name == "<init>" || size == 0 || size > MAX_PARAMETERS || method.access.has(AccessFlag.VARARGS)) return NO_DEFAULTS
        val siblings = all.filter { it.name == method.name && it.access.has(AccessFlag.STATIC) == method.access.has(AccessFlag.STATIC) }
        // Two hand-written overloads: which one the short forms belong to is anybody's guess.
        if (siblings.count { !it.isMarked(GENERATED) } != 1) return NO_DEFAULTS
        val overloads = siblings.filter { it.isMarked(GENERATED) }.sortedByDescending { it.descriptor.parameters.size }
        if (overloads.isEmpty()) return NO_DEFAULTS
        var kept = (0 until size).toList()
        val dropped = mutableListOf<Int>()
        for (overload in overloads) {
            if (overload.descriptor.parameters.size != kept.size - 1) return NO_DEFAULTS
            // Each step removes one more default, always left of the one before.
            val candidates = kept.filter { at -> at < (dropped.lastOrNull() ?: size) && matches(method, overload, kept - at) }
            val position = candidates.singleOrNull() ?: return NO_DEFAULTS
            dropped.add(position)
            kept = kept - position
        }
        return Defaults(dropped.toSortedSet(), overloads)
    }

    /** Whether [overload] takes exactly the parameters of [method] at [positions]. */
    private fun matches(method: MethodInfo, overload: MethodInfo, positions: List<Int>): Boolean =
        positions.withIndex().all { (index, position) ->
            val name = method.parameterNames.getOrNull(position)
            val short = overload.parameterNames.getOrNull(index)
            method.descriptor.parameters[position] == overload.descriptor.parameters[index] &&
                (name == null || short == null || name == short)
        }
}

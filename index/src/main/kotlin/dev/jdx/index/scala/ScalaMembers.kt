package dev.jdx.index.scala

import dev.jdx.core.model.AccessFlag
import dev.jdx.core.model.ClassInfo
import dev.jdx.core.model.KotlinMethodView
import dev.jdx.core.model.KotlinPropertyView
import dev.jdx.core.model.MethodInfo
import dev.jdx.core.model.TypeKind
import dev.jdx.core.model.TypeName
import dev.jdx.core.model.kotlinViewKey

/** The views one class file gets from its Scala declarations; all empty when nothing matched. */
internal data class ScalaClassViews(
    val declaration: String?,
    val methods: Map<String, KotlinMethodView>,
    val properties: Map<String, KotlinPropertyView>,
    val hiddenMethods: Set<String>,
    val hiddenFields: Set<String>,
)

/**
 * Ties Scala declarations to the JVM methods they compiled to (issue #30), the
 * Scala counterpart of `KotlinMembers`.
 *
 * Kotlin metadata names each JVM method outright. Scala's formats do not, so the
 * match is by encoded name, parameter count and erased types ([ScalaErasure]).
 * The rule that keeps it honest: a pair is made only when it is the *only* one the
 * evidence allows, in both directions. Anything else keeps the JVM view.
 */
internal object ScalaMembers {

    /**
     * Builds the views for [info]. [own] describes the class itself; [companion] is
     * the object whose methods appear in this class file as static forwarders.
     */
    fun viewsFor(info: ClassInfo, own: ScalaDeclaration?, companion: ScalaDeclaration?): ScalaClassViews =
        viewsOf(info, own?.let { ownPairs(info, it) }.orEmpty(), forwarderPairs(info, companion), (own ?: companion)?.text)

    /** The members of [own] with the methods of [info] they compiled to. */
    fun ownPairs(info: ClassInfo, own: ScalaDeclaration): List<Pair<ScalaMember, MethodInfo>> =
        pair(shownMembers(info, own), compiledMethods(info, static = false), info.outerClass)

    /** The members of the [companion] object with the static forwarders in [info]. */
    fun forwarderPairs(info: ClassInfo, companion: ScalaDeclaration?): List<Pair<ScalaMember, MethodInfo>> =
        if (companion == null) emptyList() else pair(shownMembers(info, companion), compiledMethods(info, static = true), info.outerClass)

    private fun compiledMethods(info: ClassInfo, static: Boolean): List<MethodInfo> = info.methods.filter {
        it.name != "<clinit>" && !it.access.has(AccessFlag.SYNTHETIC) && !it.access.has(AccessFlag.BRIDGE) &&
            it.access.has(AccessFlag.STATIC) == static
    }

    private fun shownMembers(info: ClassInfo, declaration: ScalaDeclaration): List<ScalaMember> = declaration.members.filterNot {
        // An object's constructor is private and synthetic in all but name: keep the JVM line.
        it.kind == ScalaMemberKind.CONSTRUCTOR && info.kind == TypeKind.OBJECT || DEFAULT_GETTER.containsMatchIn(it.jvmName)
    }

    /** Builds the views from members already matched to methods; [text] is the class's own line. */
    fun viewsOf(
        info: ClassInfo,
        own: List<Pair<ScalaMember, MethodInfo>>,
        forwarders: List<Pair<ScalaMember, MethodInfo>>,
        text: String?,
    ): ScalaClassViews {
        val methods = LinkedHashMap<String, KotlinMethodView>()
        val properties = LinkedHashMap<String, KotlinPropertyView>()
        val hiddenMethods = LinkedHashSet<String>()
        val hiddenFields = LinkedHashSet<String>()

        // The class's own members first: on a clash of names, `Foo#x` means the instance one.
        for ((pairs, static) in listOf(own to false, forwarders to true)) {
            for ((member, method) in pairs) {
                val line = try {
                    ScalaTypeText.member(member, static)
                } catch (_: ScalaUnsupportedException) {
                    continue
                }
                val key = keyOf(method)
                val displayName = if (member.kind == ScalaMemberKind.CONSTRUCTOR) member.jvmName else member.name
                methods[key] = KotlinMethodView(displayName, declaration = line)
                val isAccessor = member.kind == ScalaMemberKind.VAL || member.kind == ScalaMemberKind.VAR
                if (!isAccessor || member.jvmName in properties) {
                    hiddenMethods.addAll(defaultGetters(method, info.methods))
                    continue
                }
                properties[member.jvmName] = KotlinPropertyView(
                    propertyName = member.jvmName,
                    isVar = member.kind == ScalaMemberKind.VAR,
                    displayType = ScalaTypeText.type(member.result),
                    access = method.access,
                    declaration = line,
                    isAccessorNamed = true,
                )
                hiddenMethods.add(key)
                compiledMethods(info, static).filter { it.name == member.jvmName + "_\$eq" && it.descriptor.parameters.size == 1 }
                    .mapTo(hiddenMethods, ::keyOf)
                if (info.fields.any { it.name == member.jvmName }) hiddenFields.add(member.jvmName)
            }
        }
        hiddenMethods.addAll(traitHelpers(info))
        if (info.kind == TypeKind.OBJECT) {
            // On the object itself these are the class's constructor defaults, shown on that constructor.
            info.methods.filter { it.name.startsWith("\$lessinit\$greater\$default\$") }.mapTo(hiddenMethods, ::keyOf)
        }
        return ScalaClassViews(text, methods, properties, hiddenMethods, hiddenFields)
    }

    private fun keyOf(method: MethodInfo): String = kotlinViewKey(method.name, method.descriptor.descriptor)

    /** `f$default$2` and friends: already shown as `= ...` on the parameter. */
    private fun defaultGetters(method: MethodInfo, all: List<MethodInfo>): List<String> {
        // A constructor's defaults live on the companion, so its getters are the static ones here.
        val stem = if (method.name == "<init>") "\$lessinit\$greater" else method.name
        return all.filter { it.name.startsWith(stem) && DEFAULT_GETTER.replace(it.name, "") == stem && it.name != stem }.map(::keyOf)
    }

    /** `$init$` and the static `f$` twins a trait's default methods compile to. */
    private fun traitHelpers(info: ClassInfo): List<String> {
        if (info.kind != TypeKind.INTERFACE) return emptyList()
        val names = info.methods.mapTo(HashSet()) { it.name }
        return info.methods.filter { method ->
            method.access.has(AccessFlag.STATIC) && method.descriptor.parameters.firstOrNull() == info.name &&
                (method.name == "\$init$" || method.name.endsWith("$") && method.name.dropLast(1) in names)
        }.map(::keyOf)
    }

    private val DEFAULT_GETTER = Regex("\\\$default\\\$\\d+$")

    /** Every member that maps to exactly one method, with that method. */
    internal fun pair(
        members: List<ScalaMember>,
        methods: List<MethodInfo>,
        outer: TypeName.ClassType?,
    ): List<Pair<ScalaMember, MethodInfo>> {
        val methodsByName = methods.groupBy { it.name }
        val pairs = mutableListOf<Pair<ScalaMember, MethodInfo>>()
        for ((name, declared) in members.groupBy { it.jvmName }) {
            val compiled = methodsByName[name] ?: continue
            pairs.addAll(pairGroup(declared, compiled, outer))
        }
        return pairs
    }

    private fun pairGroup(
        declared: List<ScalaMember>,
        compiled: List<MethodInfo>,
        outer: TypeName.ClassType?,
    ): List<Pair<ScalaMember, MethodInfo>> {
        val fits = declared.map { member -> groupFits(member, compiled, outer) }
        val openMembers = declared.indices.toMutableSet()
        val openMethods = compiled.indices.toMutableSet()
        val pairs = mutableListOf<Pair<ScalaMember, MethodInfo>>()
        // Certain pairs first; each one removes a rival, which may settle a less certain pair.
        for (accepted in listOf(setOf(ErasureFit.MATCH), setOf(ErasureFit.MATCH, ErasureFit.POSSIBLE))) {
            do {
                val found = openMembers.mapNotNull { member ->
                    val method = openMethods.singleOrNull { fits[member][it] in accepted } ?: return@mapNotNull null
                    val isMutual = openMembers.singleOrNull { fits[it][method] in accepted } == member
                    if (isMutual) member to method else null
                }
                for ((member, method) in found) {
                    openMembers.remove(member)
                    openMethods.remove(method)
                    pairs.add(declared[member] to compiled[method])
                }
            } while (found.isNotEmpty())
        }
        return pairs
    }

    /**
     * How [member] fits each of [compiled]: the weakest agreement over all positions,
     * so one conflict rules a method out.
     *
     * A type erases one way only. So once some overload matches a position exactly,
     * an overload with a different type there is wrong, however possible it looked alone.
     */
    private fun groupFits(member: ScalaMember, compiled: List<MethodInfo>, outer: TypeName.ClassType?): List<ErasureFit> {
        val positions = compiled.map { positionFits(member, it, outer) }
        val settled = member.parameters.indices.filter { at -> positions.any { it?.get(at) == ErasureFit.MATCH } }
        return positions.map { fits ->
            when {
                fits == null -> ErasureFit.CONFLICT
                settled.any { fits[it] != ErasureFit.MATCH } -> ErasureFit.CONFLICT
                else -> fits.maxOrNull() ?: ErasureFit.MATCH
            }
        }
    }

    /** One fit per parameter, then the result's; `null` when the parameter counts differ. */
    private fun positionFits(member: ScalaMember, method: MethodInfo, outer: TypeName.ClassType?): List<ErasureFit>? {
        val scala = member.parameters
        var jvm: List<TypeName> = method.descriptor.parameters
        // An inner class's constructor takes its outer instance first; Scala does not declare it.
        if (method.name == "<init>" && jvm.size == scala.size + 1 && outer != null && jvm.first() == outer) jvm = jvm.drop(1)
        if (scala.size != jvm.size) return null
        val parameters = scala.zip(jvm) { parameter, type -> ScalaErasure.fit(parameter.type, type) }
        if (member.kind == ScalaMemberKind.CONSTRUCTOR) return parameters
        return parameters + ScalaErasure.fit(member.result, method.descriptor.returnType)
    }
}

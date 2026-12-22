package dev.jdx.index.scala

import dev.jdx.core.model.AccessFlag
import dev.jdx.core.model.ClassInfo
import dev.jdx.core.model.MethodInfo
import dev.jdx.core.model.TypeKind
import dev.jdx.core.model.kotlinViewKey
import dev.jdx.core.model.typeNameFromBinaryName

/**
 * Scala views as seen from one [target] (issue #352). Two things a class's own
 * signature cannot say on its own:
 *
 *  - an inherited member in the target's terms: `find(key: K)` of `Repo[K, A]` is
 *    `find(key: Int)` on a `Repo[Int, String]`;
 *  - the methods scalac copies into a class for each trait it mixes in, which only
 *    the trait's signature declares.
 *
 * Supertypes are followed through the parents recorded in each signature. Where that
 * trail breaks (a Java class, an alias as a parent, an unreadable signature) the
 * classes behind it keep the view they had, which is right for the declaring type.
 */
internal class ScalaInheritance(
    target: ClassInfo,
    private val load: (binaryName: String) -> ClassInfo?,
    private val unitOf: (internalName: String) -> ScalaUnit?,
) {
    /** A Scala class with its declaration and the methods matched to it. */
    private class Declared(
        val info: ClassInfo,
        val declaration: ScalaDeclaration,
        val members: List<Pair<ScalaMember, MethodInfo>>,
    ) {
        val byMethod: Map<String, ScalaMember> = members.associate { (member, method) -> keyOf(method) to member }
    }

    private val budget = ScalaBudget()
    private val declared = HashMap<String, Declared?>()
    private val linearisations = HashMap<String, List<String>>()

    /** Every reachable supertype (and the target) with what its type parameters stand for. */
    private val environments: Map<String, Map<String, ScalaType>> =
        orElse(emptyMap()) { lineage(target.name.binaryName, emptyMap()) }

    /** [info] with its members in the target's terms; [info] itself when nothing is known. */
    fun view(info: ClassInfo): ClassInfo = orElse(info) {
        val name = info.name.binaryName
        // Off the known trail its members stay in its own terms.
        val environment = environments[name].orEmpty()
        val self = declaredOf(name) ?: return@orElse info
        val substitution = ScalaSubstitution(environment, budget)
        val own = self.members.map { (member, method) -> inTargetTerms(member, substitution) to method }
        val companion = unitOf(internalName(name))?.declaration(internalName(name) + "$")
        val views = ScalaMembers.viewsOf(info, own + mixedIn(self, environment), ScalaMembers.forwarderPairs(info, companion), self.declaration.text)
        info.copy(
            kotlinMethodViews = views.methods,
            kotlinProperties = views.properties,
            kotlinHiddenMethods = views.hiddenMethods,
            kotlinHiddenFields = views.hiddenFields,
        )
    }

    /**
     * Methods of [self] that come from its traits: compiled into the class, declared
     * only there. When several traits implement a method, Scala's linearisation says
     * whose code it is, so that trait speaks for it.
     */
    internal fun mixedIn(binaryName: String): List<Pair<ScalaMember, MethodInfo>> =
        orElse(emptyList()) { mixedIn(declaredOf(binaryName) ?: return@orElse emptyList(), environments[binaryName].orEmpty()) }

    private fun mixedIn(self: Declared, environment: Map<String, ScalaType>): List<Pair<ScalaMember, MethodInfo>> {
        if (self.info.kind == TypeKind.INTERFACE) return emptyList()
        val undeclared = self.info.methods.filter { method ->
            method.name != "<init>" && method.name != "<clinit>" && keyOf(method) !in self.byMethod &&
                listOf(AccessFlag.STATIC, AccessFlag.SYNTHETIC, AccessFlag.BRIDGE, AccessFlag.PRIVATE).none(method.access::has)
        }
        if (undeclared.isEmpty()) return emptyList()
        val terms = lineage(self.info.name.binaryName, environment)
        val traits = linearisationOf(self.info.name.binaryName).mapNotNull { name ->
            val known = terms[name] ?: return@mapNotNull null
            declaredOf(name)?.takeIf { it.info.kind == TypeKind.INTERFACE }?.let { it to ScalaSubstitution(known, budget) }
        }
        return undeclared.mapNotNull { method ->
            traits.firstNotNullOfOrNull { (trait, substitution) ->
                // An abstract declaration is not where this code came from.
                trait.byMethod[keyOf(method)]?.takeUnless { "abstract" in it.prefix.split(' ') }?.let { inTargetTerms(it, substitution) }
            }?.let { it to method }
        }
    }

    private fun inTargetTerms(member: ScalaMember, substitution: ScalaSubstitution): ScalaMember = try {
        substitution.member(member)
    } catch (_: ScalaUnsupportedException) {
        member
    }

    /**
     * The order Scala searches [name] and its supertypes for a member: the class, then
     * its parents from right to left, each after everything that extends it.
     */
    private fun linearisationOf(name: String, depth: Int = 0): List<String> {
        linearisations[name]?.let { return it }
        budget.spend()
        budget.checkDepth(depth)
        // A class that inherits from itself exists only in a broken jar; this entry ends that walk.
        linearisations[name] = listOf(name)
        var inherited = emptyList<String>()
        for (parent in declaredOf(name)?.let(::parentNames).orEmpty()) {
            inherited = linearisationOf(parent, depth + 1).filter { it !in inherited } + inherited
        }
        return (listOf(name) + inherited.filter { it != name }).also { linearisations[name] = it }
    }

    /**
     * Binary names of the parents in source order. scalac leaves a parent out of the class
     * file when another parent already implies it, so the signature's own list leads.
     */
    private fun parentNames(child: Declared): List<String> {
        val compiled = listOfNotNull(child.info.superclass) + child.info.interfaces
        val declaredParents = child.declaration.parents.filterIsInstance<ScalaType.Ref>().mapNotNull { parent ->
            compiled.firstOrNull { ScalaErasure.fit(parent, it) == ErasureFit.MATCH }?.binaryName
                ?: ScalaWellKnown.dealias(parent.path).takeIf { load(it) != null }
        }
        return (compiled.map { it.binaryName }.filter { it !in declaredParents } + declaredParents).distinct()
    }

    /** Breadth-first supertypes of [start], nearest first, each with its type arguments. */
    private fun lineage(start: String, environment: Map<String, ScalaType>): Map<String, Map<String, ScalaType>> {
        val reached = LinkedHashMap<String, Map<String, ScalaType>>()
        reached[start] = environment
        val queue = ArrayDeque(listOf(start))
        while (queue.isNotEmpty()) {
            val name = queue.removeFirst()
            val child = declaredOf(name) ?: continue
            val substitution = ScalaSubstitution(reached.getValue(name), budget)
            for (superName in parentNames(child)) {
                if (superName in reached) continue
                val terms = argumentsOf(child, superName, substitution) ?: continue
                reached[superName] = terms
                queue.add(superName)
            }
        }
        return reached
    }

    /** What [superName]'s type parameters are when [child] extends it, or `null` when unknown. */
    private fun argumentsOf(child: Declared, superName: String, substitution: ScalaSubstitution): Map<String, ScalaType>? {
        val parameters = declaredOf(superName)?.declaration?.typeParameters ?: return null
        if (parameters.isEmpty()) return emptyMap()
        val parent = child.declaration.parents.filterIsInstance<ScalaType.Ref>()
            .firstOrNull { ScalaErasure.fit(it, typeNameFromBinaryName(superName)) == ErasureFit.MATCH } ?: return null
        if (parent.arguments.size != parameters.size) return null
        return try {
            parameters.zip(parent.arguments.map { substitution.type(it) }).toMap()
        } catch (_: ScalaUnsupportedException) {
            null
        }
    }

    private fun declaredOf(binaryName: String): Declared? {
        if (binaryName in declared) return declared[binaryName]
        val found = orElse(null) {
            val info = load(binaryName)?.takeIf { it.isScala } ?: return@orElse null
            val declaration = unitOf(internalName(binaryName))?.declaration(internalName(binaryName)) ?: return@orElse null
            Declared(info, declaration, ScalaMembers.ownPairs(info, declaration))
        }
        declared[binaryName] = found
        return found
    }

    private fun internalName(binaryName: String): String = binaryName.replace('.', '/')

    /** Nothing here may fail a query: without an answer the plain view stands. */
    private inline fun <T> orElse(fallback: T, read: () -> T): T = try {
        read()
    } catch (_: Exception) {
        fallback
    }

    private companion object {
        fun keyOf(method: MethodInfo): String = kotlinViewKey(method.name, method.descriptor.descriptor)
    }
}

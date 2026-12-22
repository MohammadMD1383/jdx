package dev.jdx.core.diff

import dev.jdx.core.model.AccessFlag
import dev.jdx.core.model.AnnotationValue
import dev.jdx.core.model.ClassInfo
import dev.jdx.core.model.JvmDescriptor
import dev.jdx.core.model.MemberSymbolRef
import dev.jdx.core.model.ReferenceEdge
import dev.jdx.core.model.ReferenceKind
import dev.jdx.core.model.TypeKind
import dev.jdx.core.model.TypeName
import dev.jdx.core.model.typeNameFromBinaryName
import dev.jdx.core.ref.SymbolRefPrinter

/**
 * One place a consumer touches a diff finding (`jdx diff --used-by`, issue #338):
 * the consumer member or class, as a canonical ref, and how it touches the finding.
 * [kind] is one of `call`, `read`, `write`, `ref` (a type mention in a body),
 * `override`, `implements` (a consumer class lacks a method the finding newly
 * requires), `lambda` (a lambda or method reference typed as the finding's
 * interface), `extends`, `annotation`, `mixin` or `signature` (the type appears in
 * one of the consumer's own field or method descriptors).
 */
public data class UseSite(
    public val from: String,
    public val kind: String,
    public val sourceFile: String? = null,
    public val line: Int? = null,
) {
    /** `File.java:12` when the consumer kept debug info, else `null`. */
    public val location: String?
        get() = if (sourceFile != null && line != null) "$sourceFile:$line" else null
}

/** A consumer lambda or method reference: the functional interface it is typed as, and where. */
public data class LambdaUse(
    public val interfaceBinary: String,
    public val site: UseSite,
)

/**
 * The consumer side of `jdx diff --used-by` (issue #338): everything a set of
 * consumer classes references, matched against diff findings on JVM identity —
 * never on names in prose, which is what made a grep-based answer return only
 * false positives (`Entity#is` matching `ItemStack.is`).
 *
 * A member finding matches a consumer
 * - **call / read / write** whose name and erased parameters (or field type) equal
 *   the finding's member and whose owner *is or inherits from* the finding's type —
 *   a call through `ServerPlayer` reaches a member `Player` declares;
 * - **override**: a consumer method with the same name and parameters in a class
 *   that inherits from the finding's type;
 * - **missing implementation**: for a finding that makes a method abstract or adds
 *   one to an interface, a consumer class (`implements`) or lambda (`lambda`) of that
 *   type with no implementation of its own. Nothing in the consumer names the new
 *   method, yet it is exactly what fails with `AbstractMethodError`.
 *
 * A type finding matches a consumer that names the type in a body (`call`/`read`/
 * `write` on it, `ref` for `new`/casts/class literals), extends or implements it,
 * carries it as an annotation, or mentions it in one of its own descriptors.
 *
 * Inheritance is walked over the consumer's classes plus [old] (the baseline
 * artifact, where the finding's type lives). A supertype outside both is the end of
 * the walk, so a member reached only through a JDK class is not matched.
 *
 * **Mixins** (Fabric/Sponge): a `@Mixin(Target.class)` / `@Mixin(targets = "...")`
 * class counts as a subtype of its targets, so its `@Shadow`/`@Overwrite` members
 * match as `override` and its `this.` calls as `call`; the target type itself
 * matches as `mixin`. Injector selectors (`method = "name"` /
 * `"name(Ldesc;)V"`) on a mixin's methods and `@At(target = "Lowner;name(...)")`
 * strings anywhere in its annotations match as `mixin` too. Wildcard selectors are
 * not expanded.
 */
public class ConsumerUses(
    edges: List<ReferenceEdge>,
    private val classes: List<ClassInfo>,
    old: ApiSnapshot,
    private val lambdas: List<LambdaUse> = emptyList(),
) {
    private val classesByName: Map<String, ClassInfo> = classes.associateBy { it.name.binaryName }

    /** `@Mixin` targets per consumer class; a class with none is absent. */
    private val mixinTargets: Map<String, List<String>> = classes
        .associate { it.name.binaryName to mixinTargetsOf(it) }
        .filterValues { it.isNotEmpty() }

    private val supertypes: Map<String, List<String>> = buildMap {
        for ((name, type) in old.types) {
            put(name, listOfNotNull(type.superclass?.binaryName) + type.interfaces.map { it.binaryName })
        }
        for (info in classes) {
            val binary = info.name.binaryName
            put(
                binary,
                listOfNotNull(info.superclass?.binaryName) + info.interfaces.map { it.binaryName } +
                    mixinTargets[binary].orEmpty(),
            )
        }
    }

    private val ancestorCache = HashMap<String, Set<String>>()

    /** Edges grouped by member name (a type-only edge sits under `null`). */
    private val edgesByMember: Map<String?, List<ReferenceEdge>> = edges.groupBy { it.toMember }

    /** Edges grouped by owner, for type findings. */
    private val edgesByOwner: Map<String, List<ReferenceEdge>> = edges.groupBy { it.toOwner }

    /** Every edge whose own or target descriptor mentions a class, keyed by that class. */
    private val descriptorMentions: Map<String, List<ReferenceEdge>> = buildMap<String, MutableList<ReferenceEdge>> {
        for (edge in edges) {
            for (mentioned in mentionedTypes(edge.toDescriptor)) getOrPut(mentioned) { mutableListOf() }.add(edge)
        }
    }

    /** All sites where the consumer touches [finding], sorted and distinct; empty when it does not. */
    public fun sitesFor(finding: DiffFinding): List<UseSite> {
        val sites = when (val member = finding.member) {
            null -> typeSites(finding.type)
            is ApiMethodKey -> {
                val named = methodSites(finding.type, member)
                if (finding.rule in NEW_REQUIREMENTS) named + unimplementedSites(finding.type, member) else named
            }
            is ApiFieldKey -> fieldSites(finding.type, member)
        }
        return sites.distinct().sortedWith(compareBy({ it.from }, { it.kind }, { it.line ?: -1 }))
    }

    private fun methodSites(type: String, key: ApiMethodKey): List<UseSite> {
        val sites = mutableListOf<UseSite>()
        for (edge in edgesByMember[key.name].orEmpty()) {
            if (edge.kind != ReferenceKind.METHOD_CALL) continue
            val descriptor = edge.toDescriptor ?: continue
            if (descriptor.substringBefore(')') + ")" != key.parameterDescriptor) continue
            if (!inherits(edge.toOwner, type)) continue
            sites.add(siteOf(edge, "call"))
        }
        mixinSites(type, key.name) { selector -> selector.parameters == null || selector.parameters == key.parameterDescriptor }
            .forEach(sites::add)
        if (key.name != CONSTRUCTOR_NAME) {
            for (info in classes) {
                val binary = info.name.binaryName
                if (binary == type || !inherits(binary, type)) continue
                for (method in info.methods) {
                    if (method.name != key.name) continue
                    if (method.descriptor.parameters != key.parameterTypes) continue
                    sites.add(
                        UseSite(
                            from = methodRef(binary, method.name, method.descriptor.descriptor),
                            kind = "override",
                            sourceFile = info.sourceFileName,
                        ),
                    )
                }
            }
        }
        return sites
    }

    /**
     * Consumer classes and lambdas that must now implement [key] of [type] but do
     * not. An implementation inherited from another consumer class counts; one
     * inherited from the diffed artifact is not looked up, so the class is still
     * listed (over-reporting is safe here, silence is not).
     */
    private fun unimplementedSites(type: String, key: ApiMethodKey): List<UseSite> {
        val sites = lambdas.filter { inherits(it.interfaceBinary, type) }.mapTo(mutableListOf()) { it.site }
        for (info in classes) {
            if (info.kind == TypeKind.INTERFACE || info.kind == TypeKind.ANNOTATION) continue
            // Declared supertypes only: a mixin does not implement its target.
            val parents = listOfNotNull(info.superclass) + info.interfaces
            if (parents.none { inherits(it.binaryName, type) }) continue
            val binary = info.name.binaryName
            val implemented = ancestors(binary).any { ancestor ->
                classesByName[ancestor]?.methods.orEmpty().any { method ->
                    method.name == key.name &&
                        method.descriptor.parameters == key.parameterTypes &&
                        !method.access.has(AccessFlag.ABSTRACT)
                }
            }
            if (!implemented) sites.add(UseSite(from = binary, kind = "implements", sourceFile = info.sourceFileName))
        }
        return sites
    }

    private fun fieldSites(type: String, key: ApiFieldKey): List<UseSite> {
        val sites = edgesByMember[key.name].orEmpty().mapNotNullTo(mutableListOf()) { edge ->
            val kind = when (edge.kind) {
                ReferenceKind.FIELD_READ -> "read"
                ReferenceKind.FIELD_WRITE -> "write"
                else -> return@mapNotNullTo null
            }
            if (edge.toDescriptor != key.type.descriptor || !inherits(edge.toOwner, type)) return@mapNotNullTo null
            siteOf(edge, kind)
        }
        sites += mixinSites(type, key.name) { selector -> selector.fieldType == null || selector.fieldType == key.type.descriptor }
        // A `@Shadow` field in a mixin of the type is the mixin's declared dependency on it.
        for (info in classes) {
            val binary = info.name.binaryName
            if (binary !in mixinTargets || !inherits(binary, type)) continue
            for (field in info.fields) {
                if (field.name == key.name && field.type == key.type) {
                    sites.add(UseSite(from = "$binary#${field.name}", kind = "override", sourceFile = info.sourceFileName))
                }
            }
        }
        return sites
    }

    /**
     * Mixin injector selectors and `@At` targets that name member [name] on [type]:
     * a `method = "..."` selector on a mixin of [type] (or a subtype), or an
     * `@At(target = "Lowner;name...")` whose owner inherits from [type]. [accept]
     * checks the descriptor part when the selector carries one.
     */
    private fun mixinSites(type: String, name: String, accept: (Selector) -> Boolean): List<UseSite> {
        val sites = mutableListOf<UseSite>()
        for (info in classes) {
            val binary = info.name.binaryName
            val targets = mixinTargets[binary] ?: continue
            val targetsType = targets.any { inherits(it, type) }
            for (method in info.methods) {
                val from = methodRef(binary, method.name, method.descriptor.descriptor)
                for (annotation in method.annotations) {
                    val strings = annotationStrings(annotation.elements)
                    val hit = strings.any { (element, text) ->
                        val selector = Selector.parse(text) ?: return@any false
                        if (selector.name != name || !accept(selector)) return@any false
                        when (element) {
                            "method" -> targetsType && (selector.owner == null || inherits(selector.owner, type))
                            "target" -> selector.owner != null && inherits(selector.owner, type)
                            else -> false
                        }
                    }
                    if (hit) sites.add(UseSite(from = from, kind = "mixin", sourceFile = info.sourceFileName))
                }
            }
        }
        return sites
    }

    private fun typeSites(type: String): List<UseSite> {
        val sites = mutableListOf<UseSite>()
        for (edge in edgesByOwner[type].orEmpty()) sites.add(siteOf(edge, kindOf(edge)))
        for (edge in descriptorMentions[type].orEmpty()) sites.add(siteOf(edge, "signature"))
        for (info in classes) {
            val binary = info.name.binaryName
            if (info.superclass?.binaryName == type || info.interfaces.any { it.binaryName == type }) {
                sites.add(UseSite(from = binary, kind = "extends", sourceFile = info.sourceFileName))
            }
            if (info.annotations.any { it.type.binaryName == type }) {
                sites.add(UseSite(from = binary, kind = "annotation", sourceFile = info.sourceFileName))
            }
            if (type in mixinTargets[binary].orEmpty()) {
                sites.add(UseSite(from = binary, kind = "mixin", sourceFile = info.sourceFileName))
            }
            for (method in info.methods) {
                val mentions = type in mentionedTypes(method.descriptor.descriptor)
                if (mentions || method.annotations.any { it.type.binaryName == type }) {
                    sites.add(
                        UseSite(
                            from = methodRef(binary, method.name, method.descriptor.descriptor),
                            kind = if (mentions) "signature" else "annotation",
                            sourceFile = info.sourceFileName,
                        ),
                    )
                }
            }
            for (field in info.fields) {
                val mentions = type in mentionedTypes(field.type.descriptor)
                if (mentions || field.annotations.any { it.type.binaryName == type }) {
                    sites.add(
                        UseSite(
                            from = "$binary#${field.name}",
                            kind = if (mentions) "signature" else "annotation",
                            sourceFile = info.sourceFileName,
                        ),
                    )
                }
            }
        }
        return sites
    }

    /** True when [type] is [owner] or one of its transitive supertypes. */
    private fun inherits(owner: String, type: String): Boolean = type in ancestors(owner)

    private fun ancestors(start: String): Set<String> = ancestorCache.getOrPut(start) {
        val seen = linkedSetOf(start)
        val queue = ArrayDeque(listOf(start))
        while (queue.isNotEmpty()) {
            for (parent in supertypes[queue.removeFirst()].orEmpty()) {
                if (seen.add(parent)) queue.addLast(parent)
            }
        }
        seen
    }

    private fun siteOf(edge: ReferenceEdge, kind: String): UseSite = UseSite(
        from = methodRef(edge.fromClass, edge.fromMember, edge.fromDescriptor),
        kind = kind,
        sourceFile = edge.sourceFile,
        line = edge.line,
    )

    private fun kindOf(edge: ReferenceEdge): String = when (edge.kind) {
        ReferenceKind.METHOD_CALL -> "call"
        ReferenceKind.FIELD_READ -> "read"
        ReferenceKind.FIELD_WRITE -> "write"
        ReferenceKind.TYPE_REFERENCE -> "ref"
    }

    /**
     * One mixin member selector: `name`, `name(params)ret`, `Lowner;name(params)ret`
     * or `Lowner;name:Ltype;`. [parameters] is the `(...)` part for a method,
     * [fieldType] the descriptor after `:` for a field; both `null` when absent.
     */
    internal data class Selector(
        val owner: String?,
        val name: String,
        val parameters: String?,
        val fieldType: String?,
    ) {
        companion object {
            fun parse(raw: String): Selector? {
                var text = raw.trim()
                var owner: String? = null
                if (text.startsWith("L") && ';' in text) {
                    owner = text.substring(1, text.indexOf(';')).replace('/', '.')
                    text = text.substring(text.indexOf(';') + 1)
                }
                val paren = text.indexOf('(')
                val colon = text.indexOf(':')
                val name = when {
                    paren >= 0 -> text.substring(0, paren)
                    colon >= 0 -> text.substring(0, colon)
                    else -> text
                }
                if (name.isEmpty() || name.any { it == '*' || it == ' ' || it == '/' }) return null
                val parameters = if (paren >= 0 && ')' in text) text.substring(paren, text.indexOf(')') + 1) else null
                val fieldType = if (paren < 0 && colon >= 0) text.substring(colon + 1) else null
                return Selector(owner, name, parameters, fieldType)
            }
        }
    }

    public companion object {
        private const val CONSTRUCTOR_NAME: String = "<init>"

        /** Rules that oblige existing subtypes to implement a method they never named. */
        private val NEW_REQUIREMENTS: Set<CompatRule> = setOf(
            CompatRule.INTERFACE_METHOD_ADDED,
            CompatRule.ABSTRACT_METHOD_ADDED,
            CompatRule.ABSTRACT_ADDED,
        )
        private const val MIXIN_ANNOTATION: String = "org.spongepowered.asm.mixin.Mixin"

        /** `@Mixin` value class literals and `targets` strings, as binary names. */
        private fun mixinTargetsOf(info: ClassInfo): List<String> {
            val mixin = info.annotations.firstOrNull { it.type.binaryName == MIXIN_ANNOTATION } ?: return emptyList()
            return annotationStrings(mixin.elements).mapNotNull { (element, text) ->
                when (element) {
                    "value" -> text.removeSuffix(".class").takeIf { text.endsWith(".class") }
                    "targets" -> text.replace('/', '.')
                    else -> null
                }
            }.distinct()
        }

        /**
         * Every leaf of an annotation's elements, recursively through arrays and
         * nested annotations, as (element name, text) with string quotes removed.
         */
        private fun annotationStrings(elements: Map<String, AnnotationValue>): List<Pair<String, String>> {
            val out = mutableListOf<Pair<String, String>>()
            fun walk(element: String, value: AnnotationValue) {
                when (value) {
                    is AnnotationValue.Scalar -> out.add(element to value.rendered.removeSurrounding("\""))
                    is AnnotationValue.Arr -> value.elements.forEach { walk(element, it) }
                    is AnnotationValue.Nested -> value.elements.forEach { (name, nested) -> walk(name, nested) }
                }
            }
            elements.forEach { (name, value) -> walk(name, value) }
            return out
        }

        /** The classes a JVM descriptor names (`Lfoo/Bar;` → `foo.Bar`); hostile text yields fewer. */
        private fun mentionedTypes(descriptor: String?): Set<String> {
            if (descriptor == null) return emptySet()
            val out = mutableSetOf<String>()
            var index = descriptor.indexOf('L')
            while (index >= 0) {
                val end = descriptor.indexOf(';', index)
                if (end < 0) break
                out.add(descriptor.substring(index + 1, end).replace('/', '.'))
                index = descriptor.indexOf('L', end)
            }
            return out
        }

        /**
         * `Binary#member(params)` for a consumer method, as `usages` prints its
         * call sites; anything unparseable degrades to `Binary#member`, never a throw.
         */
        public fun methodRef(binary: String, member: String, descriptor: String): String {
            val declaring = runCatching { typeNameFromBinaryName(binary) }.getOrNull()
                as? TypeName.ClassType ?: return "$binary#$member"
            val parameters = runCatching { JvmDescriptor.parse(descriptor) as? JvmDescriptor.Method }
                .getOrNull()?.parameters ?: return "$binary#$member"
            return SymbolRefPrinter.print(
                MemberSymbolRef(declaringType = declaring, name = member, parameterTypes = parameters),
            )
        }
    }
}

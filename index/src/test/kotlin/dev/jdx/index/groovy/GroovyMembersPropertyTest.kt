package dev.jdx.index.groovy

import dev.jdx.core.model.Access
import dev.jdx.core.model.AccessFlag
import dev.jdx.core.model.AnnotationInfo
import dev.jdx.core.model.ClassInfo
import dev.jdx.core.model.JvmDescriptor
import dev.jdx.core.model.MethodInfo
import dev.jdx.core.model.TypeKind
import dev.jdx.core.model.TypeName
import dev.jdx.core.model.kotlinViewKey
import dev.jdx.core.model.typeNameFromBinaryName
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import kotlin.random.Random
import org.junit.jupiter.api.Test

/**
 * Generated default arguments (issue #30): random parameter lists compiled the way
 * groovyc does it (one marked overload per default, dropped from the right), then
 * read back. The answer must be the truth or nothing, never something else.
 */
class GroovyMembersPropertyTest {

    private val types = listOf("int", "java.lang.String", "java.lang.Object")
    private val generated = AnnotationInfo(typeNameFromBinaryName("groovy.transform.Generated"))

    private data class Case(val method: MethodInfo, val overloads: List<MethodInfo>, val defaults: Set<Int>)

    private fun case(random: Random, named: Boolean): Case {
        val parameters = List(1 + random.nextInt(5)) { typeNameFromBinaryName(types[random.nextInt(types.size)]) to "p$it" }
        val defaults = parameters.indices.filter { random.nextBoolean() }.toSet()
        var kept = parameters.indices.toList()
        val overloads = defaults.sortedDescending().map { dropped ->
            kept = kept - dropped
            method(kept.map { parameters[it] }, named, listOf(generated))
        }
        return Case(method(parameters, named, emptyList()), overloads, defaults)
    }

    private fun method(parameters: List<Pair<TypeName, String>>, named: Boolean, annotations: List<AnnotationInfo>) = MethodInfo(
        name = "call",
        descriptor = JvmDescriptor.Method(parameters.map { it.first }, typeNameFromBinaryName("java.lang.Object")),
        access = Access.of(AccessFlag.PUBLIC),
        parameterNames = parameters.map { (_, name) -> name.takeIf { named } },
        annotations = annotations,
    )

    @Test
    fun `named parameters give back exactly the defaults that were declared`() {
        val random = Random(30)
        repeat(3_000) {
            val case = case(random, named = true)
            withClue(case) {
                GroovyMembers.defaultsOf(case.method, (case.overloads + case.method).shuffled(random)).indices shouldBe case.defaults
            }
        }
    }

    @Test
    fun `without names the answer is right or absent`() {
        val random = Random(31)
        var answered = 0
        repeat(3_000) {
            val case = case(random, named = false)
            val found = GroovyMembers.defaultsOf(case.method, case.overloads + case.method).indices
            if (found.isNotEmpty()) {
                answered++
                withClue(case) { found shouldBe case.defaults }
            }
        }
        (answered > 500) shouldBe true
    }

    @Test
    fun `missing and stray overloads never fold a visible method away`() {
        val random = Random(32)
        repeat(3_000) {
            val case = case(random, named = random.nextBoolean())
            val present = case.overloads.filter { random.nextInt(4) != 0 } + case.method +
                List(random.nextInt(2)) { case(random, named = true).method.copy(annotations = if (random.nextBoolean()) listOf(generated) else emptyList()) }
            val methods = present.distinctBy { it.descriptor }.shuffled(random)
            val info = ClassInfo(TypeName.ClassType("a", listOf("G")), TypeKind.CLASS, methods = methods, isGroovy = true)
            val seen = GroovyMembers.withViews(info)
            val written = methods.filter { it.annotations.isEmpty() }.map { kotlinViewKey(it.name, it.descriptor.descriptor) }
            withClue(methods) { written.none { it in seen.kotlinHiddenMethods } shouldBe true }
        }
    }
}

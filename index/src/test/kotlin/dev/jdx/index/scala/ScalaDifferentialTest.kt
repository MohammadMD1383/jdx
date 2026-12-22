package dev.jdx.index.scala

import dev.jdx.core.model.AccessFlag
import dev.jdx.core.model.ClassInfo
import dev.jdx.core.model.MethodInfo
import dev.jdx.core.model.ScalaNames
import dev.jdx.core.model.TypeKind
import dev.jdx.core.model.kotlinViewKey
import dev.jdx.index.asm.ClassReadResult
import dev.jdx.testsupport.fixtures.ScalaFixtureJars
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeGreaterThan
import java.io.File
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test

/**
 * The Scala view against the bytecode it describes (issue #30), over the fixtures
 * and both real `scala-library` jars: thousands of classes nobody wrote for this test.
 *
 * The oracle is what scalac put in the class file *besides* the signature: parameter
 * names and the generic `Signature`. The matcher never looks at either, so agreement
 * means the right overload was picked, not that the code agrees with itself.
 */
@Tag("tier2")
class ScalaDifferentialTest {

    private val GENERATED = Regex("""(x|evidence)\$\d+""")

    private class Tally(var methods: Int = 0, var viewed: Int = 0, val problems: MutableList<String> = mutableListOf(), val missed: MutableList<String> = mutableListOf())

    @Test
    fun `scala 2 fixtures agree with their bytecode`() = verify("fixtures-2", 0.95) { ScalaFixtureJars.jar(2) }

    @Test
    fun `scala 3 fixtures agree with their bytecode`() = verify("fixtures-3", 0.95) { ScalaFixtureJars.jar(3) }

    @Test
    fun `the scala 2 library agrees with its bytecode`() = verify("library-2", 0.95) { ScalaFixtureJars.scala2Library() }

    @Test
    fun `the scala 3 library agrees with its bytecode`() = verify("library-3", 0.95) { ScalaFixtureJars.scala3Library() }

    /**
     * The methods traits put into classes (issue #352), against the same oracle: their
     * trait's declaration must have the parameter names scalac wrote in the *class*.
     */
    @Test
    fun `mixed-in members agree with the class they were compiled into`() {
        assumeTrue(ScalaFixtureJars.available(), "no Scala fixture corpus")
        for ((label, jar) in listOf("library-2" to ScalaFixtureJars.scala2Library(), "library-3" to ScalaFixtureJars.scala3Library())) {
            ScalaCorpus.open(jar).use { corpus ->
                val infos = HashMap<String, ClassInfo?>()
                fun load(binary: String): ClassInfo? = infos.getOrPut(binary) {
                    (runCatching { corpus.read(binary.replace('.', '/')) }.getOrNull() as? ClassReadResult.Ok)?.info
                }
                val problems = mutableListOf<String>()
                var undeclared = 0
                var described = 0
                for (name in corpus.internalNames.filterIndexed { index, _ -> index % 9 == 0 }) {
                    val info = load(name.replace('/', '.')) ?: continue
                    if (info.scalaDeclaration == null || info.kind == TypeKind.INTERFACE) continue
                    val lens = ScalaInheritance(info, ::load) { ScalaViews.unitOf(it, corpus.siblings) }
                    undeclared += info.methods.count {
                        it.access.has(AccessFlag.PUBLIC) && !it.access.has(AccessFlag.STATIC) && !it.access.has(AccessFlag.SYNTHETIC) &&
                            !it.access.has(AccessFlag.BRIDGE) && it.name != "<init>" &&
                            kotlinViewKey(it.name, it.descriptor.descriptor) !in info.kotlinMethodViews
                    }
                    for ((member, method) in lens.mixedIn(info.name.binaryName)) {
                        described++
                        ScalaTypeText.member(member, false)
                        if (!namesAgree(member, method)) problems.add("$name#${method.name}: ${method.parameterNames} vs ${member.parameters.map { it.name }}")
                    }
                }
                println("scala mixins $label: $described of $undeclared undeclared public methods described, ${problems.size} problems")
                problems.take(5).shouldBeEmpty()
                described.toDouble() / undeclared shouldBeGreaterThan 0.6
            }
        }
    }

    private fun verify(label: String, minimumCoverage: Double, jar: () -> File) {
        assumeTrue(ScalaFixtureJars.available(), "no Scala fixture corpus")
        val tally = Tally()
        ScalaCorpus.open(jar()).use { corpus ->
            for (name in corpus.internalNames) check(corpus, name, tally)
        }
        println("scala differential $label: ${tally.viewed} of ${tally.methods} declared public methods have a Scala view, ${tally.problems.size} problems")
        tally.problems.take(60).forEach { println("  problem: ${it.take(300)}") }
        tally.missed.take(60).forEach { println("  missed: $it") }
        tally.problems.take(5).shouldBeEmpty()
        tally.methods shouldBeGreaterThan 50
        tally.viewed.toDouble() / tally.methods shouldBeGreaterThan minimumCoverage
    }

    private fun check(corpus: ScalaCorpus, name: String, tally: Tally) {
        // Names the model cannot represent (`Foo$$anon$1`) are refused before any Scala is read.
        val result = corpus.read(name) as? ClassReadResult.Ok ?: return
        result.warnings.forEach { tally.problems.add(it.message) }
        val info = result.info
        if (!info.isScala || info.scalaDeclaration == null) return
        val declaredNames = declaredNames(corpus, name)
        for (method in info.methods) {
            // Mixin forwarders are compiled into a class that never declared them; they are not its members.
            if (method.name !in declaredNames) continue
            if (method.name == "<init>" && info.kind == TypeKind.OBJECT) continue // deliberately left alone
            val isShown = method.access.has(AccessFlag.PUBLIC) && !method.access.has(AccessFlag.SYNTHETIC) &&
                !method.access.has(AccessFlag.BRIDGE) && method.name != "<clinit>" &&
                kotlinViewKey(method.name, method.descriptor.descriptor) !in helperKeys(info)
            if (!isShown) continue
            tally.methods++
            if (kotlinViewKey(method.name, method.descriptor.descriptor) in info.kotlinMethodViews) tally.viewed++ else tally.missed.add("$name#${method.name}${method.descriptor.descriptor}")
        }
        checkNames(corpus, name, info, tally)
    }

    private fun declaredNames(corpus: ScalaCorpus, name: String): Set<String> {
        val signature = ScalaViewsProbe.signature(corpus, name) ?: return emptySet()
        return listOf(name, "$name$").mapNotNull(signature::declaration).flatMap { it.members }.mapTo(HashSet()) { it.jvmName }
    }

    /** Hidden methods without a view of their own: default getters and trait helpers. */
    private fun helperKeys(info: ClassInfo): Set<String> = info.kotlinHiddenMethods - info.kotlinMethodViews.keys

    /** Every pair the matcher made has the parameter names and the type parameters of its method. */
    private fun checkNames(corpus: ScalaCorpus, name: String, info: ClassInfo, tally: Tally) {
        val signature = ScalaViewsProbe.signature(corpus, name) ?: return
        for ((internalName, isStatic) in listOf(name to false, "$name$" to true)) {
            val declaration = signature.declaration(internalName) ?: continue
            val candidates = info.methods.filter { it.access.has(AccessFlag.STATIC) == isStatic && !it.access.has(AccessFlag.SYNTHETIC) }
            for ((member, method) in ScalaMembers.pair(declaration.members, candidates, info.outerClass)) {
                val described = "$name#${method.name}${method.descriptor.descriptor} vs ${ScalaTypeText.member(member, false)}"
                if (!namesAgree(member, method)) tally.problems.add("names ${method.parameterNames}: $described")
                val declared = member.clauses.filterIsInstance<ScalaClause.Types>().sumOf { it.parameters.size }
                val compiled = method.genericSignature?.typeParameters?.size
                if (compiled != null && method.name != "<init>" && compiled != declared) tally.problems.add("type parameters: $described")
            }
        }
    }

    private fun namesAgree(member: ScalaMember, method: MethodInfo): Boolean {
        val declared = member.parameters.map { ScalaNames.encode(it.name) }
        val compiled = method.parameterNames.takeLast(declared.size)
        return declared.zip(compiled).all { (scala, jvm) ->
            // `x$1` and `evidence$2` are the compiler's own names, renumbered after the signature is written.
            jvm == null || scala == jvm || GENERATED.matches(jvm)
        }
    }
}

/** Reaches a class's decoded signature through the same lookup the reader uses. */
internal object ScalaViewsProbe {
    fun signature(corpus: ScalaCorpus, internalName: String): ScalaUnit? {
        var end = internalName.indexOf('$', internalName.lastIndexOf('/') + 2).let { if (it == -1) internalName.length else it }
        while (true) {
            (corpus.siblings.signatureOf(internalName.substring(0, end)) as? ScalaSignature.Readable)?.let { return it.unit }
            if (end == internalName.length) return null
            end = internalName.indexOf('$', end + 1).let { if (it == -1) internalName.length else it }
        }
    }
}

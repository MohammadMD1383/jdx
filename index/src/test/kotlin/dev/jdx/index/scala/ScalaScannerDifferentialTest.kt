package dev.jdx.index.scala

import dev.jdx.core.model.AccessFlag
import dev.jdx.core.model.ClassInfo
import dev.jdx.core.model.MethodInfo
import dev.jdx.index.asm.ClassReadResult
import dev.jdx.sources.ScalaScan
import dev.jdx.sources.scanScala
import dev.jdx.testsupport.fixtures.ScalaFixtureJars
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.doubles.shouldBeGreaterThan
import java.io.File
import java.util.zip.ZipFile
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test

/**
 * The `.scala` lexer against scalac itself (issue #351), over the sources of both
 * `scala-library` jars. A slice the lexer was *sure* of and got wrong is a failure of
 * this test. Being unsure is allowed, and counted.
 */
@Tag("tier2")
class ScalaScannerDifferentialTest {

    private class Tally(var asked: Int = 0, var right: Int = 0) {
        val wrong = ArrayList<String>()
        val reasons = HashMap<String, Int>()
        fun report(label: String) {
            println("scala lexer $label: $right right, ${wrong.size} wrong of $asked asked")
            wrong.take(40).forEach { println("  wrong: ${it.take(260)}") }
            reasons.entries.sortedByDescending { it.value }.take(25).forEach { println("  unsure: ${it.value} ${it.key.take(160)}") }
        }
    }

    private fun sources(jar: File): Map<String, List<Pair<String, String>>> = ZipFile(jar).use { zip ->
        zip.entries().asSequence().filter { it.name.endsWith(".scala") }
            .map { it.name to zip.getInputStream(it).use { stream -> stream.readBytes().toString(Charsets.UTF_8) } }
            .toList().groupBy { it.first.substringAfterLast('/') }
    }

    @Test
    fun `slices equal the positions scala 3 recorded`() = againstTasty("vs TASTy", minimumRight = 0.7) { _, _, _ -> null }

    /** The same gate with the line the class file records, which is what tells overloads apart. */
    @Test
    fun `slices of overloads told apart by their line equal the positions scala 3 recorded`() =
        againstTasty("with lines vs TASTy", minimumRight = 0.7) { corpus, info, method -> methodLine(corpus, info, method) }

    private fun methodLine(corpus: ScalaCorpus, info: ClassInfo, method: MethodInfo): Int? =
        if (method.name == "<init>") null else corpus.siblings.methodStartLine(info.name.binaryName.replace('.', '/'), method.name, method.descriptor.descriptor)

    private fun againstTasty(label: String, minimumRight: Double, line: (ScalaCorpus, ClassInfo, MethodInfo) -> Int?) {
        assumeTrue(ScalaFixtureJars.available(), "no Scala fixture corpus")
        val library = ScalaFixtureJars.scala3Library()
        val files = sources(ScalaFixtureJars.librarySources(library))
        val scans = HashMap<String, ScalaScan>()
        val tally = Tally()
        ScalaCorpus.open(library).use { corpus ->
            for (name in corpus.internalNames) {
                val unit = ScalaViews.unitOf(name, corpus.siblings) as? TastyUnit ?: continue
                val type = unit.typeSpan(name) ?: continue
                val (path, text) = files[type.fileName].orEmpty().firstOrNull { type.matches(it.second) } ?: continue
                val scan = scans.getOrPut(path) { scanScala(text) }
                val info = (corpus.read(name) as? ClassReadResult.Ok)?.info ?: continue
                val declaration = unit.declaration(name) ?: continue
                val methods = ScalaMembers.ownPairs(info, declaration).toMap()
                for (member in declaration.members) {
                    val exact = unit.memberSpan(name, member)?.lines ?: continue
                    tally.asked++
                    compare(scan, ScalaTarget(name, member.jvmName, member.parameters.size, methods[member]?.let { line(corpus, info, it) }), exact, path, tally)
                }
            }
        }
        tally.report(label)
        tally.wrong.take(5).shouldBeEmpty()
        tally.right.toDouble() / tally.asked shouldBeGreaterThan minimumRight
    }

    private fun compare(scan: ScalaScan, target: ScalaTarget, exact: IntRange, path: String, tally: Tally) {
        val match = when (scan) {
            is ScalaScan.Refused -> ScalaScanMatch.Failed("refused: $path ${scan.reason}")
            is ScalaScan.Scanned -> ScalaScanLookup.find(scan.declarations, target)
        }
        when (match) {
            is ScalaScanMatch.Failed -> tally.reasons.merge(match.reason.replace(Regex("[^ ]+ with \\d+ parameters|\\d+"), "N"), 1, Int::plus)
            is ScalaScanMatch.Found -> {
                val found = match.declaration.startLine..match.declaration.endLine
                if (found == exact) tally.right++ else tally.wrong.add("$path ${target.owner}#${target.method}/${target.parameterCount}: $found, scalac says $exact")
            }
        }
    }

    /**
     * Scala 2 has no recorded extents, but every method has a line table. Here the lookup
     * runs without it, and the table then has to agree with the slice.
     */
    @Test
    fun `scala 2 slices contain the lines of the code they claim`() {
        assumeTrue(ScalaFixtureJars.available(), "no Scala fixture corpus")
        val library = ScalaFixtureJars.scala2Library()
        val files = sources(ScalaFixtureJars.librarySources(library))
        val scans = HashMap<String, ScalaScan>()
        val tally = Tally()
        ScalaCorpus.open(library).use { corpus ->
            for (name in corpus.internalNames) {
                val info = (corpus.read(name) as? ClassReadResult.Ok)?.info ?: continue
                val packagePath = name.substringBeforeLast('/', "") + "/"
                val (path, text) = files[info.sourceFileName].orEmpty().singleOrNull { it.first.substringBeforeLast('/', "") + "/" == packagePath } ?: continue
                val scan = scans.getOrPut(path) { scanScala(text) }
                for (method in info.methods.filter { !it.access.has(AccessFlag.SYNTHETIC) && !it.access.has(AccessFlag.BRIDGE) }) {
                    val place = ScalaSources.locate(info, method, corpus.siblings) as? ScalaSourceResult.NotRecorded ?: continue
                    val recorded = place.target.recordedLine ?: continue
                    if (scan is ScalaScan.Refused) tally.reasons.merge("$path ${scan.reason}", 1, Int::plus)
                    if (scan !is ScalaScan.Scanned) continue
                    val match = ScalaScanLookup.find(scan.declarations, place.target.copy(recordedLine = null)) as? ScalaScanMatch.Found ?: continue
                    tally.asked++
                    val slice = match.declaration.startLine..match.declaration.endLine
                    if (recorded in slice) tally.right++ else tally.wrong.add("$path $name#${method.name}: $slice, code at $recorded")
                }
            }
        }
        tally.report("vs line tables")
        // Not all are lexer errors: a method mixed in from a trait can share the name and count of
        // a declared one. The lookup rejects these by the same line, so here they are only a rate.
        tally.right.toDouble() / tally.asked shouldBeGreaterThan 0.97
    }
}

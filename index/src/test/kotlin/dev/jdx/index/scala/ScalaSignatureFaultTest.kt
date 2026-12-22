package dev.jdx.index.scala

import dev.jdx.core.model.WarningCode
import dev.jdx.index.asm.AsmClassReader
import dev.jdx.index.asm.ClassReadResult
import dev.jdx.testsupport.fixtures.ScalaFixtureJars
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.time.Duration
import kotlin.random.Random
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertTimeoutPreemptively
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.tree.AnnotationNode
import org.objectweb.asm.tree.ClassNode

/**
 * Fault injection on Scala signatures (issue #30): real pickles and real `.tasty`
 * files, damaged. Whatever is done to them, the class still reads, nothing throws,
 * and it stays fast; damage that is noticed is reported.
 */
@Tag("tier2")
class ScalaSignatureFaultTest {

    private val topLevel = "dev/jdx/scalafix/Shape"

    @Test
    fun `damaged pickles never throw`() = withCorpus(2) { corpus ->
        for (name in listOf(topLevel, "dev/jdx/scalafix/Repo", "dev/jdx/scalafix/Overloads", "dev/jdx/scalafix/Scala2Only")) {
            survives(name, pickleOf(corpus, name), PickleUnit::read, corpus)
        }
    }

    @Test
    fun `damaged tasty files never throw`() = withCorpus(3) { corpus ->
        for (name in listOf(topLevel, "dev/jdx/scalafix/Repo", "dev/jdx/scalafix/Overloads", "dev/jdx/scalafix/Scala3Only")) {
            survives(name, corpus.tasty(name), TastyUnit::read, corpus)
        }
    }

    /** Applies every mutation family; the only exception allowed out of a unit is the format one. */
    private fun survives(name: String, original: ByteArray, read: (ByteArray) -> ScalaUnit, corpus: ScalaCorpus) {
        val classes = corpus.internalNames.filter { it == name || it.startsWith("$name$") }.mapNotNull { internalName ->
            (corpus.read(internalName, siblings = null) as? ClassReadResult.Ok)?.let { internalName to it.info }
        }
        val escaped = mutableListOf<String>()
        assertTimeoutPreemptively(Duration.ofSeconds(90)) {
            for ((label, bytes) in mutations(original)) {
                try {
                    val unit = read(bytes)
                    for ((internalName, info) in classes) {
                        val declaration = try {
                            unit.declaration(internalName)
                        } catch (_: ScalaUnsupportedException) {
                            null
                        } ?: continue
                        if (unit is TastyUnit) {
                            unit.typeSpan(internalName)
                            declaration.members.forEach { unit.memberSpan(internalName, it) }
                        }
                        // The views resolve types lazily, so matching is part of reading.
                        ScalaMembers.viewsFor(info, declaration, declaration)
                    }
                } catch (_: ScalaFormatException) {
                    // The contract: ScalaViews turns this one into a warning.
                } catch (failure: Throwable) {
                    escaped.add("$name $label: $failure")
                }
            }
        }
        escaped.take(10).shouldBeEmpty()
    }

    private fun mutations(original: ByteArray): Sequence<Pair<String, ByteArray>> = sequence {
        for (tenth in 0..9) yield("cut at $tenth/10" to original.copyOf(original.size * tenth / 10))
        val random = Random(30)
        repeat(1_500) { round ->
            val bytes = original.copyOf()
            repeat(1 + round % 4) { bytes[random.nextInt(bytes.size)] = random.nextInt(256).toByte() }
            yield("random bytes, round $round" to bytes)
        }
        // Self-references and huge lengths: small numbers and all-continuation bytes in every position.
        for (position in original.indices step 3) {
            for (value in listOf(0x00, 0x7F, 0x80, 0xFF)) {
                yield("byte $position = $value" to original.copyOf().also { it[position] = value.toByte() })
            }
        }
    }

    @Test
    fun `a corrupt pickle warns and keeps the jvm view`() = withCorpus(2) { corpus ->
        val node = ScalaCorpus.node(corpus.bytes(topLevel))
        signatureAnnotation(node).values[1] = "garbage"
        val result = AsmClassReader.read(write(node), topLevel, null, corpusWithout(corpus)) as ClassReadResult.Ok
        val warning = result.warnings.single()
        warning.code shouldBe WarningCode.SCALA_SIGNATURE_UNREADABLE
        warning.message shouldContain "dev.jdx.scalafix.Shape"
        warning.message shouldContain "showing the JVM view"
        // The annotation is the one thing this test changed on purpose.
        result.info.copy(annotations = emptyList()) shouldBe
            (corpus.read(topLevel, siblings = null) as ClassReadResult.Ok).info.copy(annotations = emptyList())
    }

    @Test
    fun `a missing tasty file warns and keeps the jvm view`() = withCorpus(3) { corpus ->
        val result = corpus.read(topLevel, corpusWithout(corpus)) as ClassReadResult.Ok
        result.warnings.single().message shouldContain "Shape.tasty is missing"
        result.info.isScala shouldBe true
        result.info.kotlinMethodViews shouldBe emptyMap()
    }

    @Test
    fun `a newer tasty version is refused by name`() = withCorpus(3) { corpus ->
        val bytes = corpus.tasty(topLevel)
        bytes[5] = (0x80 or 99).toByte() // the minor version, right after the magic and the major
        val siblings = ScalaSiblings({ corpus.bytes(it) }, { bytes })
        val result = corpus.read(topLevel, siblings) as ClassReadResult.Ok
        result.warnings.single().message shouldContain "TASTy version 28.99 is not supported"
    }

    @Test
    fun `types that double at every step stop at the budget`() {
        // Entry i is `Tuple2[i-1, i-1]`: 60 entries, 2^60 nodes when expanded.
        val pickle = PickleBuilder()
        val scala = pickle.externalPackage("scala")
        val tuple = pickle.external("Tuple2", scala)
        val prefix = pickle.entry(13, scala)
        var type = pickle.entry(16, prefix, pickle.external("Int", scala))
        repeat(60) { type = pickle.entry(16, prefix, tuple, type, type) }
        val owner = pickle.externalPackage("a")
        val name = pickle.name("Bomb")
        val self = pickle.nextIndex + 1
        val classInfo = pickle.entry(19, self)
        pickle.entry(6, name, owner, 0, classInfo)
        pickle.entry(8, pickle.name("boom"), self, 1 shl 9, pickle.entry(21, type))
        assertTimeoutPreemptively(Duration.ofSeconds(20)) {
            val outcome = runCatching { PickleUnit.read(pickle.bytes()).declaration("a/Bomb") }
            (outcome.exceptionOrNull() is ScalaFormatException) shouldBe true
        }
    }

    private fun corpusWithout(corpus: ScalaCorpus) = ScalaSiblings({ corpus.bytes(it) }, { null })

    private fun signatureAnnotation(node: ClassNode): AnnotationNode =
        node.visibleAnnotations.single { it.desc == "Lscala/reflect/ScalaSignature;" }

    private fun pickleOf(corpus: ScalaCorpus, name: String): ByteArray =
        PickleUnit.decodeAnnotation(listOf(signatureAnnotation(ScalaCorpus.node(corpus.bytes(name))).values[1] as String))

    private fun write(node: ClassNode): ByteArray = ClassWriter(0).also(node::accept).toByteArray()

    private fun withCorpus(version: Int, test: (ScalaCorpus) -> Unit) {
        assumeTrue(ScalaFixtureJars.available(), "no Scala fixture corpus")
        ScalaCorpus.open(ScalaFixtureJars.jar(version)).use(test)
    }
}

/** Writes small pickles by hand, for shapes no compiler produces. */
private class PickleBuilder {
    private val entries = mutableListOf<ByteArray>()
    val nextIndex: Int get() = entries.size

    fun name(text: String): Int = add(1, text.toByteArray())
    fun externalPackage(text: String): Int = entry(10, name(text))
    fun external(text: String, owner: Int): Int = entry(9, name(text), owner)
    fun entry(tag: Int, vararg references: Int): Int = add(tag, references.fold(ByteArray(0)) { all, it -> all + nat(it) })

    fun bytes(): ByteArray = entries.fold(nat(5) + nat(2) + nat(entries.size)) { all, it -> all + it }

    private fun add(tag: Int, payload: ByteArray): Int {
        entries.add(byteArrayOf(tag.toByte()) + nat(payload.size) + payload)
        return entries.size - 1
    }

    private fun nat(value: Int): ByteArray {
        val digits = generateSequence(value) { (it ushr 7).takeIf { rest -> rest != 0 } }.map { it and 0x7F }.toList().reversed()
        return ByteArray(digits.size) { (digits[it] or if (it < digits.size - 1) 0x80 else 0).toByte() }
    }
}

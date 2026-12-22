package dev.jdx.index.refs

import dev.jdx.core.model.Warning
import dev.jdx.core.model.WarningCode
import dev.jdx.index.artifact.ArtifactKind
import dev.jdx.index.artifact.ArtifactLoader
import dev.jdx.index.artifact.ArtifactRoot
import dev.jdx.index.artifact.ArtifactTestJars
import dev.jdx.index.asm.buildClass
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.property.Arb
import io.kotest.property.arbitrary.Codepoint
import io.kotest.property.arbitrary.az
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.CRC32
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes

/**
 * Unit, property-based and fault-injection tests for the indexed `.edges` v2 format
 * (issue #269): random-access target lookups decode only matching buckets, metadata
 * target indices open only classes that declare `throws` or carry annotations for the
 * target, cached metadata warnings avoid re-opening corrupt/unnameable classes, and
 * CRC-fixed structural corruption falls back cleanly with zero partial callbacks.
 */
class IndexedEdgeCacheTest {

    @TempDir
    private lateinit var tempDir: Path

    private fun callerClass(name: String, vararg targets: String): ByteArray = buildClass(name) {
        source("${name.substringAfterLast('/')}.java")
        method(Opcodes.ACC_PUBLIC, "run", "()V", null, null) {
            targets.forEachIndexed { index, target ->
                line(10 + index)
                invoke(Opcodes.INVOKESTATIC, target, "m$index", "()V")
            }
            code(Opcodes.RETURN to null)
        }
    }

    private fun classWithMetadata(
        internalName: String,
        throwsInternal: String? = null,
        classAnnotationDesc: String? = null,
        methodAnnotationDesc: String? = null,
        fieldAnnotationDesc: String? = null,
        callTarget: String? = null,
    ): ByteArray {
        val writer = ClassWriter(0)
        writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, internalName, null, "java/lang/Object", null)
        writer.visitSource("${internalName.substringAfterLast('/')}.java", null)
        if (classAnnotationDesc != null) {
            writer.visitAnnotation(classAnnotationDesc, true).visitEnd()
        }
        val field = writer.visitField(Opcodes.ACC_PUBLIC, "f", "I", null, null)
        if (fieldAnnotationDesc != null) {
            field.visitAnnotation(fieldAnnotationDesc, false).visitEnd()
        }
        field.visitEnd()
        val exceptions = if (throwsInternal != null) arrayOf(throwsInternal) else null
        val method = writer.visitMethod(Opcodes.ACC_PUBLIC, "go", "()V", null, exceptions)
        if (methodAnnotationDesc != null) {
            method.visitAnnotation(methodAnnotationDesc, true).visitEnd()
        }
        method.visitCode()
        if (callTarget != null) {
            method.visitMethodInsn(Opcodes.INVOKESTATIC, callTarget, "ping", "()V", false)
        }
        method.visitInsn(Opcodes.RETURN)
        method.visitMaxs(1, 1)
        method.visitEnd()
        writer.visitEnd()
        return writer.toByteArray()
    }

    private fun writeVarint(out: ByteArrayOutputStream, value: Int) {
        var v = value.toLong()
        while (v and 0x7fL.inv() != 0L) {
            out.write(((v and 0x7f) or 0x80).toInt())
            v = v ushr 7
        }
        out.write(v.toInt())
    }

    private fun writeRawString(out: ByteArrayOutputStream, value: String) {
        val b = value.toByteArray(Charsets.UTF_8)
        writeVarint(out, b.size)
        out.write(b)
    }

    private fun fixCrc(bytes: ByteArray): ByteArray {
        val end = bytes.size - 8
        val crc = CRC32().apply { update(bytes, 0, end) }.value
        for (i in 0 until 8) bytes[bytes.size - 1 - i] = (crc ushr (8 * i)).toByte()
        return bytes
    }

    @Test
    fun `warm lookupTargets returns only matching edges and candidate metadata entries without opening unrelated classes`() {
        val entries = linkedMapOf<String, ByteArray?>(
            "app/CallsX.class" to classWithMetadata("app/CallsX", callTarget = "lib/X"),
            "app/CallsY.class" to classWithMetadata("app/CallsY", callTarget = "lib/Y"),
            "app/ThrowsEx.class" to classWithMetadata("app/ThrowsEx", throwsInternal = "lib/Boom"),
            "app/AnnoClass.class" to classWithMetadata("app/AnnoClass", classAnnotationDesc = "Llib/Tag;"),
            "app/AnnoField.class" to classWithMetadata("app/AnnoField", fieldAnnotationDesc = "Llib/Tag;"),
            "app/AnnoMethod.class" to classWithMetadata("app/AnnoMethod", methodAnnotationDesc = "Llib/Tag;"),
            "app/Unnameable\$\$Synthetic.class" to callerClass("app/Unnameable\$\$Synthetic", "lib/Z"),
            "app/CorruptBytes.class" to byteArrayOf(1, 2, 3, 4),
            "app/Unreadable.class" to null,
        )
        val anchorJar = ArtifactTestJars.craftJar(
            tempDir.resolve("anchor.jar"),
            mapOf("app/CallsX.class" to entries["app/CallsX.class"]!!),
        )
        val root = CountingRoot(entries, libraryPath = anchorJar)
        val cache = EdgeCache(tempDir.resolve("edges-selective"))
        val key = cache.keyFor(root, null)!!

        // Cold build: reads every entry once.
        val coldEdges = mutableListOf<MatchedEdge>()
        val coldWarnings = mutableListOf<Pair<String, Warning>>()
        val coldUnreadable = mutableListOf<UnreadableEntry>()
        val coldMeta = mutableListOf<String>()
        cache.lookupTargets(
            root = root,
            key = key,
            targetOwners = setOf("lib.X"),
            metaTarget = "lib.Boom",
            wantThrows = true,
            wantAnnotations = true,
            visitUnreadable = { e, d -> coldUnreadable.add(UnreadableEntry(e, d)) },
            visitEdge = { e, edge -> coldEdges.add(MatchedEdge(e, edge)) },
            visitMetaWarning = { e, w -> coldWarnings.add(e to w) },
            visitMetaCandidate = { e, _ -> coldMeta.add(e) },
        )
        root.opens shouldBe entries.size
        coldEdges.map { it.entry to it.edge.toOwner } shouldContainExactly listOf("app/CallsX.class" to "lib.X")
        coldUnreadable shouldContainExactly listOf(UnreadableEntry("app/Unreadable.class", "boom app/Unreadable.class"))
        coldMeta shouldContainExactly listOf("app/ThrowsEx.class")
        coldWarnings.map { it.first to it.second.code } shouldContainExactly listOf(
            "app/Unnameable\$\$Synthetic.class" to WarningCode.UNNAMEABLE_CLASS,
            "app/CorruptBytes.class" to WarningCode.CORRUPT_CLASS,
        )

        // Warm lookup: opens ZERO class entries from the root.
        root.opens = 0
        val warmEdges = mutableListOf<MatchedEdge>()
        val warmWarnings = mutableListOf<Pair<String, Warning>>()
        val warmUnreadable = mutableListOf<UnreadableEntry>()
        val warmMeta = mutableListOf<String>()
        cache.lookupTargets(
            root = root,
            key = key,
            targetOwners = setOf("lib.X"),
            metaTarget = "lib.Boom",
            wantThrows = true,
            wantAnnotations = true,
            visitUnreadable = { e, d -> warmUnreadable.add(UnreadableEntry(e, d)) },
            visitEdge = { e, edge -> warmEdges.add(MatchedEdge(e, edge)) },
            visitMetaWarning = { e, w -> warmWarnings.add(e to w) },
            visitMetaCandidate = { e, bytes ->
                bytes shouldBe null
                warmMeta.add(e)
            },
        )
        root.opens shouldBe 0
        warmEdges shouldBe coldEdges
        warmUnreadable shouldBe coldUnreadable
        warmWarnings shouldBe coldWarnings
        warmMeta shouldBe coldMeta

        // Warm annotation lookup returns only the three classes annotated with @lib.Tag.
        val annoCandidates = mutableListOf<String>()
        cache.lookupTargets(
            root = root,
            key = key,
            targetOwners = emptySet(),
            metaTarget = "lib.Tag",
            wantThrows = false,
            wantAnnotations = true,
            visitUnreadable = { _, _ -> },
            visitEdge = { _, _ -> },
            visitMetaCandidate = { e, _ -> annoCandidates.add(e) },
        )
        root.opens shouldBe 0
        annoCandidates shouldContainExactly listOf(
            "app/AnnoClass.class",
            "app/AnnoField.class",
            "app/AnnoMethod.class",
        )
    }

    @Test
    fun `lookupTargets matches full scan filtering across generated call graphs and target subsets`(): Unit = runBlocking {
        val ownerArb = Arb.string(1..6, Codepoint.az())
        checkAll(10, Arb.list(Arb.list(ownerArb, 0..5), 1..6), Arb.int(0..10_000)) { classes, seed ->
            val jarEntries = classes.mapIndexed { idx, targets ->
                "g/C$idx.class" to callerClass("g/C$idx", *targets.map { "t/$it" }.toTypedArray())
            }.toMap()
            val jar = ArtifactTestJars.craftJar(tempDir.resolve("prop-$seed-${classes.size}.jar"), jarEntries)
            val cache = EdgeCache(tempDir.resolve("edges-prop-$seed"))
            ArtifactLoader.open(jar).use { root ->
                val key = cache.keyFor(root, null)!!
                val all = mutableListOf<MatchedEdge>()
                cache.scan(root, key) { entry, edges ->
                    if (edges is ClassEdges.Read) {
                        for (e in edges.edges) all.add(MatchedEdge(entry, e))
                    }
                }
                val distinctOwners = all.map { it.edge.toOwner }.distinct().sorted()
                val probeSets = buildList {
                    add(emptySet<String>())
                    add(setOf("t.absent"))
                    distinctOwners.forEach { add(setOf(it)) }
                    if (distinctOwners.size >= 2) {
                        add(setOf(distinctOwners.first(), distinctOwners.last(), "t.absent"))
                    }
                    add(distinctOwners.toSet())
                }
                for (targets in probeSets) {
                    val got = mutableListOf<MatchedEdge>()
                    cache.lookupTargets(
                        root = root,
                        key = key,
                        targetOwners = targets,
                        visitUnreadable = { _, _ -> },
                        visitEdge = { entry, edge -> got.add(MatchedEdge(entry, edge)) },
                    )
                    // Same edges in the same order a full scan visits them (issue #269).
                    got shouldBe all.filter { it.edge.toOwner in targets }
                }
            }
            Files.deleteIfExists(jar)
        }
    }

    @Test
    fun `CRC-fixed interior corruption in a target bucket falls back with zero partial callbacks and rewrites`() {
        val jar = ArtifactTestJars.craftJar(
            tempDir.resolve("corrupt-bucket.jar"),
            mapOf(
                "app/A.class" to callerClass("app/A", "lib/X", "lib/Y"),
                "app/B.class" to callerClass("app/B", "lib/Y"),
            ),
        )
        val cache = EdgeCache(tempDir.resolve("edges-bucket-fault"))
        ArtifactLoader.open(jar).use { root ->
            val key = cache.keyFor(root, null)!!
            val file = cache.fileFor(key)
            val expected = mutableListOf<MatchedEdge>()
            cache.lookupTargets(
                root = root,
                key = key,
                targetOwners = setOf("lib.Y"),
                visitUnreadable = { _, _ -> },
                visitEdge = { e, edge -> expected.add(MatchedEdge(e, edge)) },
            )
            expected.size shouldBe 2
            val pristine = Files.readAllBytes(file)

            // Corrupt the kindOrd byte of the second (last) edge in lib.Y's bucket (metaTargetCount == 0,
            // so edgeData ends at size - 8; last edge ends with 1-byte kindOrd + 1-byte lineCode).
            // Recompute CRC32 so header + directory still pass while decoding the bucket fails mid-way.
            val tampered = pristine.copyOf()
            tampered[tampered.size - 10] = 0x7f.toByte()
            fixCrc(tampered)
            Files.write(file, tampered)

            // Decoding lib.Y's bucket fails on edge #2 before ANY callback fires, falls back to the
            // live scan (delivering exactly the 2 expected edges, never 3), and rewrites pristine bytes.
            val recovered = mutableListOf<MatchedEdge>()
            cache.lookupTargets(
                root = root,
                key = key,
                targetOwners = setOf("lib.Y"),
                visitUnreadable = { _, _ -> },
                visitEdge = { e, edge -> recovered.add(MatchedEdge(e, edge)) },
            )
            recovered shouldBe expected
            Files.readAllBytes(file).contentEquals(pristine) shouldBe true
        }
    }

    @Test
    fun `the extractor stamp covers every class that decides edges or stored warnings`() {
        // A renamed class would silently hash as "unknown" and stop invalidating old files.
        for (name in EdgeCache.stampedClassNames) {
            withClue(name) { EdgeCache.stampedBytes(name) shouldNotBe null }
        }
    }

    @Test
    fun `v1 edge files are reported as stale by gc and not live by stats`() {
        val jar = ArtifactTestJars.craftJar(
            tempDir.resolve("legacy.jar"),
            mapOf("app/A.class" to callerClass("app/A", "lib/X")),
        )
        val cache = EdgeCache(tempDir.resolve("edges-legacy"))
        ArtifactLoader.open(jar).use { root ->
            val key = cache.keyFor(root, null)!!
            val file = cache.fileFor(key)
            Files.createDirectories(file.parent)
            val body = ByteArrayOutputStream().also { out ->
                out.write(byteArrayOf('J'.code.toByte(), 'D'.code.toByte(), 'X'.code.toByte(), 'E'.code.toByte()))
                writeVarint(out, 1) // legacy v1 format
                writeRawString(out, key.identity)
                writeRawString(out, EdgeCache.extractorStamp)
                writeVarint(out, key.size.toInt())
                writeVarint(out, 0)
            }.toByteArray()
            val full = fixCrc(body + ByteArray(8))
            Files.write(file, full)

            EdgeCache.staleReason(file) shouldBe "format version 1"
            EdgeCache.isLive(file) shouldBe false
            cache.readValid(key) shouldBe null

            // Next lookup transparently replaces the v1 file with a valid v2 file.
            val edges = mutableListOf<MatchedEdge>()
            cache.lookupTargets(
                root = root,
                key = key,
                targetOwners = setOf("lib.X"),
                visitUnreadable = { _, _ -> },
                visitEdge = { e, edge -> edges.add(MatchedEdge(e, edge)) },
            )
            edges.size shouldBe 1
            EdgeCache.staleReason(file) shouldBe null
            EdgeCache.isLive(file) shouldBe true
            cache.readValid(key) shouldNotBe null
        }
    }

    private class CountingRoot(
        private val entries: Map<String, ByteArray?>,
        override val libraryPath: Path,
    ) : ArtifactRoot {
        var opens = 0
        override val displayName: String = "counting.jar"
        override val kind: ArtifactKind = ArtifactKind.BINARY_JAR
        override val warnings: List<Warning> = emptyList()
        override fun classEntryPaths(): List<String> = entries.keys.toList()
        override fun openClass(path: String): InputStream {
            opens++
            return ByteArrayInputStream(entries[path] ?: throw IOException("boom $path"))
        }
        override fun stableId(): String = "counting"
        override fun close() {}
    }
}

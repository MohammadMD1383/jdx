package dev.jdx.index.scala

import dev.jdx.core.model.ClassInfo
import dev.jdx.index.artifact.ArtifactLoader
import dev.jdx.index.artifact.ArtifactRoot
import dev.jdx.index.asm.AsmClassReader
import dev.jdx.index.asm.ClassReadResult
import java.io.File
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode

/** Reads the Scala fixture and library jars the way `JdxService` does. */
internal class ScalaCorpus(private val root: ArtifactRoot) : AutoCloseable {

    val siblings = ScalaSiblings(
        classBytes = { name -> root.openClass("$name.class").use { it.readBytes() } },
        resourceBytes = { path -> root.openResource(path).use { it.readBytes() } },
    )

    val internalNames: List<String> = root.classEntryPaths().map { it.removeSuffix(".class") }

    fun bytes(internalName: String): ByteArray = root.openClass("$internalName.class").use { it.readBytes() }

    fun tasty(internalName: String): ByteArray = root.openResource("$internalName.tasty").use { it.readBytes() }

    fun read(internalName: String, siblings: ScalaSiblings? = this.siblings): ClassReadResult =
        AsmClassReader.read(bytes(internalName), internalName, null, siblings)

    fun info(internalName: String): ClassInfo = (read(internalName) as ClassReadResult.Ok).info

    override fun close() = root.close()

    companion object {
        fun open(jar: File): ScalaCorpus = ScalaCorpus(ArtifactLoader.openJar(jar.toPath()))

        fun node(bytes: ByteArray): ClassNode = ClassNode().also { ClassReader(bytes).accept(it, ClassReader.SKIP_FRAMES) }
    }
}

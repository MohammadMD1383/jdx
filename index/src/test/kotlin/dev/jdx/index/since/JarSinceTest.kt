package dev.jdx.index.since

import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes

/** `since --history` (issue #27): a library's versions are the jars it is given, oldest first. */
class JarSinceTest {

    /** name -> (descriptor, deprecated); "<field>" prefixes a field. */
    private fun classBytes(internal: String, members: Map<String, Pair<String, Boolean>>, deprecated: Boolean = false, public: Boolean = true): ByteArray {
        val cw = ClassWriter(0)
        val access = (if (public) Opcodes.ACC_PUBLIC else 0) or (if (deprecated) Opcodes.ACC_DEPRECATED else 0)
        cw.visit(Opcodes.V11, access or Opcodes.ACC_SUPER, internal, null, "java/lang/Object", null)
        for ((name, spec) in members) {
            val depFlag = if (spec.second) Opcodes.ACC_DEPRECATED else 0
            if (name.startsWith("<field>")) {
                cw.visitField(Opcodes.ACC_PUBLIC or depFlag, name.removePrefix("<field>"), spec.first, null, null).visitEnd()
            } else {
                cw.visitMethod(Opcodes.ACC_PUBLIC or depFlag, name.substringBefore('/'), spec.first, null, null).visitEnd()
            }
        }
        cw.visitEnd()
        return cw.toByteArray()
    }

    private fun jar(dir: Path, name: String, classes: Map<String, ByteArray>): Path {
        val p = dir.resolve(name)
        ZipOutputStream(Files.newOutputStream(p)).use { z ->
            for ((internal, bytes) in classes) {
                z.putNextEntry(ZipEntry("$internal.class"))
                z.write(bytes)
                z.closeEntry()
            }
        }
        return p
    }

    /** lib 1.0: Api#a(); 1.1: + b(int), field LIMIT; 1.2: a() deprecated, + Extra; 2.0: a() removed. */
    private fun versions(dir: Path): List<Path> = listOf(
        jar(dir, "lib-1.0.jar", mapOf("com/lib/Api" to classBytes("com/lib/Api", mapOf("a" to ("()V" to false))))),
        jar(
            dir, "lib-1.1.jar",
            mapOf("com/lib/Api" to classBytes("com/lib/Api", mapOf("a" to ("()V" to false), "b" to ("(I)V" to false), "<field>LIMIT" to ("I" to false)))),
        ),
        jar(
            dir, "lib-1.2.jar",
            mapOf(
                "com/lib/Api" to classBytes(
                    "com/lib/Api",
                    mapOf("a" to ("()V" to true), "b" to ("(I)V" to false), "b/2" to ("(Ljava/lang/String;)V" to false), "<field>LIMIT" to ("I" to false)),
                ),
                "com/lib/Api\$Extra" to classBytes("com/lib/Api\$Extra", emptyMap()),
            ),
        ),
        jar(
            dir, "lib-2.0.jar",
            mapOf(
                "com/lib/Api" to classBytes("com/lib/Api", mapOf("b" to ("(I)V" to false), "b/2" to ("(Ljava/lang/String;)V" to false)), deprecated = true),
                "com/lib/Api\$Extra" to classBytes("com/lib/Api\$Extra", emptyMap()),
            ),
        ),
    )

    private fun found(dir: Path, ref: String): JarSince.Outcome.Found {
        val outcome = JarSince(JarSince.versionsOf(versions(dir))).query(ref)
        assertTrue(outcome is JarSince.Outcome.Found, "expected a hit for $ref, got ${outcome.renderText()}")
        return outcome as JarSince.Outcome.Found
    }

    @Test
    fun `type in the oldest jar is since that version or earlier`(@TempDir dir: Path) {
        val hit = found(dir, "com.lib.Api").hits.single()
        assertEquals(JarSince.Hit("com.lib.Api", "class", "1.0", orEarlier = true, deprecatedIn = "2.0"), hit)
    }

    @Test
    fun `members report the version that added, deprecated and removed them`(@TempDir dir: Path) {
        val a = found(dir, "com.lib.Api#a").hits.single()
        assertEquals("com.lib.Api#a()  since 1.0 (or earlier) (deprecated in 1.2) (removed in 2.0)", "${a.ref}  ${a.sinceText()}")
        val b = found(dir, "com.lib.Api#b").hits
        assertEquals(listOf("com.lib.Api#b(int)", "com.lib.Api#b(java.lang.String)"), b.map { it.ref })
        assertEquals(listOf("1.1", "1.2"), b.map { it.since })
        assertEquals("1.2", found(dir, "com.lib.Api#b(java.lang.String)").hits.single().since)
        val limit = found(dir, "com.lib.Api#LIMIT").hits.single()
        assertEquals(JarSince.Hit("com.lib.Api#LIMIT", "field", "1.1", orEarlier = false, removedIn = "2.0"), limit)
    }

    @Test
    fun `nested types resolve by dotted name`(@TempDir dir: Path) {
        assertEquals("1.2", found(dir, "com.lib.Api.Extra").hits.single().since)
    }

    @Test
    fun `text and json carry the versions`(@TempDir dir: Path) {
        val f = found(dir, "com.lib.Api#b(int)")
        assertEquals("com.lib.Api#b(int)  since 1.1\nsource: 4 versions (1.0 .. 2.0) from lib-1.0.jar .. lib-2.0.jar", f.renderText())
        val json = f.toJson()
        assertTrue("\"since\":\"1.1\",\"orEarlier\":false,\"deprecatedIn\":null,\"removedIn\":null" in json, json)
        assertTrue("\"versions\":[{\"label\":\"1.0\"" in json, json)
    }

    @Test
    fun `a directory lists its jars in version order`(@TempDir dir: Path) {
        versions(dir)
        jar(dir, "lib-1.10.jar", mapOf("com/lib/Api" to classBytes("com/lib/Api", emptyMap())))
        assertEquals(listOf("1.0", "1.1", "1.2", "1.10", "2.0"), JarSince.versionsOf(listOf(dir)).map { it.label })
    }

    @Test
    fun `labels come from the file name`() {
        assertEquals("31.1-jre", JarSince.labelOf(Path.of("guava-31.1-jre.jar")))
        assertEquals("3.12.0", JarSince.labelOf(Path.of("commons-lang3-3.12.0.jar")))
        assertEquals("2.0-rc-1", JarSince.labelOf(Path.of("lib-2.0-rc-1.jar")))
        assertEquals("plain", JarSince.labelOf(Path.of("plain.jar")))
    }

    @Test
    fun `missing symbols and jars have exit codes`(@TempDir dir: Path) {
        val since = JarSince(JarSince.versionsOf(versions(dir)))
        assertEquals(1, since.query("com.lib.Nope").exitCode)
        assertEquals(1, since.query("com.lib.Api#nope").exitCode)
        assertEquals(3, since.query("com.lib.Api#").exitCode)
        assertEquals(5, JarSince(JarSince.versionsOf(listOf(dir.resolve("gone-1.0.jar")))).query("com.lib.Api").exitCode)
        assertEquals(3, JarSince(emptyList()).query("com.lib.Api").exitCode)
    }

    @Test
    fun `non-public types are not API`(@TempDir dir: Path) {
        val j = jar(dir, "hid-1.0.jar", mapOf("com/lib/Hidden" to classBytes("com/lib/Hidden", emptyMap(), public = false)))
        assertEquals(1, JarSince(JarSince.versionsOf(listOf(j))).query("com.lib.Hidden").exitCode)
    }
}

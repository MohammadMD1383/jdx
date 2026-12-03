package dev.jdx.index.service

import dev.jdx.core.model.WarningCode
import dev.jdx.index.artifact.ArtifactTestJars
import dev.jdx.index.artifact.NestedJars
import dev.jdx.index.asm.buildClass
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.Opcodes
import java.io.ByteArrayOutputStream
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Jar-in-jar (issue #176): nested `META-INF/jars/NAME.jar` and `META-INF/jarjar/NAME.jar`
 * are read in memory, never extracted, and every hit names the outer jar plus
 * the nested path.
 */
@Tag("tier2")
class NestedJarsTest {

    private fun roots(jar: Path) =
        JdxService.RootsSpec(jarSpecs = listOf(jar.toString()), includeJdk = false)

    private fun zipBytes(stored: Boolean = false, entries: Map<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, bytes) in entries.entries.sortedBy { it.key }) {
                val entry = ZipEntry(name)
                if (stored) {
                    entry.method = ZipEntry.STORED
                    entry.size = bytes.size.toLong()
                    entry.compressedSize = bytes.size.toLong()
                    entry.crc = java.util.zip.CRC32().also { it.update(bytes) }.value
                }
                zip.putNextEntry(entry)
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun libClass(name: String, literal: String): ByteArray =
        buildClass(name) {
            source("Lib.java")
            method(Opcodes.ACC_PUBLIC, "go", "()V", null, null) {
                line(3)
                ldc(literal)
                code(Opcodes.POP to null, Opcodes.RETURN to null)
            }
        }

    private fun libJar(literal: String, stored: Boolean = false, extra: Map<String, ByteArray> = emptyMap()): ByteArray =
        zipBytes(
            stored,
            mapOf(
                "inner/Lib.class" to libClass("inner/Lib", literal),
                "inner/lang/en_us.properties" to "inner.key=Inner value\n".toByteArray(),
                "data/inner/recipe/thing.json" to "{}".toByteArray(),
            ) + extra,
        )

    private fun fabricOuter(dir: Path, name: String = "mod.jar", nested: Map<String, ByteArray>): Path =
        ArtifactTestJars.craftJar(
            dir.resolve(name),
            mapOf(
                "outer/Main.class" to libClass("outer/Main", "outer.marker"),
                "fabric.mod.json" to "{}".toByteArray(),
            ) + nested,
        )

    @Test
    fun `layout predicate accepts flat jars under the known directories only`() {
        NestedJars.isNestedJarPath("META-INF/jars/lib.jar") shouldBe true
        NestedJars.isNestedJarPath("META-INF/jarjar/lib-1.0.jar") shouldBe true
        NestedJars.isNestedJarPath("META-INF/jars/") shouldBe false
        NestedJars.isNestedJarPath("META-INF/jars/sub/lib.jar") shouldBe false
        NestedJars.isNestedJarPath("META-INF/jars/readme.txt") shouldBe false
        NestedJars.isNestedJarPath("libs/lib.jar") shouldBe false
        NestedJars.isNestedJarPath("BOOT-INF/lib/spring-core-6.1.jar") shouldBe true
        NestedJars.isNestedJarPath("WEB-INF/lib/lib.jar") shouldBe true
        NestedJars.isNestedJarPath("BOOT-INF/lib/sub/lib.jar") shouldBe false
        NestedJars.isNestedJarPath("BOOT-INF/classes/lib.jar") shouldBe false
    }

    @Test
    fun `literals finds a string only the nested jar holds and names outer plus nested path`(@TempDir dir: Path) {
        val jar = fabricOuter(dir, nested = mapOf("META-INF/jars/inner.jar" to libJar("nested.only.marker")))
        val listing = (JdxService.literals("nested.only.marker", roots(jar)) as JdxService.ServiceOutcome.LiteralList).listing
        listing.hits.map { it.fromRef to it.artifact } shouldContainExactly listOf(
            "inner.Lib#go()" to "mod.jar!META-INF/jars/inner.jar",
        )
        listing.renderText() shouldContain "mod.jar!META-INF/jars/inner.jar"
    }

    @Test
    fun `literals still finds the outer jar's own strings`(@TempDir dir: Path) {
        val jar = fabricOuter(dir, nested = mapOf("META-INF/jars/inner.jar" to libJar("nested.only.marker")))
        val listing = (JdxService.literals("outer.marker", roots(jar)) as JdxService.ServiceOutcome.LiteralList).listing
        listing.hits.map { it.artifact }.toSet() shouldBe setOf("mod.jar")
    }

    @Test
    fun `literals reads a properties file inside a nested jar`(@TempDir dir: Path) {
        val jar = fabricOuter(dir, nested = mapOf("META-INF/jars/inner.jar" to libJar("x")))
        val listing = (JdxService.literals("Inner value", roots(jar)) as JdxService.ServiceOutcome.LiteralList).listing
        listing.hits.map { it.kind to it.artifact } shouldContainExactly listOf(
            "prop" to "mod.jar!META-INF/jars/inner.jar",
        )
    }

    @Test
    fun `resolve finds a class that only exists in the nested jar`(@TempDir dir: Path) {
        val jar = fabricOuter(dir, nested = mapOf("META-INF/jars/inner.jar" to libJar("x")))
        val listing = (JdxService.resolve("inner.Lib", roots(jar)) as JdxService.ServiceOutcome.SearchList).listing
        listing.hits.map { it.ref to it.artifact } shouldContain ("inner.Lib" to "mod.jar!META-INF/jars/inner.jar")
    }

    @Test
    fun `resources lists nested resources under the nested label`(@TempDir dir: Path) {
        val jar = fabricOuter(dir, nested = mapOf("META-INF/jars/inner.jar" to libJar("x")))
        val listing = (JdxService.resources("recipe/thing.json", roots(jar)) as JdxService.ServiceOutcome.ResourceList).listing
        listing.hits.map { it.path to it.artifact } shouldContainExactly listOf(
            "data/inner/recipe/thing.json" to "mod.jar!META-INF/jars/inner.jar",
        )
    }

    @Test
    fun `resources cat reads a nested resource`(@TempDir dir: Path) {
        val jar = fabricOuter(dir, nested = mapOf("META-INF/jars/inner.jar" to libJar("x")))
        val outcome = JdxService.resources(
            "inner/lang/en_us.properties",
            roots(jar),
            JdxService.ResourceOptions(cat = true),
        )
        outcome.renderText() shouldContain "inner.key=Inner value"
    }

    @Test
    fun `the in filter narrows to nested jars by label`(@TempDir dir: Path) {
        val jar = fabricOuter(dir, nested = mapOf("META-INF/jars/inner.jar" to libJar("shared.marker")))
        val onlyNested = JdxService.LiteralOptions(inArtifact = "META-INF/jars/")
        val listing = (JdxService.literals("marker", roots(jar), onlyNested) as JdxService.ServiceOutcome.LiteralList).listing
        listing.hits.map { it.artifact }.toSet() shouldBe setOf("mod.jar!META-INF/jars/inner.jar")
        val excluded = JdxService.LiteralOptions(exclude = "META-INF/jars/")
        val rest = (JdxService.literals("marker", roots(jar), excluded) as JdxService.ServiceOutcome.LiteralList).listing
        rest.hits.map { it.artifact }.toSet() shouldBe setOf("mod.jar")
    }

    @Test
    fun `Forge jarjar layout and STORED nested entries are read`(@TempDir dir: Path) {
        val jar = fabricOuter(
            dir,
            nested = mapOf("META-INF/jarjar/forge-lib.jar" to libJar("forge.marker", stored = true)),
        )
        val listing = (JdxService.literals("forge.marker", roots(jar)) as JdxService.ServiceOutcome.LiteralList).listing
        listing.hits.map { it.artifact } shouldContainExactly listOf("mod.jar!META-INF/jarjar/forge-lib.jar")
    }

    @Test
    fun `a nested jar inside a nested jar stacks the labels`(@TempDir dir: Path) {
        val deepest = libJar("deep.marker")
        val middle = libJar("mid.marker", extra = mapOf("META-INF/jars/deep.jar" to deepest))
        val jar = fabricOuter(dir, nested = mapOf("META-INF/jars/mid.jar" to middle))
        val listing = (JdxService.literals("deep.marker", roots(jar)) as JdxService.ServiceOutcome.LiteralList).listing
        listing.hits.map { it.artifact } shouldContainExactly
            listOf("mod.jar!META-INF/jars/mid.jar!META-INF/jars/deep.jar")
    }

    @Test
    fun `the same library nested in two mods reports one row per mod`(@TempDir dir: Path) {
        val lib = libJar("dup.marker")
        val a = fabricOuter(dir, "a.jar", mapOf("META-INF/jars/lib.jar" to lib))
        val b = fabricOuter(dir, "b.jar", mapOf("META-INF/jars/lib.jar" to lib))
        val spec = JdxService.RootsSpec(jarSpecs = listOf(a.toString(), b.toString()), includeJdk = false)
        val listing = (JdxService.literals("dup.marker", spec) as JdxService.ServiceOutcome.LiteralList).listing
        listing.hits.map { it.artifact }.toSet() shouldBe
            setOf("a.jar!META-INF/jars/lib.jar", "b.jar!META-INF/jars/lib.jar")
    }

    @Test
    fun `a nested file that is not a zip is skipped and the outer jar still reads`(@TempDir dir: Path) {
        val jar = fabricOuter(
            dir,
            nested = mapOf(
                "META-INF/jars/broken.jar" to "not a zip".toByteArray(),
                "META-INF/jars/inner.jar" to libJar("ok.marker"),
            ),
        )
        val listing = (JdxService.literals("ok.marker", roots(jar)) as JdxService.ServiceOutcome.LiteralList).listing
        listing.hits.map { it.artifact } shouldContainExactly listOf("mod.jar!META-INF/jars/inner.jar")
        val outer = (JdxService.literals("outer.marker", roots(jar)) as JdxService.ServiceOutcome.LiteralList).listing
        outer.hits.size shouldBe 1
    }

    @Test
    fun `nothing is extracted to disk`(@TempDir dir: Path) {
        val jar = fabricOuter(dir, nested = mapOf("META-INF/jars/inner.jar" to libJar("nested.only.marker")))
        val before = dir.toFile().list()!!.toSet()
        JdxService.literals("nested.only.marker", roots(jar))
        dir.toFile().list()!!.toSet() shouldBe before
    }

    @Test
    fun `Spring Boot BOOT-INF lib and WAR WEB-INF lib nested jars are read`(@TempDir dir: Path) {
        val boot = fabricOuter(
            dir,
            "app.jar",
            mapOf("BOOT-INF/lib/spring-lib.jar" to libJar("boot.marker", stored = true)),
        )
        val bootListing = (JdxService.literals("boot.marker", roots(boot)) as JdxService.ServiceOutcome.LiteralList).listing
        bootListing.hits.map { it.artifact } shouldContainExactly listOf("app.jar!BOOT-INF/lib/spring-lib.jar")
        val war = fabricOuter(dir, "app.war.jar", mapOf("WEB-INF/lib/web-lib.jar" to libJar("war.marker")))
        val warListing = (JdxService.literals("war.marker", roots(war)) as JdxService.ServiceOutcome.LiteralList).listing
        warListing.hits.map { it.artifact } shouldContainExactly listOf("app.war.jar!WEB-INF/lib/web-lib.jar")
        val resolved = (JdxService.resolve("inner.Lib", roots(boot)) as JdxService.ServiceOutcome.SearchList).listing
        resolved.hits.map { it.ref to it.artifact } shouldContain ("inner.Lib" to "app.jar!BOOT-INF/lib/spring-lib.jar")
    }

    private fun resolvedRefs(jar: Path, name: String) =
        (JdxService.resolve(name, roots(jar)) as JdxService.ServiceOutcome.SearchList).listing.hits.map { it.ref }

    @Test
    fun `Spring Boot and WAR app classes are indexed without the classes folder prefix`(@TempDir dir: Path) {
        val app = mapOf("com/acme/App.class" to libClass("com/acme/App", "app.marker"))
        val boot = ArtifactTestJars.craftJar(
            dir.resolve("app.jar"),
            app.mapKeys { "BOOT-INF/classes/${it.key}" } + mapOf("BOOT-INF/lib/lib.jar" to libJar("x", stored = true)),
        )
        resolvedRefs(boot, "com.acme.App") shouldContain "com.acme.App"
        resolvedRefs(boot, "App").none { it.startsWith("BOOT-INF") } shouldBe true
        val war = ArtifactTestJars.craftJar(
            dir.resolve("app.war"),
            app.mapKeys { "WEB-INF/classes/${it.key}" } + mapOf("WEB-INF/lib/lib.jar" to libJar("y")),
        )
        resolvedRefs(war, "com.acme.App") shouldContain "com.acme.App"
        val manifestOnly = ArtifactTestJars.craftJar(
            dir.resolve("thin.jar"),
            app.mapKeys { "BOOT-INF/classes/${it.key}" } + mapOf(
                "META-INF/MANIFEST.MF" to "Manifest-Version: 1.0\r\nSpring-Boot-Classes: BOOT-INF/classes/\r\n\r\n".toByteArray(),
            ),
        )
        resolvedRefs(manifestOnly, "com.acme.App") shouldContain "com.acme.App"
    }

    @Test
    fun `an ordinary jar with a BOOT-INF classes folder keeps the literal path`(@TempDir dir: Path) {
        val plain = ArtifactTestJars.craftJar(
            dir.resolve("plain.jar"),
            mapOf("BOOT-INF/classes/com/acme/App.class" to libClass("com/acme/App", "plain.marker")),
        )
        resolvedRefs(plain, "App") shouldContain "BOOT-INF.classes.com.acme.App"
    }

    private fun literalListing(jar: Path, needle: String) =
        (JdxService.literals(needle, roots(jar)) as JdxService.ServiceOutcome.LiteralList).listing

    /** [libJar] with its end-of-central-directory entry count set to the ZIP64 marker, but no ZIP64 records. */
    private fun brokenZip64(): ByteArray {
        val bytes = libJar("zip64.marker")
        var eocd = bytes.size - 22
        while (!(bytes[eocd] == 0x50.toByte() && bytes[eocd + 1] == 0x4b.toByte() &&
                bytes[eocd + 2] == 0x05.toByte() && bytes[eocd + 3] == 0x06.toByte())
        ) eocd--
        bytes[eocd + 10] = 0xFF.toByte()
        bytes[eocd + 11] = 0xFF.toByte()
        return bytes
    }

    @Test
    fun `a nested file that is not a zip warns with the outer jar and the nested path`(@TempDir dir: Path) {
        val jar = fabricOuter(
            dir,
            nested = mapOf(
                "META-INF/jars/broken.jar" to "not a zip".toByteArray(),
                "META-INF/jars/inner.jar" to libJar("ok.marker"),
            ),
        )
        val listing = literalListing(jar, "ok.marker")
        listing.hits.map { it.artifact } shouldContainExactly listOf("mod.jar!META-INF/jars/inner.jar")
        val warning = listing.warnings.single { it.code == WarningCode.NESTED_JAR_SKIPPED }
        warning.subject shouldBe "mod.jar!META-INF/jars/broken.jar"
        warning.message shouldBe "skipped nested jar mod.jar!META-INF/jars/broken.jar: is not a zip"
        listing.renderText() shouldContain "NESTED_JAR_SKIPPED"
    }

    @Test
    fun `a zip with a ZIP64 marker but no ZIP64 records warns and the query still succeeds`(@TempDir dir: Path) {
        val jar = fabricOuter(dir, nested = mapOf("META-INF/jars/big.jar" to brokenZip64()))
        val listing = literalListing(jar, "outer.marker")
        listing.hits.size shouldBe 1
        val warning = listing.warnings.single { it.code == WarningCode.NESTED_JAR_SKIPPED }
        warning.subject shouldBe "mod.jar!META-INF/jars/big.jar"
        warning.message shouldBe "skipped nested jar mod.jar!META-INF/jars/big.jar: has a bad central directory"
    }

    @Test
    fun `a skipped Spring Boot nested jar warns too and resolve carries the warning`(@TempDir dir: Path) {
        val jar = fabricOuter(dir, "app.jar", mapOf("BOOT-INF/lib/bad.jar" to "nope".toByteArray()))
        val listing = (JdxService.resolve("outer.Main", roots(jar)) as JdxService.ServiceOutcome.SearchList).listing
        listing.hits.map { it.artifact } shouldContain "app.jar"
        listing.warnings.map { it.code to it.subject } shouldContain
            (WarningCode.NESTED_JAR_SKIPPED to "app.jar!BOOT-INF/lib/bad.jar")
    }

    @Test
    fun `a readable nested jar adds no warning`(@TempDir dir: Path) {
        val jar = fabricOuter(dir, nested = mapOf("META-INF/jars/inner.jar" to libJar("fine.marker")))
        literalListing(jar, "fine.marker").warnings.none { it.code == WarningCode.NESTED_JAR_SKIPPED } shouldBe true
    }

    @Test
    fun `resources warns about a skipped nested jar and a miss names it`(@TempDir dir: Path) {
        val jar = fabricOuter(
            dir,
            nested = mapOf(
                "META-INF/jars/broken.jar" to "not a zip".toByteArray(),
                "META-INF/jars/inner.jar" to libJar("x"),
            ),
        )
        val hit = (JdxService.resources("recipe/thing.json", roots(jar)) as JdxService.ServiceOutcome.ResourceList).listing
        hit.warnings.map { it.code } shouldContain WarningCode.NESTED_JAR_SKIPPED
        val miss = JdxService.resources("no-such-file-anywhere", roots(jar))
        miss.renderText() shouldContain "skipped nested jar: mod.jar!META-INF/jars/broken.jar"
    }

    @Test
    fun `services modules and manifest carry the skipped nested jar warning`(@TempDir dir: Path) {
        val jar = fabricOuter(dir, nested = mapOf("META-INF/jars/broken.jar" to "not a zip".toByteArray()))
        val manifest = JdxService.manifest("", roots(jar))
        val modules = JdxService.modules("", roots(jar))
        val services = JdxService.services("", roots(jar))
        for (outcome in listOf(manifest, modules, services)) {
            outcome.renderText() shouldContain "mod.jar!META-INF/jars/broken.jar"
        }
    }

    private fun le(value: Long, bytes: Int): ByteArray =
        ByteArray(bytes) { ((value shr (8 * it)) and 0xFF).toByte() }

    /**
     * A genuine ZIP64 archive written by hand: STORED entries whose central headers
     * carry 0xFFFFFFFF sizes and offsets plus the ZIP64 extra field, and a ZIP64
     * end record and locator ahead of the classic end record.
     */
    private fun zip64Jar(entries: Map<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        class Rec(val name: ByteArray, val size: Long, val crc: Long, val offset: Long)
        val recs = mutableListOf<Rec>()
        for ((name, data) in entries.entries.sortedBy { it.key }) {
            val nameBytes = name.toByteArray()
            val crc = java.util.zip.CRC32().also { it.update(data) }.value
            recs.add(Rec(nameBytes, data.size.toLong(), crc, out.size().toLong()))
            out.write(le(0x04034b50, 4)); out.write(le(45, 2)); out.write(le(0, 2)); out.write(le(0, 2))
            out.write(le(0, 2)); out.write(le(0x21, 2)); out.write(le(crc, 4))
            out.write(le(data.size.toLong(), 4)); out.write(le(data.size.toLong(), 4))
            out.write(le(nameBytes.size.toLong(), 2)); out.write(le(0, 2))
            out.write(nameBytes); out.write(data)
        }
        val cdStart = out.size().toLong()
        for (r in recs) {
            out.write(le(0x02014b50, 4)); out.write(le(45, 2)); out.write(le(45, 2)); out.write(le(0, 2))
            out.write(le(0, 2)); out.write(le(0, 2)); out.write(le(0x21, 2)); out.write(le(r.crc, 4))
            out.write(le(0xFFFFFFFFL, 4)); out.write(le(0xFFFFFFFFL, 4))
            out.write(le(r.name.size.toLong(), 2)); out.write(le(28, 2)); out.write(le(0, 2))
            out.write(le(0, 2)); out.write(le(0, 2)); out.write(le(0, 4)); out.write(le(0xFFFFFFFFL, 4))
            out.write(r.name)
            out.write(le(1, 2)); out.write(le(24, 2))
            out.write(le(r.size, 8)); out.write(le(r.size, 8)); out.write(le(r.offset, 8))
        }
        val cdSize = out.size().toLong() - cdStart
        val zip64EndAt = out.size().toLong()
        out.write(le(0x06064b50, 4)); out.write(le(44, 8)); out.write(le(45, 2)); out.write(le(45, 2))
        out.write(le(0, 4)); out.write(le(0, 4))
        out.write(le(recs.size.toLong(), 8)); out.write(le(recs.size.toLong(), 8))
        out.write(le(cdSize, 8)); out.write(le(cdStart, 8))
        out.write(le(0x07064b50, 4)); out.write(le(0, 4)); out.write(le(zip64EndAt, 8)); out.write(le(1, 4))
        out.write(le(0x06054b50, 4)); out.write(le(0, 2)); out.write(le(0, 2))
        out.write(le(0xFFFF, 2)); out.write(le(0xFFFF, 2))
        out.write(le(0xFFFFFFFFL, 4)); out.write(le(0xFFFFFFFFL, 4)); out.write(le(0, 2))
        return out.toByteArray()
    }

    @Test
    fun `a ZIP64 nested jar is read in memory with no warning`(@TempDir dir: Path) {
        val nested = zip64Jar(
            mapOf(
                "inner/Lib.class" to libClass("inner/Lib", "zip64.only.marker"),
                "data/inner/recipe/thing.json" to "{}".toByteArray(),
            ),
        )
        val jar = fabricOuter(dir, nested = mapOf("META-INF/jars/big.jar" to nested))
        val listing = literalListing(jar, "zip64.only.marker")
        listing.hits.map { it.fromRef to it.artifact } shouldContainExactly
            listOf("inner.Lib#go()" to "mod.jar!META-INF/jars/big.jar")
        listing.warnings.none { it.code == WarningCode.NESTED_JAR_SKIPPED } shouldBe true
        val res = (JdxService.resources("recipe/thing.json", roots(jar)) as JdxService.ServiceOutcome.ResourceList).listing
        res.hits.map { it.artifact } shouldContainExactly listOf("mod.jar!META-INF/jars/big.jar")
    }

    @Test
    fun `a ZIP64 jar with a corrupt end record still warns`(@TempDir dir: Path) {
        val bytes = zip64Jar(mapOf("inner/Lib.class" to libClass("inner/Lib", "x")))
        // Break the ZIP64 end-record signature.
        val at = bytes.size - 22 - 20 - 56
        bytes[at] = 0
        val jar = fabricOuter(dir, nested = mapOf("META-INF/jars/big.jar" to bytes))
        val warning = literalListing(jar, "outer.marker").warnings.single { it.code == WarningCode.NESTED_JAR_SKIPPED }
        warning.message shouldBe "skipped nested jar mod.jar!META-INF/jars/big.jar: has a bad ZIP64 end record"
    }
}

package dev.jdx.index.since

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Runs against the test JVM's own ct.sym (JDK 21 toolchain): releases 8..20 plus the 21 image. */
class JdkSinceTest {
    private val since = JdkSince()

    private fun found(ref: String): JdkSince.Outcome.Found {
        val outcome = since.query(ref)
        assertTrue(outcome is JdkSince.Outcome.Found, "expected a hit for $ref, got ${outcome.renderText()}")
        return outcome as JdkSince.Outcome.Found
    }

    @Test
    fun `old class is since 8 or earlier`() {
        val hit = found("java.lang.String").hits.single()
        assertEquals(JdkSince.Hit("java.lang.String", "class", 8, orEarlier = true), hit)
        assertTrue(found("java.lang.String").renderText().startsWith("java.lang.String  since 8 (or earlier)"))
    }

    @Test
    fun `members report their own release`() {
        assertEquals(11, found("java.lang.String#isBlank").hits.single().since)
        assertEquals(12, found("java.lang.String#describeConstable").hits.single().since)
        assertEquals(9, found("java.util.Optional#stream").hits.single().since)
        assertEquals(17, found("java.util.HexFormat").hits.single().since)
    }

    @Test
    fun `overloads are listed separately and params pick one`() {
        val all = found("java.util.List#of").hits
        assertTrue(all.size > 10, "List.of has many overloads: $all")
        assertTrue(all.all { it.since == 9 && it.kind == "method" })
        val one = found("java.util.List#of(java.lang.Object[])").hits.single()
        assertEquals("java.util.List#of(java.lang.Object[])", one.ref)
        val indexOf = found("java.lang.String#indexOf(int, int, int)").hits.single()
        assertEquals(21, indexOf.since)
        assertEquals(true, found("java.lang.String#indexOf(int)").hits.single().orEarlier)
    }

    @Test
    fun `release only in the running image is the running feature`() {
        val hit = found("java.util.SequencedCollection").hits.single()
        assertEquals(21, hit.since)
        assertEquals(false, hit.orEarlier)
    }

    @Test
    fun `nested type by dotted name and fields`() {
        assertEquals("java.util.Map\$Entry", found("java.util.Map.Entry").hits.single().ref)
        val f = found("java.lang.Integer#MAX_VALUE").hits.single()
        assertEquals("field", f.kind)
        assertEquals("java.lang.Integer#MAX_VALUE", f.ref)
    }

    @Test
    fun `inherited member is found on the declaring supertype`() {
        // issue #295: OfVirtual declares no unstarted; Thread.Builder does
        val out = found("java.lang.Thread\$Builder\$OfVirtual#unstarted")
        val hit = out.hits.single()
        assertEquals("java.lang.Thread\$Builder#unstarted(java.lang.Runnable)", hit.ref)
        assertEquals("java.lang.Thread\$Builder\$OfVirtual", out.inherited?.type)
        assertEquals(19, out.inherited?.typeHit?.since)
        assertTrue(out.renderText().startsWith(
            "inherited: java.lang.Thread\$Builder\$OfVirtual (since 19 (preview; final in 21)) does not declare unstarted; " +
                "found on java.lang.Thread\$Builder\n",
        ), out.renderText())
        assertTrue("\"inheritedBy\":{\"type\":\"java.lang.Thread\$Builder\$OfVirtual\",\"since\":19" in out.toJson(), out.toJson())
        // superclass chain and interface default methods
        assertEquals("java.util.Collection#stream()", found("java.util.ArrayList#stream").hits.single().ref)
        assertEquals("java.util.Collection#stream()", found("java.util.ArrayList#stream()").hits.single().ref)
        // a member the type declares itself is not marked inherited
        assertEquals(null, found("java.lang.String#isBlank").inherited)
        assertEquals(1, since.query("java.util.ArrayList#noSuchMember").exitCode)
        assertEquals(1, since.query("java.util.ArrayList#stream(int)").exitCode)
    }

    @Test
    fun `override added later keeps the earlier inherited release`() {
        // issue #301: ArrayList declares hashCode only since 11; it inherited AbstractList's before
        val out = found("java.util.ArrayList#hashCode")
        val hit = out.hits.single()
        assertEquals(
            JdkSince.Hit(
                "java.util.ArrayList#hashCode()", "method", 8, orEarlier = true,
                declaredSince = 11, inheritedFrom = "java.util.AbstractList",
            ),
            hit,
        )
        assertEquals(null, out.inherited)
        assertTrue(out.renderText().startsWith(
            "java.util.ArrayList#hashCode()  since 8 (or earlier) (inherited from java.util.AbstractList before 11)\n",
        ), out.renderText())
        assertTrue(
            "{\"ref\":\"java.util.ArrayList#hashCode()\",\"kind\":\"method\",\"since\":8,\"orEarlier\":true," +
                "\"declaredSince\":11,\"inheritedFrom\":\"java.util.AbstractList\"}" in out.toJson(),
            out.toJson(),
        )
        assertEquals(8, found("java.util.ArrayList#equals(java.lang.Object)").hits.single().since)
        // a member that is really new keeps its own release and no inherited fields
        val isBlank = found("java.lang.String#isBlank").hits.single()
        assertEquals(null, isBlank.declaredSince)
        assertEquals(null, isBlank.inheritedFrom)
        // constructors are never inherited
        assertTrue(found("java.util.ArrayList#<init>").hits.all { it.inheritedFrom == null })
    }

    @Test
    fun `preview first releases are flagged with the final release`() {
        // issue #296: ct.sym PreviewFeature annotation (14+)
        val record = found("java.lang.Record").hits.single()
        assertEquals(JdkSince.Hit("java.lang.Record", "class", 14, orEarlier = false, preview = true, finalSince = 16), record)
        assertTrue(found("java.lang.Record").renderText().startsWith("java.lang.Record  since 14 (preview; final in 16)"))
        val ofVirtual = found("java.lang.Thread#ofVirtual").hits.single()
        assertEquals(19, ofVirtual.since)
        assertEquals(true, ofVirtual.preview)
        assertEquals(21, ofVirtual.finalSince)
        // members of a preview class are preview too
        assertEquals(21, found("java.lang.Thread\$Builder#unstarted").hits.single().finalSince)
        // JDK 13: preview APIs carried only @Deprecated(forRemoval = true)
        val formatted = found("java.lang.String#formatted").hits.single()
        assertEquals(13, formatted.since)
        assertEquals(true, formatted.preview)
        assertEquals(15, formatted.finalSince)
        // still preview in the running JDK 21 image
        val template = found("java.lang.StringTemplate").hits.single()
        assertEquals(true, template.preview)
        assertEquals(null, template.finalSince)
        assertTrue("since 21 (preview; not final in JDK 21)" in found("java.lang.StringTemplate").renderText())
        assertTrue("\"preview\":true,\"finalSince\":null" in found("java.lang.StringTemplate").toJson())
        // normal APIs carry no preview fields; deprecated-for-removal old APIs are not preview
        assertEquals(false, found("java.lang.String#isBlank").hits.single().preview)
        assertEquals(false, found("java.lang.Thread#suspend").hits.single().preview)
        assertEquals(false, found("java.util.HexFormat").hits.single().preview)
    }

    @Test
    fun `json envelope`() {
        val json = found("java.lang.String#isBlank").toJson()
        assertTrue(json.startsWith("{\"jdx\":1,\"ok\":true,\"command\":\"since\""), json)
        assertTrue("\"results\":[{\"ref\":\"java.lang.String#isBlank()\",\"kind\":\"method\",\"since\":11,\"orEarlier\":false}]" in json, json)
    }

    @Test
    fun `deprecated in and for removal in are reported`() {
        val observable = found("java.util.Observable").hits.single()
        assertEquals(9, observable.deprecatedSince)
        assertEquals(false, observable.forRemoval)
        assertTrue(found("java.util.Observable").renderText().startsWith("java.util.Observable  since 8 (or earlier) (deprecated in 9)"))

        val runFinalization = found("java.lang.Runtime#runFinalization()").hits.single()
        assertEquals(18, runFinalization.deprecatedSince)
        assertEquals(true, runFinalization.forRemoval)
        assertEquals(18, runFinalization.removalSince)
        assertTrue("since 8 (or earlier) (deprecated for removal in 18)" in found("java.lang.Runtime#runFinalization()").renderText())

        val boxing = found("java.lang.Integer#<init>(int)").hits.single()
        assertEquals(9, boxing.deprecatedSince)
        assertEquals(16, boxing.removalSince)
        assertTrue("(deprecated in 9, for removal in 16)" in found("java.lang.Integer#<init>(int)").renderText())
    }

    @Test
    fun `deprecated before the oldest ct sym release reads or earlier`() {
        val hit = found("java.lang.Thread#stop()").hits.single()
        assertEquals(8, hit.deprecatedSince)
        assertTrue("(deprecated in 8 or earlier, for removal in 18)" in found("java.lang.Thread#stop()").renderText(), found("java.lang.Thread#stop()").renderText())
    }

    @Test
    fun `non deprecated hits are unchanged`() {
        val hit = found("java.lang.String#isBlank").hits.single()
        assertEquals(null, hit.deprecatedSince)
        assertEquals(false, hit.forRemoval)
        assertTrue("deprecated" !in found("java.lang.String#isBlank").renderText())
        assertTrue("deprecatedSince" !in found("java.lang.String#isBlank").toJson())
    }

    @Test
    fun `deprecation in json`() {
        val json = found("java.lang.Integer#<init>(int)").toJson()
        assertTrue("\"deprecatedSince\":9,\"forRemoval\":true,\"removalSince\":16" in json, json)
        val observable = found("java.util.Observable").toJson()
        assertTrue("\"deprecatedSince\":9,\"forRemoval\":false,\"removalSince\":null" in observable, observable)
    }

    @Test
    fun `exit codes`() {
        assertEquals(1, since.query("java.lang.NoSuchTypeHere").exitCode)
        assertEquals(1, since.query("java.lang.String#noSuchMember").exitCode)
        assertEquals(1, since.query("java.lang.String#isBlank(int)").exitCode)
        assertEquals(3, since.query("String").exitCode)
        assertEquals(3, since.query("  ").exitCode)
        assertEquals(5, JdkSince(ctSym = Path.of("/nonexistent/ct.sym")).query("java.lang.String").exitCode)
        val bogus = Files.createTempFile("ct", ".sym")
        Files.writeString(bogus, "not a zip")
        try {
            assertEquals(5, JdkSince(ctSym = bogus).query("java.lang.String").exitCode)
        } finally {
            Files.delete(bogus)
        }
    }

    @Test
    fun `release letters`() {
        assertEquals(8, JdkSince.releaseOf('8'))
        assertEquals(10, JdkSince.releaseOf('A'))
        assertEquals(20, JdkSince.releaseOf('K'))
        assertEquals(null, JdkSince.releaseOf('-'))
    }

    @Test
    fun `label is the short release text for one hit (issue 27)`() {
        assertEquals("11", since.label("java.lang.String#isBlank()"))
        assertEquals("8 (or earlier)", since.label("java.lang.String"))
        assertTrue(since.label("java.lang.Integer#<init>(int)")!!.contains("deprecated in 9"))
        assertEquals(null, since.label("java.lang.String#valueOf"), "several overloads answer: no single label")
        assertEquals(null, since.label("com.example.NotJdk#foo()"))
        assertEquals(null, since.label("java.lang.String#noSuchMember()"))
    }

    @Test
    fun `removed APIs say the first release without them (issue 27)`() {
        val compiler = found("java.lang.Compiler").hits.single()
        assertEquals(21, compiler.removedIn)
        assertTrue(found("java.lang.Compiler").renderText().startsWith("java.lang.Compiler  since 8 (or earlier) (deprecated for removal in 9) (removed in 21)"))
        assertTrue(found("java.lang.Compiler").toJson().contains("\"removalSince\":9,\"removedIn\":21}"))
        assertEquals(11, found("java.lang.Runtime#runFinalizersOnExit").hits.single().removedIn)
        assertEquals(11, found("java.lang.Thread#destroy()").hits.single().removedIn)
        // still in the running JDK: nothing removed, and the JSON keeps the old fields
        assertEquals(null, found("java.lang.Thread#suspend()").hits.single().removedIn)
        assertEquals(null, found("java.lang.String#isBlank").hits.single().removedIn)
        assertTrue(!found("java.lang.String#isBlank").toJson().contains("removedIn"))
    }
}

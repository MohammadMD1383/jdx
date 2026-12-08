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
    fun `json envelope`() {
        val json = found("java.lang.String#isBlank").toJson()
        assertTrue(json.startsWith("{\"jdx\":1,\"ok\":true,\"command\":\"since\""), json)
        assertTrue("\"results\":[{\"ref\":\"java.lang.String#isBlank()\",\"kind\":\"method\",\"since\":11,\"orEarlier\":false}]" in json, json)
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
}

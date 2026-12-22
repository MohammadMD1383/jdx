package dev.jdx.index.artifact

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/** [HostJdk] on a JVM: the override is unset, so it is the running JDK. */
class HostJdkTest {

    @Test
    fun `without the native override the host jdk is the running one`() {
        System.getProperty(HostJdk.VERSION_PROPERTY) shouldBe null
        HostJdk.version() shouldBe Runtime.version()
        HostJdk.feature() shouldBe Runtime.version().feature()
    }

    @Test
    fun `an override wins, and an unparseable one is ignored`() {
        HostJdk.versionFrom("23.0.1+11") shouldBe Runtime.Version.parse("23.0.1+11")
        HostJdk.versionFrom("not a version") shouldBe Runtime.version()
    }
}

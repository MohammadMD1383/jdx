package dev.jdx.app

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.security.MessageDigest
import java.util.Base64

/**
 * `scripts/update-aur-package.sh` and the committed `packaging/aur` files (issue #316,
 * slice of #31). Offline: checksums are passed as flags, so the script never reaches for
 * curl. `aur.yml` covers what needs Arch: makepkg, pacman and the installed `jdx`.
 */
@DisabledOnOs(OS.WINDOWS, disabledReason = "POSIX sh script; pacman packages are Linux only")
class AurPackageScriptTest {

    @TempDir
    lateinit var out: File

    private val repoRoot = File(System.getProperty("user.dir")).parentFile
    private val script = File(repoRoot, "scripts/update-aur-package.sh")
    private val packageDir = File(repoRoot, "packaging/aur")

    private val shaA = "a".repeat(64)
    private val shaB = "0123456789abcdef".repeat(4)

    private data class Result(val exit: Int, val stdout: String, val stderr: String)

    private fun run(vararg args: String): Result {
        val process = ProcessBuilder(listOf("sh", script.absolutePath) + args).start()
        val stdout = process.inputStream.bufferedReader().readText()
        val stderr = process.errorStream.bufferedReader().readText()
        return Result(process.waitFor(), stdout, stderr)
    }

    @Test
    fun `committed package files are exactly what the script renders for their own release`() {
        val pkgbuild = File(packageDir, "PKGBUILD").readText()
        val version = Regex("""(?m)^pkgver=([0-9.]+)$""").find(pkgbuild)!!.groupValues[1]
        val shas = Regex("""'([0-9a-f]{64})'""").findAll(pkgbuild).map { it.groupValues[1] }.toList()
        shas.size shouldBe 2

        run(
            version, "--sha256", shas[0], "--license-sha256", shas[1], "--output-dir", out.path,
        ).exit shouldBe 0

        File(out, "PKGBUILD").readText() shouldBe pkgbuild
        File(out, ".SRCINFO").readText() shouldBe File(packageDir, ".SRCINFO").readText()
    }

    @Test
    fun `renders the version, release url and checksums into both files`() {
        val result = run(
            "v2.3.4", "--sha256", shaA, "--license-sha256", shaB, "--output-dir", out.path,
        )
        result.exit shouldBe 0
        result.stdout shouldContain "for jdx 2.3.4"

        val pkgbuild = File(out, "PKGBUILD").readText()
        pkgbuild shouldContain "\npkgver=2.3.4\n"
        pkgbuild shouldContain "/releases/download/v\$pkgver/jdx-\$pkgver-linux.tar.gz"
        pkgbuild shouldContain "sha256sums=('$shaA'\n            '$shaB')\n"
        pkgbuild shouldContain "depends=('java-runtime>=21')"

        val srcinfo = File(out, ".SRCINFO").readText()
        srcinfo shouldContain "\n\tpkgver = 2.3.4\n"
        srcinfo shouldContain "\n\tsource = https://github.com/MohammadMD1383/jdx/releases/download/" +
            "v2.3.4/jdx-2.3.4-linux.tar.gz\n"
        srcinfo shouldContain "\n\tsha256sums = $shaA\n\tsha256sums = $shaB\n"
        out.list()!!.sorted() shouldBe listOf(".SRCINFO", "PKGBUILD")
    }

    @Test
    fun `bad input exits 3 or 5 without touching the output`() {
        val shas = arrayOf("--sha256", shaA, "--license-sha256", shaB, "--output-dir", out.path)
        run("1.8", *shas).exit shouldBe 3
        run(*shas).exit shouldBe 3
        run("1.2.3", "--bogus").exit shouldBe 3
        run("1.2.3", "--sha256").exit shouldBe 3
        val badShas = listOf("ABC" to shaB, shaA to "A".repeat(64))
        for ((sha, licenseSha) in badShas) {
            val bad = run(
                "1.2.3", "--sha256", sha, "--license-sha256", licenseSha, "--output-dir", out.path,
            )
            bad.exit shouldBe 5
            bad.stderr shouldContain "is not a lowercase sha256"
        }
        out.list()!!.toList() shouldBe emptyList()
    }

    /** Fingerprint from https://archlinux.org/news/aur-migration-new-ssh-hostkeys/. */
    @Test
    fun `the pinned AUR host key has the fingerprint Arch Linux published`() {
        val keys = File(packageDir, "known_hosts").readLines().filterNot { it.startsWith("#") }
        keys.size shouldBe 1
        val (host, type, key) = keys.single().split(' ')
        host shouldBe "aur.archlinux.org"
        type shouldBe "ssh-ed25519"
        val digest = MessageDigest.getInstance("SHA-256").digest(Base64.getDecoder().decode(key))
        Base64.getEncoder().withoutPadding().encodeToString(digest) shouldBe
            "RFzBCUItH9LZS0cKB5UE6ceAYhBD5C8GeOBip8Z11+4"
    }
}

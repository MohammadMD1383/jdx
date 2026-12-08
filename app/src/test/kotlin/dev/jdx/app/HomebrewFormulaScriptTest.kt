package dev.jdx.app

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS
import java.io.File
import java.nio.file.Files

/**
 * `scripts/update-homebrew-formula.sh` and the committed `Formula/jdx.rb`
 * (issue #289, slice of #31). Offline: checksums are passed with `--sha-*`,
 * so the script never reaches for curl.
 */
@DisabledOnOs(OS.WINDOWS, disabledReason = "POSIX sh script; Homebrew is macOS/Linux only")
class HomebrewFormulaScriptTest {

    private val repoRoot = File(System.getProperty("user.dir")).parentFile
    private val script = File(repoRoot, "scripts/update-homebrew-formula.sh")
    private val formula = File(repoRoot, "Formula/jdx.rb")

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
    fun `committed formula is exactly what the script renders for its own release`() {
        val text = formula.readText()
        val version = Regex("""/releases/download/v([0-9.]+)/""").find(text)!!.groupValues[1]
        val macos = Regex("""macos\.tar\.gz"\s+sha256 "([0-9a-f]{64})"""").find(text)!!.groupValues[1]
        val linux = Regex("""linux\.tar\.gz"\s+sha256 "([0-9a-f]{64})"""").find(text)!!.groupValues[1]
        val out = Files.createTempFile("jdx-formula", ".rb").toFile()
        try {
            run(version, "--sha-macos", macos, "--sha-linux", linux, "--output", out.absolutePath).exit shouldBe 0
            out.readText() shouldBe text
        } finally {
            out.delete()
        }
    }

    @Test
    fun `renders per-OS release urls, checksums and the pinned JDK`() {
        val out = Files.createTempFile("jdx-formula", ".rb").toFile()
        try {
            val result = run("v2.3.4", "--sha-macos", shaA, "--sha-linux", shaB, "--output", out.absolutePath)
            result.exit shouldBe 0
            result.stdout shouldContain "for jdx 2.3.4"
            val text = out.readText()
            text shouldContain "class Jdx < Formula"
            text shouldContain "url \"https://github.com/MohammadMD1383/jdx/releases/download/v2.3.4/jdx-2.3.4-macos.tar.gz\"\n" +
                "    sha256 \"$shaA\""
            text shouldContain "url \"https://github.com/MohammadMD1383/jdx/releases/download/v2.3.4/jdx-2.3.4-linux.tar.gz\"\n" +
                "    sha256 \"$shaB\""
            text shouldContain "depends_on \"openjdk@21\""
            text shouldContain "Language::Java.java_home_env(\"21\")"
            text shouldContain "shell_output(\"#{bin}/jdx version\")"
        } finally {
            out.delete()
        }
    }

    @Test
    fun `bad input exits 3 or 5 without touching the output`() {
        val out = File(Files.createTempDirectory("jdx-formula").toFile(), "jdx.rb")
        run("1.8", "--sha-macos", shaA, "--sha-linux", shaB, "--output", out.absolutePath).exit shouldBe 3
        run("--sha-macos", shaA, "--sha-linux", shaB, "--output", out.absolutePath).exit shouldBe 3
        run("1.2.3", "--bogus").exit shouldBe 3
        run("1.2.3", "--sha-macos").exit shouldBe 3
        val badSha = run("1.2.3", "--sha-macos", "ABC", "--sha-linux", shaB, "--output", out.absolutePath)
        badSha.exit shouldBe 5
        badSha.stderr shouldContain "is not a lowercase sha256"
        out.exists() shouldBe false
    }
}

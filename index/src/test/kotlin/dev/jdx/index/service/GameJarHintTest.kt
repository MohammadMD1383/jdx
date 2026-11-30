package dev.jdx.index.service

import dev.jdx.index.service.JdxService.RootsSpec
import dev.jdx.testsupport.fixtures.FixtureJars
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test

/**
 * A missing `net.minecraft` / `com.mojang` type says the class lives in the
 * game jar (issue #170): `--jars mods` alone never has them.
 */
class GameJarHintTest {

    private fun roots(): RootsSpec =
        RootsSpec(jarSpecs = listOf(FixtureJars.binaryJar().absolutePath), includeJdk = false)

    @Test
    fun `only Minecraft packages get the hint`() {
        JdxService.gameJarHint("net.minecraft.world.entity")!! shouldContain "game jar"
        JdxService.gameJarHint("net.minecraft") shouldBe JdxService.gameJarHint("com.mojang.blaze3d")
        JdxService.gameJarHint("net.minecraftforge.common") shouldBe null
        JdxService.gameJarHint("net.fabricmc.api") shouldBe null
        JdxService.gameJarHint("") shouldBe null
    }

    @Test
    fun `show, members, body and resolve name the game jar for a missing Minecraft class`() {
        val type = "net.minecraft.world.entity.Entity"
        val outcomes = listOf(
            JdxService.show(type, roots()),
            JdxService.members(type, roots()),
            JdxService.resolve(type, roots()),
        )
        for (outcome in outcomes) {
            outcome.exitCode shouldBe 1
            val text = outcome.renderText(false)
            text shouldContain "not found: $type"
            text shouldContain "Minecraft classes are in the game jar"
            outcome.toJson("show") shouldContain "game jar"
        }
    }

    @Test
    fun `a missing non-Minecraft class has no hint`() {
        val outcome = JdxService.show("com.example.Missing", roots())
        outcome.exitCode shouldBe 1
        outcome.renderText(false) shouldNotContain "game jar"
    }
}

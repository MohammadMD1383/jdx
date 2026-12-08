package dev.jdx.site

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test

/**
 * High-impression, low-click pages need a `<title>` and meta description that say what
 * jdx is, so a searcher has a reason to click. Lengths follow the same limits as the
 * SEO guides in [SiteManifestTest]: titles around 60 characters, descriptions at most 160.
 */
class SeoSnippetsTest {

    @Test
    fun `changelog and docs index snippets name the product and fit a search result`() {
        checkTitle(ProductPages.CHANGELOG_HEAD_TITLE)
        checkTitle(ProductPages.DOCS_HEAD_TITLE)
        checkDescription(ProductPages.changelogDescription("v1.8.6"))
        checkDescription(ProductPages.changelogDescription("v10.20.30"))
        checkDescription(ProductPages.changelogDescription(null))
        checkDescription(ProductPages.DOCS_DESCRIPTION)
        ProductPages.CHANGELOG_HEAD_TITLE shouldContain "CLI"
        ProductPages.DOCS_HEAD_TITLE shouldContain "CLI"
        ProductPages.changelogDescription("v1.8.6") shouldContain "up to v1.8.6"
    }

    @Test
    fun `installation and command-reference snippets name the product and fit a search result`() {
        val installation = SiteManifest.gettingStarted.docs.single { it.path == "docs/installation/" }
        val reference = SiteManifest.reference.docs.single { it.path == "docs/reference/" }
        val installationTitle = installation.headTitle ?: error("installation needs a headTitle")
        val referenceTitle = reference.headTitle ?: error("reference needs a headTitle")
        val installationDescription = installation.description ?: error("installation needs a description")
        val referenceDescription = reference.description ?: error("reference needs a description")
        checkTitle(installationTitle)
        checkTitle(referenceTitle)
        checkDescription(installationDescription)
        checkDescription(referenceDescription)
        installationTitle shouldContain "CLI"
        referenceTitle shouldContain "members"
    }

    @Test
    fun `landing and installation snippets lead with what searchers type`() {
        checkTitle(ProductPages.LANDING_HEAD_TITLE)
        checkDescription(ProductPages.LANDING_DESCRIPTION)
        ProductPages.LANDING_HEAD_TITLE.startsWith("jdx") shouldBe true
        ProductPages.LANDING_HEAD_TITLE shouldContain "JAR"
        ProductPages.LANDING_DESCRIPTION shouldContain "Download jdx"
        val installation = SiteManifest.gettingStarted.docs.single { it.path == "docs/installation/" }
        installation.headTitle.orEmpty().startsWith("Download & install jdx") shouldBe true
        installation.description.orEmpty().startsWith("Download jdx") shouldBe true
    }

    @Test
    fun `usages snippet is not a repetition of the command name`() {
        val title = ReferencePages.COMMAND_HEAD_TITLES["usages"] ?: error("usages needs a headTitle override")
        val description = ReferencePages.COMMAND_DESCRIPTIONS["usages"] ?: error("usages needs a description override")
        checkTitle(title)
        checkDescription(description)
        title.lowercase().contains("find usages") shouldBe false
        description shouldContain "bytecode"
    }

    private fun checkTitle(title: String) {
        title shouldContain "jdx"
        (title.length <= 60) shouldBe true
    }

    private fun checkDescription(description: String) {
        description shouldContain "jdx"
        description.lowercase() shouldContain "cli"
        (description.length <= 160) shouldBe true
    }
}

package dev.jdx.site

/**
 * THE place that decides which repository Markdown becomes which site page, and where it sits
 * in the documentation hierarchy (Getting started -> Guides -> Reference -> Advanced).
 *
 * Adding a doc: put the file under `docs/guide/` (or wherever it belongs) and add one
 * [DocSource] line below. `SiteManifestTest` fails when a Markdown file in the repository is
 * neither listed here nor in [excludedMarkdown], so a new doc cannot silently miss the site.
 *
 * URLs are flat (`docs/<slug>/`) on purpose: moving a page between sections must never
 * change its URL — that would break inbound links and search rankings.
 */
object SiteManifest {
    /** One Markdown file published as one documentation page. */
    data class DocSource(
        val sourcePath: String,
        val path: String,
        /** Short sidebar label; defaults to the doc's H1. */
        val navTitle: String? = null,
        /** Meta description; defaults to the doc's first paragraph. */
        val description: String? = null,
        /**
         * `<title>` when the H1 plus ` · jdx docs` is the wrong length for a search result.
         * The H1 stays the on-page title and the Open Graph title.
         */
        val headTitle: String? = null,
        /** Whether inline `jdx <cmd> --flag` mentions are checked against the real CLI. */
        val lintCommands: Boolean = true,
    )

    data class Section(val title: String, val anchor: String, val summary: String, val docs: List<DocSource>)

    val gettingStarted = Section(
        title = "Getting started",
        anchor = "getting-started",
        summary = "What jdx is, how to install it, your first queries, and wiring it into your AI agent.",
        docs = listOf(
            DocSource("docs/guide/introduction.md", "docs/introduction/", navTitle = "Introduction"),
            DocSource(
                "docs/guide/installation.md",
                "docs/installation/",
                navTitle = "Installation",
                headTitle = "Download & install jdx — Java JAR inspector CLI + MCP",
                description = "Download jdx and install it with one command on Linux, macOS or Windows (JDK 21+). A free CLI and MCP server that reads members, bodies and usages of any JAR.",
            ),
            DocSource("docs/guide/quickstart.md", "docs/quickstart/", navTitle = "Quickstart"),
            DocSource("docs/guide/ai-agents.md", "docs/ai-agents/", navTitle = "Use with AI agents"),
        ),
    )

    val guides = Section(
        title = "Guides",
        anchor = "guides",
        summary = "Task-oriented guides: naming symbols, choosing a classpath, reading Maven and Gradle dependency source, reading and navigating code, finding which jar contains a class, decompiling a jar, reading Javadoc from a jar, reading a Kotlin library API from a jar, a javap alternative, a JD-GUI alternative, smaller answers for agents, Minecraft mod jars, finding which mod in a modpack, which mod adds an item or translation key, mixin targets, Minecraft and mod version diffs, upgrades, output, the Java MCP server, and serving.",
        docs = listOf(
            DocSource("docs/guide/symbol-references.md", "docs/symbol-references/", navTitle = "Symbol references"),
            DocSource("docs/guide/classpath.md", "docs/classpath/", navTitle = "Classpath & workspaces"),
            DocSource("docs/guide/reading-code.md", "docs/reading-code/", navTitle = "Reading code"),
            DocSource(
                "docs/guide/reduce-agent-tokens-java.md",
                "docs/reduce-agent-tokens-java/",
                navTitle = "Agent context for Java",
            ),
            DocSource(
                "docs/guide/find-class-in-jar.md",
                "docs/find-class-in-jar/",
                navTitle = "Find a class in a JAR",
                headTitle = "Find class in jar — which jar contains a class · jdx",
            ),
            DocSource(
                "docs/guide/read-jar-from-terminal.md",
                "docs/read-jar-from-terminal/",
                navTitle = "Read and decompile a JAR",
            ),
            DocSource(
                "docs/guide/read-javadoc-from-jar.md",
                "docs/read-javadoc-from-jar/",
                navTitle = "Read Javadoc from a jar",
                headTitle = "Read Javadoc from a jar in the terminal · jdx",
            ),
            DocSource(
                "docs/guide/dependency-source.md",
                "docs/dependency-source/",
                navTitle = "Dependency source",
                headTitle = "View source code of a Maven dependency · jdx",
            ),
            DocSource(
                "docs/guide/kotlin-jar-api.md",
                "docs/kotlin-jar-api/",
                navTitle = "Kotlin API from a jar",
                headTitle = "Read a Kotlin library API from a compiled jar · jdx",
            ),
            DocSource(
                "docs/guide/javap-alternative.md",
                "docs/javap-alternative/",
                navTitle = "javap alternative",
            ),
            DocSource(
                "docs/guide/jd-gui-alternative.md",
                "docs/jd-gui-alternative/",
                navTitle = "JD-GUI alternative",
                headTitle = "JD-GUI alternative — command line Java decompiler · jdx",
            ),
            DocSource("docs/guide/navigating-code.md", "docs/navigating-code/", navTitle = "Usages, hierarchy & calls"),
            DocSource("docs/guide/api-diff.md", "docs/api-diff/", navTitle = "API diff for upgrades"),
            DocSource(
                "docs/guide/mappings.md",
                "docs/mappings/",
                navTitle = "Mapping files",
                headTitle = "Look up names in Tiny and ProGuard mapping files · jdx",
            ),
            DocSource(
                "docs/guide/minecraft-mods.md",
                "docs/minecraft-mods/",
                navTitle = "Minecraft mods",
                headTitle = "Inspect Minecraft mod jar from the terminal · jdx",
            ),
            DocSource(
                "docs/guide/minecraft-modpack.md",
                "docs/minecraft-modpack/",
                navTitle = "Which mod in a modpack",
                headTitle = "Find which mod causes it in a Minecraft modpack · jdx",
            ),
            DocSource(
                "docs/guide/minecraft-translation-keys.md",
                "docs/minecraft-translation-keys/",
                navTitle = "Items & translation keys",
                headTitle = "Find which Minecraft mod adds an item or key · jdx",
            ),
            DocSource(
                "docs/guide/minecraft-mixin-targets.md",
                "docs/minecraft-mixin-targets/",
                navTitle = "Find a mixin target",
                headTitle = "Find a Mixin target in Minecraft from the terminal · jdx",
            ),
            DocSource(
                "docs/guide/minecraft-version-diff.md",
                "docs/minecraft-version-diff/",
                navTitle = "Minecraft version diff",
                headTitle = "See what changed between two Minecraft or mod versions · jdx",
            ),
            DocSource("docs/guide/output.md", "docs/output/", navTitle = "Output, JSON & exit codes"),
            DocSource(
                "docs/guide/java-mcp-server.md",
                "docs/java-mcp-server/",
                navTitle = "Java MCP server",
            ),
            DocSource("docs/guide/serving.md", "docs/serving/", navTitle = "MCP, daemon, HTTP & batch"),
        ),
    )

    /** Reference is mostly generated from the CLI itself; see [ReferencePages]. */
    val reference = Section(
        title = "Reference",
        anchor = "reference",
        summary = "Every command and flag, generated from the jdx binary itself on every build.",
        docs = listOf(
            DocSource(
                "docs/COMMANDS.md",
                "docs/reference/",
                navTitle = "Command catalogue",
                headTitle = "jdx command reference — members, bodies and usages",
                description = "Every jdx command with its IDE equivalent, generated from the binary. A CLI and MCP server that reads members, bodies and usages from Java and Kotlin jars.",
            ),
        ),
    )

    val advanced = Section(
        title = "Advanced",
        anchor = "advanced",
        summary = "The full design specification, the testing strategy, and how this agent-built project is run.",
        docs = listOf(
            DocSource(
                "docs/PROPOSAL.md",
                "docs/design/",
                navTitle = "Design specification",
                description = "The full jdx design: symbol grammar, command surface, output design, index, decompilation, Kotlin support, serving, security.",
                lintCommands = false, // the spec also describes deferred, unshipped surface
            ),
            DocSource(
                "docs/TESTING.md",
                "docs/testing/",
                navTitle = "Testing strategy",
                description = "How jdx is tested: TDD core, javap-differential, property-based, metamorphic, fault-injection and corpus soak tests, mutation gates.",
                lintCommands = false,
            ),
            DocSource("docs/guide/built-by-agents.md", "docs/built-by-agents/", navTitle = "Built by agents"),
            DocSource(
                "AGENTS.md",
                "docs/agents-md/",
                navTitle = "AGENTS.md",
                description = "The rules every contributor — human or AI agent — follows in the jdx repository: principles, locked decisions, exit codes, build and test gates.",
                lintCommands = false,
            ),
            DocSource(
                "CONTRIBUTING.md",
                "docs/contributing/",
                navTitle = "Contributing",
                description = "How to contribute to jdx: conventions, code style, the command checklist, testing and documentation discipline.",
                lintCommands = false,
            ),
        ),
    )

    val sections: List<Section> = listOf(gettingStarted, guides, reference, advanced)

    /** Product pages backed by Markdown (the rest of the product pages are generated). */
    val faq = DocSource(
        "docs/FAQ.md",
        "faq/",
        description = "Answers about jdx: what it is, how it differs from javap and grep, safety, supported agents, Kotlin, performance and licensing.",
    )

    val allDocSources: List<DocSource> = sections.flatMap { it.docs } + faq

    /**
     * Markdown deliberately NOT on the site, with the reason. Module notes are contributor
     * internals; the README is quoted section-by-section by the landing page instead.
     */
    val excludedMarkdown: Map<Regex, String> = mapOf(
        Regex("README\\.md") to "quoted by the landing page (LandingPage) section by section",
        Regex("CHANGELOG\\.md") to "in-repo unreleased notes; the site changelog is generated from GitHub releases",
        Regex("docs/blog/[^/]+\\.md") to "blog posts, published at /blog/<slug>/ by BlogPages; not part of the docs hierarchy",
        Regex("[a-z]+/AGENTS\\.md") to "per-module contributor notes, linked from the repository",
        Regex("\\.github/.*") to "GitHub metadata",
        Regex("site/.*") to "the site generator's own notes",
        Regex("testfixtures/.*") to "test fixtures",
    )
}

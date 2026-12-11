package dev.jdx.index.service

import dev.jdx.core.model.AnnotationWhere
import dev.jdx.index.service.JdxService.RootsSpec
import dev.jdx.index.service.JdxService.ServiceOutcome
import dev.jdx.index.service.JdxService.UsageKindFilter
import dev.jdx.index.service.JdxService.UsageOptions
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.nio.file.Files
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test

/**
 * Behaviour of `usages` against a crafted corpus (T-030, tier 2): ASM-built
 * classes whose every edge is placed by hand ([buildUsagesCaseJar]), so the
 * expected hit sets are exact.
 *
 * Rendering itself is pinned by `UsagesGoldenTest` in the render package;
 * here the assertions are structural — resolution, kind filtering, overload
 * narrowing, artifact filters, truncation, exit codes, determinism and
 * text⊆JSON.
 */
@Tag("tier2")
class UsagesServiceTest {

    private val tempDir: java.nio.file.Path = Files.createTempDirectory("usages-service-test")

    private fun caseRoots(): RootsSpec =
        RootsSpec(jarSpecs = listOf(buildUsagesCaseJar(tempDir).toString()), includeJdk = false)

    private fun textOf(outcome: ServiceOutcome): String = outcome.renderText(false)

    private fun usageListOf(outcome: ServiceOutcome): dev.jdx.core.render.UsageListing =
        (outcome as? ServiceOutcome.UsageList)?.listing
            ?: error("expected UsageList, got $outcome")

    // -- type queries ---------------------------------------------------------

    @Test
    fun `type query lists every edge kind grouped by artifact`() {
        val outcome = JdxService.usages("u.Lib", caseRoots())
        outcome.exitCode shouldBe 0
        val text = textOf(outcome)
        text.lines().first() shouldBe "usages of 'u.Lib'"
        // u.App#run contributes call + read + write + ref (NEW/CHECKCAST deduped);
        // u.Other#work contributes the second overload's call. Type queries name
        // the touched member per row; pure type edges name the bare owner.
        text shouldContain "usages-case.jar (5)"
        text shouldContain "  call u.App#run() -> #greet(java.lang.String)"
        text shouldContain "  read u.App#run() -> #count"
        text shouldContain "  write u.App#run() -> #count"
        text shouldContain "  ref u.App#run() -> u.Lib"
        text shouldContain "  call u.Other#work() -> #greet(java.lang.String, int)"
    }

    @Test
    fun `member query without params matches every overload`() {
        val outcome = JdxService.usages("u.Lib#greet", caseRoots())
        outcome.exitCode shouldBe 0
        val listing = usageListOf(outcome)
        listing.hits.map { it.fromRef }.sorted() shouldBe listOf("u.App#run()", "u.Other#work()")
    }

    @Test
    fun `parameterised ref narrows to one overload`() {
        val outcome = JdxService.usages("u.Lib#greet(java.lang.String,int)", caseRoots())
        outcome.exitCode shouldBe 0
        val listing = usageListOf(outcome)
        listing.hits.map { it.fromRef } shouldBe listOf("u.Other#work()")
    }

    @Test
    fun `field query finds reads and writes`() {
        val outcome = JdxService.usages("u.Lib#count", caseRoots())
        outcome.exitCode shouldBe 0
        val listing = usageListOf(outcome)
        listing.hits.map { it.kind + " " + it.fromRef }.sorted() shouldBe listOf(
            "read u.App#run()",
            "write u.App#run()",
        )
    }

    // -- kind filtering --------------------------------------------------------

    @Test
    fun `kind call hides field and type edges`() {
        val outcome = JdxService.usages("u.Lib", caseRoots(), UsageOptions(kind = UsageKindFilter.CALL))
        outcome.exitCode shouldBe 0
        val text = textOf(outcome)
        text shouldContain "  call u.App#run() -> #greet(java.lang.String)"
        text shouldContain "  call u.Other#work() -> #greet(java.lang.String, int)"
        text shouldNotContain "read u.App"
        text shouldNotContain "write u.App"
        text shouldNotContain "ref u.App"
    }

    @Test
    fun `kind ref finds only type mentions`() {
        val outcome = JdxService.usages("u.Lib", caseRoots(), UsageOptions(kind = UsageKindFilter.REF))
        outcome.exitCode shouldBe 0
        usageListOf(outcome).hits.map { it.fromRef } shouldBe listOf("u.App#run()")
    }

    @Test
    fun `impl and override still name hierarchy`() {
        val impl = JdxService.usages("u.Lib", caseRoots(), UsageOptions(kind = UsageKindFilter.IMPL))
        impl.exitCode shouldBe 3
        textOf(impl) shouldContain "jdx hierarchy"
        val override = JdxService.usages("u.Lib", caseRoots(), UsageOptions(kind = UsageKindFilter.OVERRIDE))
        override.exitCode shouldBe 3
        textOf(override) shouldContain "jdx hierarchy"
    }

    @Test
    fun `kind new shows constructor call sites`() {
        val outcome = JdxService.usages("u.Widget", caseRoots(), UsageOptions(kind = UsageKindFilter.NEW))
        outcome.exitCode shouldBe 0
        val listing = usageListOf(outcome)
        listing.hits.map { it.kind + " " + it.fromRef } shouldBe listOf("new u.Factory#create()")
        textOf(outcome) shouldContain "new u.Factory#create() -> #<init>()"
    }

    @Test
    fun `kind new on a non-constructor member is empty`() {
        val outcome = JdxService.usages("u.Lib#greet", caseRoots(), UsageOptions(kind = UsageKindFilter.NEW))
        outcome.exitCode shouldBe 1
        textOf(outcome) shouldContain "no usages"
    }

    @Test
    fun `kind throw shows throws declarations`() {
        val outcome = JdxService.usages("u.Boom", caseRoots(), UsageOptions(kind = UsageKindFilter.THROW))
        outcome.exitCode shouldBe 0
        val listing = usageListOf(outcome)
        listing.hits.map { it.kind + " " + it.fromRef } shouldBe listOf("throw u.App#risky()")
    }

    @Test
    fun `kind annotation shows annotated classes and members`() {
        val outcome = JdxService.usages("u.Mark", caseRoots(), UsageOptions(kind = UsageKindFilter.ANNOTATION))
        outcome.exitCode shouldBe 0
        val listing = usageListOf(outcome)
        listing.hits.map { it.kind + " " + it.fromRef }.sorted() shouldBe listOf(
            "annotation u.Boom",
            "annotation u.Factory",
            "annotation u.Other#work()",
        )
        // Issue #26: every annotation row carries the rendered @use so agents
        // see the values that matched without a follow-up. Bare @Mark on Boom
        // prints without inventing the level=0 default.
        listing.hits.single { it.fromRef == "u.Factory" }.annotation shouldBe "@u.Mark(level=1)"
        listing.hits.single { it.fromRef == "u.Other#work()" }.annotation shouldBe "@u.Mark(level=2)"
        listing.hits.single { it.fromRef == "u.Boom" }.annotation shouldBe "@u.Mark"
        textOf(outcome) shouldContain "@u.Mark(level=1)"
        outcome.toJson("usages") shouldContain "\"annotation\":\"@u.Mark(level=1)\""
    }

    @Test
    fun `where filters annotation element values`() {
        val level1 = JdxService.usages(
            "u.Mark",
            caseRoots(),
            UsageOptions(
                kind = UsageKindFilter.ANNOTATION,
                where = listOf(AnnotationWhere("level", "1")),
            ),
        )
        level1.exitCode shouldBe 0
        usageListOf(level1).hits.map { it.fromRef } shouldBe listOf("u.Factory")
        textOf(level1) shouldContain "@u.Mark(level=1)"
        textOf(level1) shouldNotContain "u.Other#work()"

        val level2 = JdxService.usages(
            "u.Mark",
            caseRoots(),
            UsageOptions(
                kind = UsageKindFilter.ANNOTATION,
                where = listOf(AnnotationWhere("level", "2")),
            ),
        )
        level2.exitCode shouldBe 0
        usageListOf(level2).hits.map { it.fromRef } shouldBe listOf("u.Other#work()")

        val miss = JdxService.usages(
            "u.Mark",
            caseRoots(),
            UsageOptions(
                kind = UsageKindFilter.ANNOTATION,
                where = listOf(AnnotationWhere("level", "99")),
            ),
        )
        miss.exitCode shouldBe 1
    }

    @Test
    fun `where without kind annotation is exit 3`() {
        val outcome = JdxService.usages(
            "u.Mark",
            caseRoots(),
            UsageOptions(where = listOf(AnnotationWhere("x", "1"))),
        )
        outcome.exitCode shouldBe 3
        textOf(outcome) shouldContain "--where requires --kind annotation"
    }

    @Test
    fun `annotation-use spelling peels type and where clauses`() {
        // Issue #26 shortcut: `@u.Mark(level=1)` ≡ `u.Mark --where level=1`.
        val peeled = JdxService.usages(
            "@u.Mark(level=1)",
            caseRoots(),
            UsageOptions(kind = UsageKindFilter.ANNOTATION),
        )
        peeled.exitCode shouldBe 0
        usageListOf(peeled).hits.map { it.fromRef } shouldBe listOf("u.Factory")
        textOf(peeled) shouldContain "@u.Mark(level=1)"

        val withoutAt = JdxService.usages(
            "u.Mark(level=2)",
            caseRoots(),
            UsageOptions(kind = UsageKindFilter.ANNOTATION),
        )
        withoutAt.exitCode shouldBe 0
        usageListOf(withoutAt).hits.map { it.fromRef } shouldBe listOf("u.Other#work()")

        // Inline clauses AND with explicit --where.
        val anded = JdxService.usages(
            "@u.Mark(level=1)",
            caseRoots(),
            UsageOptions(
                kind = UsageKindFilter.ANNOTATION,
                where = listOf(AnnotationWhere("level", "2")),
            ),
        )
        anded.exitCode shouldBe 1
    }

    @Test
    fun `annotation-use spelling without kind annotation is exit 3`() {
        val outcome = JdxService.usages(
            "@u.Mark(level=1)",
            caseRoots(),
        )
        outcome.exitCode shouldBe 3
        textOf(outcome) shouldContain "requires --kind annotation"
    }

    @Test
    fun `annotated command matches usages kind annotation`() {
        // Issue #26 dedicated command: same listing as usages --kind annotation.
        val viaUsages = JdxService.usages(
            "u.Mark",
            caseRoots(),
            UsageOptions(
                kind = UsageKindFilter.ANNOTATION,
                where = listOf(AnnotationWhere("level", "1")),
            ),
        )
        val viaAnnotated = JdxService.annotated(
            "u.Mark",
            caseRoots(),
            JdxService.AnnotatedOptions(where = listOf(AnnotationWhere("level", "1"))),
        )
        viaAnnotated.exitCode shouldBe 0
        viaAnnotated.renderText(false) shouldBe viaUsages.renderText(false)
        viaAnnotated.toJson("annotated") shouldContain "\"command\":\"annotated\""
        textOf(viaAnnotated) shouldContain "@u.Mark(level=1)"
        textOf(viaAnnotated) shouldContain "u.Factory"
        textOf(viaAnnotated) shouldNotContain "u.Other#work()"
    }

    @Test
    fun `annotated peels use spelling without kind flag`() {
        val outcome = JdxService.annotated("@u.Mark(level=1)", caseRoots())
        outcome.exitCode shouldBe 0
        textOf(outcome) shouldContain "u.Factory"
        textOf(outcome) shouldNotContain "u.Other#work()"
    }

    @Test
    fun `where nested path and array multiset filter annotation values`() {
        // Issue #26 richer modelling: dotted paths into nested @Inner(…) and
        // order-insensitive `{…}` array compare.
        val viaPath = JdxService.annotated(
            "u.Nest",
            caseRoots(),
            JdxService.AnnotatedOptions(where = listOf(AnnotationWhere("inner.level", "1"))),
        )
        viaPath.exitCode shouldBe 0
        usageListOf(viaPath).hits.map { it.fromRef } shouldBe listOf("u.Widget")
        textOf(viaPath) shouldContain "inner=@u.Mark(level=1)"

        val viaArray = JdxService.annotated(
            "u.Nest",
            caseRoots(),
            JdxService.AnnotatedOptions(where = listOf(AnnotationWhere("tags", "{b, a}"))),
        )
        viaArray.exitCode shouldBe 0
        usageListOf(viaArray).hits.map { it.fromRef } shouldBe listOf("u.Widget")

        val miss = JdxService.annotated(
            "u.Nest",
            caseRoots(),
            JdxService.AnnotatedOptions(where = listOf(AnnotationWhere("inner.level", "99"))),
        )
        miss.exitCode shouldBe 1
    }

    @Test
    fun `where merges annotation defaults for omitted elements`() {
        // Issue #26: bare @Mark on u.Boom omits level; AnnotationDefault 0
        // fills `--where level=0`. Explicit level=1/2 still win for others.
        val viaDefault = JdxService.annotated(
            "u.Mark",
            caseRoots(),
            JdxService.AnnotatedOptions(where = listOf(AnnotationWhere("level", "0"))),
        )
        viaDefault.exitCode shouldBe 0
        usageListOf(viaDefault).hits.map { it.fromRef } shouldBe listOf("u.Boom")
        textOf(viaDefault) shouldContain "@u.Mark"
        textOf(viaDefault) shouldNotContain "level="

        val level1 = JdxService.annotated(
            "u.Mark",
            caseRoots(),
            JdxService.AnnotatedOptions(where = listOf(AnnotationWhere("level", "1"))),
        )
        usageListOf(level1).hits.map { it.fromRef } shouldBe listOf("u.Factory")
        textOf(level1) shouldNotContain "u.Boom"
    }

    private fun enumRoots(): RootsSpec =
        RootsSpec(jarSpecs = listOf(buildEnumWhereJar(tempDir).toString()), includeJdk = false)

    @Test
    fun `where matches enum constants by simple name and Type dot CONSTANT`() {
        // Issue #211: stored `e.Bus$Priority.HIGHEST`; Java-source spellings match.
        for (spelling in listOf(
            "HIGHEST",
            "Priority.HIGHEST",
            "Bus.Priority.HIGHEST",
            "Bus\$Priority.HIGHEST",
            "e.Bus\$Priority.HIGHEST",
            "e.Bus.Priority.HIGHEST",
        )) {
            val outcome = JdxService.annotated(
                "e.Sub",
                enumRoots(),
                JdxService.AnnotatedOptions(where = listOf(AnnotationWhere("priority", spelling))),
            )
            outcome.exitCode shouldBe 0
            usageListOf(outcome).hits.map { it.fromRef } shouldBe listOf("e.Handlers#onHigh()")
        }
        // Use spelling peels to the same clause.
        val peeled = JdxService.annotated("e.Sub(priority=LOWEST)", enumRoots())
        peeled.exitCode shouldBe 0
        usageListOf(peeled).hits.map { it.fromRef } shouldBe listOf("e.Handlers#onLow()")
        // A partial segment is not a suffix match.
        JdxService.annotated(
            "e.Sub",
            enumRoots(),
            JdxService.AnnotatedOptions(where = listOf(AnnotationWhere("priority", "EST"))),
        ).exitCode shouldBe 1
    }

    @Test
    fun `where that drops every use says the annotation was found`() {
        // Issue #211: not "no usages" when the annotation is used but filtered out.
        val outcome = JdxService.annotated(
            "e.Sub",
            enumRoots(),
            JdxService.AnnotatedOptions(where = listOf(AnnotationWhere("priority", "NORMAL"))),
        )
        outcome.exitCode shouldBe 1
        val text = textOf(outcome)
        text shouldContain "2 annotated elements carry '@e.Sub' but none match --where priority=NORMAL"
        text shouldNotContain "no usages of"
        outcome.toJson("annotated") shouldContain "none match --where priority=NORMAL"

        val one = JdxService.annotated(
            "e.Sub",
            enumRoots(),
            JdxService.AnnotatedOptions(
                inArtifact = "enum-where.jar",
                where = listOf(AnnotationWhere("priority", "HIGHEST"), AnnotationWhere("other", "1")),
            ),
        )
        one.exitCode shouldBe 1
        textOf(one) shouldContain
            "2 annotated elements carry '@e.Sub' but none match --where priority=HIGHEST --where other=1"

        // Truly unused annotation keeps the old message.
        val unused = JdxService.usages(
            "e.Bus\$Priority",
            enumRoots(),
            UsageOptions(kind = UsageKindFilter.ANNOTATION, where = listOf(AnnotationWhere("x", "1"))),
        )
        unused.exitCode shouldBe 1
        textOf(unused) shouldContain "no usages of"
    }

    @Test
    fun `annotated forRemoval recipe expands Deprecated predicate`() {
        // Recipe expands before resolve. JDK must be on the classpath so
        // java.lang.Deprecated resolves; --in keeps the fixture jar so JDK's
        // own forRemoval APIs do not flood the default limit.
        val jar = dev.jdx.testsupport.fixtures.FixtureJars.binaryJar()
        val roots = RootsSpec(
            jarSpecs = listOf(jar.absolutePath),
            includeJdk = true,
        )
        val opts = JdxService.AnnotatedOptions(inArtifact = jar.name)
        val viaRecipe = JdxService.annotated("forRemoval", roots, opts)
        val viaWhere = JdxService.annotated(
            "java.lang.Deprecated",
            roots,
            opts.copy(where = listOf(AnnotationWhere("forRemoval", "true"))),
        )
        viaRecipe.exitCode shouldBe 0
        viaRecipe.renderText(false) shouldBe viaWhere.renderText(false)
        textOf(viaRecipe) shouldContain "dev.jdx.fixtures.VarargsAndModifiers#oldApi()"
        textOf(viaRecipe) shouldContain "forRemoval=true"
    }

    @Test
    fun `all includes the metadata rows`() {
        val thrown = JdxService.usages("u.Boom", caseRoots())
        thrown.exitCode shouldBe 0
        textOf(thrown) shouldContain "throw u.App#risky()"
        val annotated = JdxService.usages("u.Mark", caseRoots())
        annotated.exitCode shouldBe 0
        textOf(annotated) shouldContain "annotation u.Factory"
        textOf(annotated) shouldContain "annotation u.Other#work()"
    }

    @Test
    fun `metadata kinds on a member ref are empty`() {
        val thrown = JdxService.usages("u.App#risky", caseRoots(), UsageOptions(kind = UsageKindFilter.THROW))
        thrown.exitCode shouldBe 1
        val annotated = JdxService.usages("u.Other#work", caseRoots(), UsageOptions(kind = UsageKindFilter.ANNOTATION))
        annotated.exitCode shouldBe 1
    }

    @Test
    fun `negative context is rejected`() {
        val outcome = JdxService.usages("u.Lib", caseRoots(), UsageOptions(contextLines = -1))
        outcome.exitCode shouldBe 3
        textOf(outcome) shouldContain "--context must be >= 0"
    }

    @Test
    fun `bytecode rows carry SourceFile colon LineNumberTable when present`() {
        val jar = buildLinedUsagesJar(tempDir)
        val roots = RootsSpec(jarSpecs = listOf(jar.toString()), includeJdk = false)
        val outcome = JdxService.usages("lined.Lib#greet", roots)
        outcome.exitCode shouldBe 0
        val listing = usageListOf(outcome)
        listing.hits.size shouldBe 1
        val hit = listing.hits.single()
        hit.fromRef shouldBe "lined.App#run()"
        hit.file shouldBe "App.java"
        hit.line shouldBe 5
        textOf(outcome) shouldContain "  call lined.App#run()  App.java:5"
        val json = outcome.toJson("usages")
        json shouldContain "\"file\":\"App.java\""
        json shouldContain "\"line\":5"
    }

    @Test
    fun `context slices paired sources around the call site line`() {
        val jar = buildLinedUsagesJar(tempDir)
        val roots = RootsSpec(jarSpecs = listOf(jar.toString()), includeJdk = false)
        val outcome = JdxService.usages("lined.Lib#greet", roots, UsageOptions(contextLines = 1))
        outcome.exitCode shouldBe 0
        val hit = usageListOf(outcome).hits.single()
        hit.snippet shouldNotBe null
        val snippet = hit.snippet!!
        snippet.file shouldBe "lined/App.java"
        snippet.startLine shouldBe 4
        snippet.endLine shouldBe 6
        snippet.lines shouldBe listOf(
            "        Lib lib = null;",
            "        lib.greet(\"hi\");",
            "    }",
        )
        val text = textOf(outcome)
        text shouldContain "  call lined.App#run()  App.java:5"
        text shouldContain "    lined/App.java:4-6"
        text shouldContain "        lib.greet(\"hi\");"
        val json = outcome.toJson("usages")
        json shouldContain "\"snippet\":"
        json shouldContain "lib.greet(\\\"hi\\\");"
    }

    @Test
    fun `context without paired sources degrades to location only`() {
        // Unlined case jar has no sibling -sources.jar and no LineNumberTable.
        val outcome = JdxService.usages("u.Lib#greet", caseRoots(), UsageOptions(contextLines = 2))
        outcome.exitCode shouldBe 0
        usageListOf(outcome).hits.forEach { it.snippet shouldBe null }
        outcome.toJson("usages") shouldNotContain "\"snippet\":"
    }

    @Test
    fun `context window always covers the call site line when sourced`() {
        val jar = buildLinedUsagesJar(tempDir)
        val roots = RootsSpec(jarSpecs = listOf(jar.toString()), includeJdk = false)
        for (n in listOf(0, 1, 2, 5)) {
            val listing = usageListOf(
                JdxService.usages("lined.Lib#greet", roots, UsageOptions(contextLines = n)),
            )
            val hit = listing.hits.single()
            if (n == 0) {
                hit.snippet shouldBe null
            } else {
                val snippet = hit.snippet!!
                val line = hit.line!!
                (snippet.startLine..snippet.endLine).contains(line) shouldBe true
                snippet.lines.size shouldBe (snippet.endLine - snippet.startLine + 1)
            }
        }
    }

    // -- artifact filters and truncation ----------------------------------------

    @Test
    fun `in and exclude filter by artifact label`() {
        val roots = caseRoots()
        val included = JdxService.usages("u.Lib", roots, UsageOptions(inArtifact = "usages-case.jar"))
        included.exitCode shouldBe 0
        val missed = JdxService.usages("u.Lib", roots, UsageOptions(inArtifact = "no-such*.jar"))
        missed.exitCode shouldBe 1
        val excluded = JdxService.usages("u.Lib", roots, UsageOptions(exclude = "usages-case*"))
        excluded.exitCode shouldBe 1
    }

    @Test
    fun `exclude that drops every row says the rows sit in excluded artifacts`() {
        // Issue #326: the target resolved; --exclude emptied the answer.
        val roots = caseRoots()
        val thrown = JdxService.usages(
            "u.Boom",
            roots,
            UsageOptions(kind = UsageKindFilter.THROW, exclude = "usages-case*"),
        )
        thrown.exitCode shouldBe 1
        val text = textOf(thrown)
        text shouldContain "no usages of 'u.Boom' outside excluded artifacts: 1 row in --exclude 'usages-case*'"
        text shouldContain "usages-case.jar"
        text shouldContain "--kind throw --sites lists athrow sites instead"
        text shouldNotContain "in the workspace"
        thrown.toJson("usages") shouldContain "outside excluded artifacts"

        val all = textOf(JdxService.usages("u.Lib", roots, UsageOptions(exclude = "usages-case*")))
        all shouldContain "outside excluded artifacts"
        all shouldNotContain "--sites"

        // An --exclude that matches nothing relevant keeps the plain message.
        val none = textOf(
            JdxService.usages("u.Boom", roots, UsageOptions(kind = UsageKindFilter.THROW, exclude = "no-such*")),
        )
        none shouldNotContain "outside excluded artifacts"
    }

    @Test
    fun `limit truncates whole rows with a hint`() {
        val outcome = JdxService.usages("u.Lib", caseRoots(), UsageOptions(limit = 2))
        outcome.exitCode shouldBe 0
        val listing = usageListOf(outcome)
        listing.hits.size shouldBe 2
        textOf(outcome) shouldContain "2 of 5 usages shown (--limit 5 to see more)"
    }

    // -- resolution failures -----------------------------------------------------

    @Test
    fun `unknown type reports did-you-mean`() {
        val outcome = JdxService.usages("u.Libbb", caseRoots())
        outcome.exitCode shouldBe 1
        textOf(outcome) shouldContain "u.Lib"
    }

    @Test
    fun `short name with two providers is ambiguous`() {
        val outcome = JdxService.usages("Lib", caseRoots())
        outcome.exitCode shouldBe 2
        textOf(outcome) shouldContain "u.Lib"
        textOf(outcome) shouldContain "v.Lib"
    }

    @Test
    fun `unknown member reports member suggestions`() {
        val outcome = JdxService.usages("u.Lib#greett", caseRoots())
        outcome.exitCode shouldBe 1
        textOf(outcome) shouldContain "u.Lib#greet"
    }

    @Test
    fun `referenced nowhere is exit 1 naming the target`() {
        val outcome = JdxService.usages("u.App", caseRoots())
        outcome.exitCode shouldBe 1
        textOf(outcome) shouldContain "no usages of 'u.App'"
        ((outcome as JdxService.ServiceOutcome.Failure).error as dev.jdx.core.render.ErrorResult.NotFound).targetResolved shouldBe true
    }

    @Test
    fun `invalid ref and missing workspace fail fast`() {
        JdxService.usages("u.Lib#(", caseRoots()).exitCode shouldBe 3
        JdxService.usages("u.Lib", RootsSpec(emptyList(), includeJdk = false)).exitCode shouldBe 4
        JdxService.usages("u.Lib", caseRoots(), UsageOptions(limit = -1)).exitCode shouldBe 3
    }

    // -- laws ---------------------------------------------------------------------

    @Test
    fun `run twice is byte-identical in text and json`() {
        val roots = caseRoots()
        val first = JdxService.usages("u.Lib", roots)
        val second = JdxService.usages("u.Lib", roots)
        textOf(first) shouldBe textOf(second)
        first.toJson("usages") shouldBe second.toJson("usages")
    }

    @Test
    fun `every text row appears in json`() {
        val outcome = JdxService.usages("u.Lib", caseRoots())
        val json = outcome.toJson("usages")
        for (hit in usageListOf(outcome).hits) {
            json shouldContain hit.fromRef
            json shouldContain hit.artifact
            json shouldContain hit.kind
        }
    }

    @Test
    fun `jdk smoke test truncates a large hit set`() {
        val outcome = JdxService.usages(
            "java.util.ArrayList",
            RootsSpec(emptyList(), includeJdk = true),
            UsageOptions(limit = 5),
        )
        outcome.exitCode shouldBe 0
        val listing = usageListOf(outcome)
        listing.hits.size shouldBe 5
        textOf(outcome) shouldContain "5 of "
    }
}

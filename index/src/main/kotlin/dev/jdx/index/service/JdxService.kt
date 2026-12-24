package dev.jdx.index.service

import dev.jdx.core.diff.ApiDiffer
import dev.jdx.core.diff.ApiSurface
import dev.jdx.core.diff.ConsumerUses
import dev.jdx.core.diff.DiffScope
import dev.jdx.core.diff.FailOn
import dev.jdx.core.diff.SeverityFilter
import dev.jdx.core.diff.distinctSideLabels
import dev.jdx.core.mappings.MappingListing
import dev.jdx.core.model.AccessFlag
import dev.jdx.core.paths.JdxOs
import dev.jdx.core.paths.NativeImage
import dev.jdx.core.model.AnnotationInfo
import dev.jdx.core.model.AnnotationWhere
import dev.jdx.core.model.ClassInfo
import dev.jdx.core.model.FieldInfo
import dev.jdx.core.model.JvmDescriptor
import dev.jdx.core.model.JvmPrimitive
import dev.jdx.core.model.KotlinMethodView
import dev.jdx.core.model.MavenCoordinate
import dev.jdx.core.model.MemberSymbolRef
import dev.jdx.core.model.MethodInfo
import dev.jdx.core.model.ModuleSymbolRef
import dev.jdx.core.model.Origin
import dev.jdx.core.model.PackageSymbolRef
import dev.jdx.core.model.Provenance
import dev.jdx.core.model.Reconstruction
import dev.jdx.core.model.ReferenceEdge
import dev.jdx.core.model.ReferenceKind
import dev.jdx.core.model.SymbolRef
import dev.jdx.core.model.TypeKind
import dev.jdx.core.model.TypeName
import dev.jdx.index.scala.ScalaDoc
import dev.jdx.index.scala.ScalaScanLookup
import dev.jdx.index.scala.ScalaScanMatch
import dev.jdx.index.scala.ScalaInheritance
import dev.jdx.index.scala.ScalaSiblings
import dev.jdx.index.scala.ScalaSourceResult
import dev.jdx.index.scala.ScalaSourceSpan
import dev.jdx.index.scala.ScalaSources
import dev.jdx.index.scala.ScalaTarget
import dev.jdx.index.scala.ScalaWellKnown
import dev.jdx.index.scala.ScalaViews
import dev.jdx.core.model.TypeSymbolRef
import dev.jdx.core.model.Visibility
import dev.jdx.core.model.kotlinViewKey
import dev.jdx.core.model.Warning
import dev.jdx.core.model.WarningCode
import dev.jdx.core.model.annotationElementDefaults
import dev.jdx.core.model.arrayTypeName
import dev.jdx.core.model.matchesWhere
import dev.jdx.core.model.peelAnnotationUseQuery
import dev.jdx.core.model.renderUse
import dev.jdx.core.model.resolveAnnotatedQuery
import dev.jdx.core.model.typeNameFromBinaryName
import dev.jdx.core.ref.SymbolRefParser
import dev.jdx.core.ref.SymbolRefParseResult
import dev.jdx.core.ref.SymbolRefPrinter
import dev.jdx.core.render.buildFlowReport
import dev.jdx.index.flow.FlowAnalyzer
import dev.jdx.core.render.BodyBlock
import dev.jdx.core.render.CallDirection
import dev.jdx.core.render.CallListing
import dev.jdx.core.render.CallNode
import dev.jdx.core.render.ClassCard
import dev.jdx.core.render.DEFAULT_BODY_MAX_LINES
import dev.jdx.core.render.DEFAULT_CALLS_DEPTH
import dev.jdx.core.render.DEFAULT_CALLS_LIMIT
import dev.jdx.core.render.DEFAULT_DIFF_LIMIT
import dev.jdx.core.render.DEFAULT_DOC_MAX_LINES
import dev.jdx.core.render.DEFAULT_HIERARCHY_LIMIT
import dev.jdx.core.render.DEFAULT_SIGNATURE_LIMIT
import dev.jdx.core.render.DEFAULT_SOURCE_MAX_LINES
import dev.jdx.core.render.DocBlock
import dev.jdx.core.render.DocSubject
import dev.jdx.core.render.DiffReport
import dev.jdx.core.render.MemberKind
import dev.jdx.core.render.SignatureBlock
import dev.jdx.core.render.SignatureEntry
import dev.jdx.core.render.SourceBlock
import dev.jdx.core.render.buildBodyBlock
import dev.jdx.core.render.buildCallListing
import dev.jdx.core.render.buildDiffReport
import dev.jdx.core.render.buildDocBlock
import dev.jdx.core.render.buildSignatureBlock
import dev.jdx.core.render.buildSourceBlock
import dev.jdx.core.render.renderJavadoc
import dev.jdx.core.render.sliceSourceLines
import dev.jdx.core.render.DEFAULT_MEMBER_LIMIT
import dev.jdx.core.render.DEFAULT_SAMPLES_LIMIT
import dev.jdx.core.render.MAX_SAMPLE_SNIPPET_LINES
import dev.jdx.core.render.DEFAULT_SEARCH_LIMIT
import dev.jdx.core.render.DEFAULT_TREE_DEPTH
import dev.jdx.core.render.DEFAULT_LITERALS_LIMIT
import dev.jdx.core.render.DEFAULT_MANIFEST_LIMIT
import dev.jdx.core.render.DEFAULT_MODULES_LIMIT
import dev.jdx.core.render.DEFAULT_RESOURCE_MAX_LINES
import dev.jdx.core.render.DEFAULT_RESOURCES_LIMIT
import dev.jdx.core.render.DEFAULT_SERVICES_LIMIT
import dev.jdx.core.render.DEFAULT_USAGES_LIMIT
import dev.jdx.core.render.ErrorResult
import dev.jdx.core.render.HierarchyListing
import dev.jdx.core.render.LambdaEntry
import dev.jdx.core.render.LiteralHit
import dev.jdx.core.render.LiteralListing
import dev.jdx.core.render.ManifestHit
import dev.jdx.core.render.ManifestListing
import dev.jdx.core.render.ModuleHit
import dev.jdx.core.render.ModuleListing
import dev.jdx.core.render.ModulePackageTarget
import dev.jdx.core.render.ModuleProvide
import dev.jdx.core.render.ModuleRequire
import dev.jdx.core.render.ResourceContent
import dev.jdx.core.render.ResourceHit
import dev.jdx.core.render.CheckedMetadata
import dev.jdx.core.render.MetadataFinding
import dev.jdx.core.render.ResourceCheckReport
import dev.jdx.core.render.ResourceListing
import dev.jdx.core.render.ServiceHit
import dev.jdx.core.render.ServiceListing
import dev.jdx.core.render.buildBinaryResourceContent
import dev.jdx.core.render.buildManifestListing
import dev.jdx.core.render.buildModuleListing
import dev.jdx.core.render.buildResourceContent
import dev.jdx.core.render.buildResourceCheckReport
import dev.jdx.core.render.buildResourceListing
import dev.jdx.core.render.buildServiceListing
import dev.jdx.core.render.splitResourceLines
import dev.jdx.index.artifact.ManifestEntries
import dev.jdx.index.artifact.ResourceEntries
import dev.jdx.index.asm.ModuleInfoReader
import dev.jdx.core.render.LsListing
import dev.jdx.core.render.LsTypeEntry
import dev.jdx.core.render.MemberListing
import dev.jdx.core.render.MemberListingOptions
import dev.jdx.core.render.MemberSort
import dev.jdx.core.render.OBJECT_BINARY_NAME
import dev.jdx.core.render.PackageEntry
import dev.jdx.core.render.SearchHit
import dev.jdx.core.render.SearchListing
import dev.jdx.core.render.methodRefString
import dev.jdx.core.render.SampleHit
import dev.jdx.core.render.SampleListing
import dev.jdx.core.render.SampleSnippet
import dev.jdx.core.render.SignatureLines
import dev.jdx.core.render.SubtypeEntry
import dev.jdx.core.render.SupertypeEntry
import dev.jdx.core.render.TreeListing
import dev.jdx.core.render.UsageHit
import dev.jdx.core.render.UsageListing
import dev.jdx.core.render.buildArtifactTree
import dev.jdx.core.render.buildHierarchyListing
import dev.jdx.core.render.buildLiteralListing
import dev.jdx.core.render.buildLsListing
import dev.jdx.core.render.buildSearchListing
import dev.jdx.core.render.buildSampleListing
import dev.jdx.core.render.buildTreeListing
import dev.jdx.core.render.buildUsageListing
import dev.jdx.core.render.sampleOrderKey
import dev.jdx.core.render.buildClassCard
import dev.jdx.core.render.buildMemberListing
import dev.jdx.core.render.countNodes
import dev.jdx.core.render.searchKindWord
import dev.jdx.core.resolve.MemberResolutionOptions
import dev.jdx.core.resolve.MemberResolver
import dev.jdx.core.resolve.ResolvedMembers
import dev.jdx.core.search.SymbolSearch
import dev.jdx.decompile.DecompileResult
import dev.jdx.decompile.DecompilerEngine
import dev.jdx.decompile.DecompilerId
import dev.jdx.decompile.JavapDecompiler
import dev.jdx.decompile.VineflowerDecompiler
import dev.jdx.decompile.VineflowerStubs
import dev.jdx.decompile.findJavapSection
import dev.jdx.decompile.splitJavapSections
import dev.jdx.index.artifact.ArtifactKind
import dev.jdx.index.artifact.ArtifactLoader
import dev.jdx.index.artifact.ArtifactReadException
import dev.jdx.index.artifact.ArtifactRoot
import dev.jdx.index.artifact.MultiRelease
import dev.jdx.index.artifact.NestedJars
import dev.jdx.index.artifact.ReleaseUsageException
import dev.jdx.index.artifact.ServiceEntries
import dev.jdx.index.asm.AsmClassReader
import dev.jdx.index.asm.ClassReadResult
import dev.jdx.index.cache.CacheService
import dev.jdx.index.diff.ApiSnapshotResult
import dev.jdx.index.diff.ArtifactSnapshots
import dev.jdx.index.diff.ConsumerFacts
import dev.jdx.index.diff.sortedDiffWarnings
import dev.jdx.index.kotlin.KotlinMembers
import dev.jdx.index.maven.MavenCoords
import dev.jdx.index.maven.MavenResolveFn
import dev.jdx.index.maven.MavenResolver
import dev.jdx.index.metadata.MetadataChecker
import dev.jdx.index.maven.productionMavenResolve
import dev.jdx.index.refs.ClassEdges
import dev.jdx.index.refs.ClassRow
import dev.jdx.index.refs.EdgeCache
import dev.jdx.index.refs.SupertypeCache
import dev.jdx.index.refs.LambdaExtractor
import dev.jdx.index.refs.LangJsonLiteralExtractor
import dev.jdx.index.refs.LiteralExtractor
import dev.jdx.index.refs.PropertiesLiteralExtractor
import dev.jdx.index.refs.ReferenceExtractor
import dev.jdx.index.workspace.LoomDiscovery
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile

/**
 * The behaviour behind `jdx show`, `jdx outline` and `jdx members` (T-011).
 *
 * This is the `JdxService` facade PROPOSAL.md §9.2 promises: every CLI/MCP/HTTP
 * adapter calls here, so the four front-ends cannot drift (D-004). There is no
 * persistent index yet (M2) — each query opens its roots, reads the classes it
 * needs with ASM (never loading them, D-017), resolves, renders and closes.
 *
 * Roots are classpath-ordered: `--jars` values in CLI order, then the JDK
 * (`--no-jdk` drops it). The first root providing a class wins; further
 * providers become a `DUPLICATE_FQN` warning, mirroring JVM shadowing.
 */
public object JdxService {

    /** Which roots a query reads: explicit jar/dir/glob specs plus the JDK unless dropped. */
    public data class RootsSpec(
        public val jarSpecs: List<String> = emptyList(),
        public val includeJdk: Boolean = true,
        /** Warnings contributed by root resolution itself (e.g. discovery fallback). */
        public val extraWarnings: List<Warning> = emptyList(),
        /**
         * Whether a `g:a:v/` ref prefix may hit the network (T-019). False by
         * default: without `--fetch` a prefix resolves from the local caches
         * only (D-006).
         */
        public val allowFetch: Boolean = false,
        /**
         * Resolves one `g:a:v` prefix text to jars. Defaults to the production
         * [MavenResolver][dev.jdx.index.maven.MavenResolver]; tests inject a
         * fake over fabricated repositories so no test touches the network.
         */
        public val mavenResolve: MavenResolveFn = ::productionMavenResolve,
        /**
         * Project source dirs (T-031): scanned textually by `usages` for
         * whole-word mentions (`ref` kind); other readers ignore them.
         */
        public val srcSpecs: List<String> = emptyList(),
        /**
         * Multi-release feature to select (`--release`). `null` keeps the
         * running JDK — the historical selection, including its warning text.
         * Below [dev.jdx.index.artifact.MultiRelease.MIN_SELECTABLE] is exit 3.
         */
        public val release: Int? = null,
    ) {
        public companion object {
            /** Converts a resolved workspace selection into the roots a query opens. */
            public fun fromResolved(
                resolved: dev.jdx.index.workspace.WorkspaceResolver.ResolvedRoots,
            ): RootsSpec = RootsSpec(
                jarSpecs = resolved.jarSpecs,
                includeJdk = resolved.includeJdk,
                extraWarnings = resolved.warnings,
                srcSpecs = resolved.srcSpecs,
            )
        }
    }

    /** `--kind` values for the members family (PROPOSAL.md §7.1). */
    public enum class KindFilter(public val flag: String) {
        ALL("all"),
        METHOD("method"),
        FIELD("field"),
        CTOR("ctor"),
        PROPERTY("property"),
    }

    /**
     * `--view` values for the members family (PROPOSAL.md §12.1, T-037):
     * the Kotlin declaration view by default, the raw JVM projection on
     * demand (calling Kotlin from Java, reading a stack trace).
     */
    public enum class MemberView(public val flag: String) {
        KOTLIN("kotlin"),
        JVM("jvm"),
    }

    /**
     * Filters applied to the resolved member set before rendering. `access = null`
     * means the proposal default (`public` + `protected`); `--access all` passes
     * the full set explicitly. `staticOnly = null` means both.
     * [fromRef] is the raw `--from` reference text, resolved against the same
     * workspace as the query itself.
     */
    public data class MemberFilters(
        public val kind: KindFilter = KindFilter.ALL,
        public val access: Set<Visibility>? = null,
        public val staticOnly: Boolean? = null,
        public val fromRef: String? = null,
        public val grep: Regex? = null,
        /**
         * Row order (T-062). Presentation only: filtering hides rows, sorting
         * orders the survivors. Kept here (rather than as a new `members()`
         * parameter) so the thin-adapter [MemberQuery][dev.jdx.cli.commands.MemberQuery]
         * arity stays stable across front-ends (D-004).
         */
        public val sort: MemberSort = MemberSort.KIND,
        /**
         * First javadoc sentence per row (`--with-doc`, T-072): looked up from
         * the declaring type's paired sources (direct, else inherited for
         * methods like `doc`); missing docs read as no suffix, never a failure.
         */
        public val withDoc: Boolean = false,
        /**
         * Kotlin declaration view by default; `JVM` forces the raw JVM
         * projection (`--view jvm`, T-037).
         */
        public val view: MemberView = MemberView.KOTLIN,
        /**
         * JDK release per row (`--since`, issue #27): each row whose member is a
         * public JDK API gains its release label from the running JDK's ct.sym;
         * other rows (library types) are unchanged.
         */
        public val since: Boolean = false,
    ) {
        public companion object {
            /** The §7.1 default: `public` + `protected` only. */
            public val DEFAULT_ACCESS: Set<Visibility> = setOf(Visibility.PUBLIC, Visibility.PROTECTED)
        }
    }

    /** One query's answer, carrying its own exit code and both renderings (D-007). */
    public sealed interface ServiceOutcome {
        /** The process exit code (D-015). */
        public val exitCode: Int

        /** Human-readable text; [color] is TTY-ness passed in by the adapter (D-028). */
        public fun renderText(color: Boolean = false): String

        /**
         * Minimal human-readable text for `--brief` (T-047). Defaults to the
         * full text; only outcomes with a minimal rendering override it.
         * `--json` is unaffected (text-only flag, D-059 precedent).
         */
        public fun renderBriefText(color: Boolean = false): String = renderText(color)

        /** The shared JSON envelope for [command]. */
        public fun toJson(command: String): String

        /** A member listing (`members`, `outline`) — exit 0. */
        public data class MemberList(public val listing: MemberListing) : ServiceOutcome {
            override val exitCode: Int = 0
            override fun renderText(color: Boolean): String = listing.renderText(color)
            override fun renderBriefText(color: Boolean): String = listing.renderBriefText(color)
            override fun toJson(command: String): String = listing.toJson(command)
        }

        /** A class card (`show`) — exit 0. */
        public data class Card(public val card: ClassCard) : ServiceOutcome {
            override val exitCode: Int = 0
            override fun renderText(color: Boolean): String = card.renderText(color)
            override fun toJson(command: String): String = card.toJson(command)
        }

        /** A symbol search (`search`, `resolve`) — exit 0. */
        public data class SearchList(public val listing: SearchListing) : ServiceOutcome {
            override val exitCode: Int = 0
            override fun renderText(color: Boolean): String = listing.renderText(color)
            override fun toJson(command: String): String = listing.toJson(command)
        }

        /** A package listing (`ls`) — exit 0. */
        public data class LsList(public val listing: LsListing) : ServiceOutcome {
            override val exitCode: Int = 0
            override fun renderText(color: Boolean): String = listing.renderText(color)
            override fun toJson(command: String): String = listing.toJson(command)
        }

        /** A package forest (`tree`) — exit 0. */
        public data class TreeList(public val listing: TreeListing) : ServiceOutcome {
            override val exitCode: Int = 0
            override fun renderText(color: Boolean): String = listing.renderText(color)
            override fun toJson(command: String): String = listing.toJson(command)
        }

        /** A find-usages listing (`usages`) — exit 0. */
        public data class UsageList(public val listing: UsageListing) : ServiceOutcome {
            override val exitCode: Int = 0
            override fun renderText(color: Boolean): String = listing.renderText(color)
            override fun toJson(command: String): String = listing.toJson(command)
        }

        /** A type-hierarchy listing (`hierarchy`, `implementors`) — exit 0. */
        public data class Hierarchy(public val listing: HierarchyListing) : ServiceOutcome {
            override val exitCode: Int = 0
            override fun renderText(color: Boolean): String = listing.renderText(color)
            override fun toJson(command: String): String = listing.toJson(command)
        }

        /** A call-hierarchy tree (`callers`, `calls`) — exit 0. */
        public data class CallGraph(public val listing: CallListing) : ServiceOutcome {
            override val exitCode: Int = 0
            override fun renderText(color: Boolean): String = listing.renderText(color)
            override fun toJson(command: String): String = listing.toJson(command)
        }

        /** Ranked usage examples (`samples`) — exit 0. */
        public data class SampleList(public val listing: SampleListing) : ServiceOutcome {
            override val exitCode: Int = 0
            override fun renderText(color: Boolean): String = listing.renderText(color)
            override fun toJson(command: String): String = listing.toJson(command)
        }

        /** String-constant search (`literals`) — exit 0. */
        public data class LiteralList(public val listing: LiteralListing) : ServiceOutcome {
            override val exitCode: Int = 0
            override fun renderText(color: Boolean): String = listing.renderText(color)
            override fun toJson(command: String): String = listing.toJson(command)
        }

        /** `META-INF/services` SPI listing (`services`) — exit 0. */
        public data class ServiceList(public val listing: ServiceListing) : ServiceOutcome {
            override val exitCode: Int = 0
            override fun renderText(color: Boolean): String = listing.renderText(color)
            override fun toJson(command: String): String = listing.toJson(command)
        }

        /** JPMS `module-info` listing (`modules`) — exit 0. */
        public data class ModuleList(public val listing: ModuleListing) : ServiceOutcome {
            override val exitCode: Int = 0
            override fun renderText(color: Boolean): String = listing.renderText(color)
            override fun toJson(command: String): String = listing.toJson(command)
        }

        /** `META-INF/MANIFEST.MF` main attributes (`manifest`) — exit 0. */
        public data class ManifestList(public val listing: ManifestListing) : ServiceOutcome {
            override val exitCode: Int = 0
            override fun renderText(color: Boolean): String = listing.renderText(color)
            override fun toJson(command: String): String = listing.toJson(command)
        }

        /** Non-class resource paths (`resources`) — exit 0. */
        public data class ResourceList(public val listing: ResourceListing) : ServiceOutcome {
            override val exitCode: Int = 0
            override fun renderText(color: Boolean): String = listing.renderText(color)
            override fun toJson(command: String): String = listing.toJson(command)
        }

        /** One resource's text (or binary refusal) under `resources --cat` — exit 0. */
        public data class ResourceCat(public val content: ResourceContent) : ServiceOutcome {
            override val exitCode: Int = 0
            override fun renderText(color: Boolean): String = content.renderText(color)
            override fun toJson(command: String): String = content.toJson(command)
        }

        /** Metadata findings under `resources --check` (issue #179): findings are information — exit 0. */
        public data class ResourceCheck(public val report: ResourceCheckReport) : ServiceOutcome {
            override val exitCode: Int = 0
            override fun renderText(color: Boolean): String = report.renderText(color)
            override fun toJson(command: String): String = report.toJson(command)
        }

        /** A member body (`body`) — exit 0. */
        public data class Body(val block: BodyBlock) : ServiceOutcome {
            override val exitCode: Int = 0
            override fun renderText(color: Boolean): String = block.renderText(color)
            override fun toJson(command: String): String = block.toJson(command)
        }

        /** A source file or slice (`source`) — exit 0. */
        public data class Source(val block: SourceBlock) : ServiceOutcome {
            override val exitCode: Int = 0
            override fun renderText(color: Boolean): String = block.renderText(color)
            override fun toJson(command: String): String = block.toJson(command)
        }

        /** Member signature(s) (`signature`) — exit 0. */
        public data class SignatureList(val block: SignatureBlock) : ServiceOutcome {
            override val exitCode: Int = 0
            override fun renderText(color: Boolean): String = block.renderText(color)
            override fun toJson(command: String): String = block.toJson(command)
        }

        /** Dataflow-lite for one method (`flow`, issue #288) — exit 0. */
        public data class Flow(val report: dev.jdx.core.render.FlowReport) : ServiceOutcome {
            override val exitCode: Int = 0
            override fun renderText(color: Boolean): String = report.renderText(color)
            override fun toJson(command: String): String = report.toJson(command)
        }

        /** Rendered javadoc (`doc`) — exit 0. */
        public data class Doc(val block: DocBlock) : ServiceOutcome {
            override val exitCode: Int = 0
            override fun renderText(color: Boolean): String = block.renderText(color)
            override fun toJson(command: String): String = block.toJson(command)
        }

        /**
         * An API diff report (`diff`) — exit 0, or the gate's 1.
         *
         * The only outcome whose exit code is a *verdict* rather than a lookup
         * result: `--fail-on` is what turns "a difference was found" into a
         * process status (D-015). The verdict is in the envelope as
         * `result.gate` too, so a consumer that cannot see exit codes still
         * sees it.
         */
        public data class Diff(val report: DiffReport) : ServiceOutcome {
            override val exitCode: Int get() = report.exitCode
            override fun renderText(color: Boolean): String = report.renderText(color)
            override fun toJson(command: String): String = report.toJson(command)
        }

        /** A mapping-file name lookup (`mappings`, issue #227) — exit 0, or 1 when nothing matched. */
        public data class Mappings(public val listing: MappingListing) : ServiceOutcome {
            override val exitCode: Int = listing.exitCode
            override fun renderText(color: Boolean): String = listing.renderText()
            override fun toJson(command: String): String = listing.toJson(command)
        }

        /**
         * [inner] answered a ref translated through a mapping file (`--mappings`,
         * issue #264, part of #24): the answer is the jar's own, headed by one
         * `mapped:` provenance line; `--json` gains a top-level `mapping` object.
         */
        public data class Mapped(
            public val inner: ServiceOutcome,
            public val mapping: dev.jdx.core.mappings.RefMapping,
        ) : ServiceOutcome {
            override val exitCode: Int get() = inner.exitCode
            override fun renderText(color: Boolean): String = mapping.renderText() + "\n" + inner.renderText(color)
            override fun renderBriefText(color: Boolean): String =
                mapping.renderText() + "\n" + inner.renderBriefText(color)
            override fun toJson(command: String): String {
                val json = inner.toJson(command)
                return json.dropLast(1) + ",\"mapping\":" + mapping.toJson() + "}"
            }
        }

        /**
         * [inner] printed with its names rewritten into another namespace of a
         * mapping file (`--print-namespace`, issue #286): one `names:` provenance
         * line above the rewritten answer; `--json` gains a top-level `names`
         * object. [renamer] is null when the answer held no name the file lists,
         * and then the answer prints unchanged under the note.
         */
        public class Renamed(
            public val inner: ServiceOutcome,
            public val renamer: dev.jdx.core.mappings.NamespaceRenamer?,
            public val note: dev.jdx.core.mappings.NamesNote,
        ) : ServiceOutcome {
            override val exitCode: Int get() = inner.exitCode
            private fun rewrite(text: String): String = renamer?.rewriteText(text) ?: text
            override fun renderText(color: Boolean): String = note.renderText() + "\n" + rewrite(inner.renderText(color))
            override fun renderBriefText(color: Boolean): String =
                note.renderText() + "\n" + rewrite(inner.renderBriefText(color))
            override fun toJson(command: String): String {
                val json = inner.toJson(command)
                val renamed = renamer?.rewriteJson(json) ?: json
                return renamed.dropLast(1) + ",\"names\":" + note.toJson() + "}"
            }
        }

        /**
         * A JDK release-origin answer (`since`, issue #310): exit 0. Text and JSON are the
         * CLI's own `jdx since` rendering, so every adapter answers byte-identically.
         */
        public data class Since(public val found: dev.jdx.index.since.JdkSince.Outcome.Found) : ServiceOutcome {
            override val exitCode: Int = 0
            override fun renderText(color: Boolean): String = found.renderText()
            override fun toJson(command: String): String = found.toJson()
        }

        /** `since --history` (issue #27): a library symbol's version across listed jars. */
        public data class LibrarySince(public val found: dev.jdx.index.since.JarSince.Outcome.Found) : ServiceOutcome {
            override val exitCode: Int = 0
            override fun renderText(color: Boolean): String = found.renderText()
            override fun toJson(command: String): String = found.toJson()
        }

        /** A machine-legible failure — exit 1..6, never a guess, never a trace. */
        public data class Failure(public val error: ErrorResult) : ServiceOutcome {
            override val exitCode: Int = error.exitCode
            override fun renderText(color: Boolean): String = error.renderText()
            override fun toJson(command: String): String = error.toJson(command)
        }
    }

    /**
     * Answers `show <type>`: the class card. [rawRef] must be a type reference;
     * anything else is a usage error (exit 3).
     */
    public fun show(rawRef: String, roots: RootsSpec): ServiceOutcome =
        query(rawRef, roots, QueryMode.SHOW, MemberFilters(), DEFAULT_MEMBER_LIMIT)

    /**
     * Answers `members <type>`: the inherited member listing honouring [filters].
     * `--inherited` is the default; pass [declaredOnly] for `--declared`.
     */
    public fun members(
        rawRef: String,
        roots: RootsSpec,
        filters: MemberFilters = MemberFilters(),
        declaredOnly: Boolean = false,
        includeSynthetic: Boolean = false,
        maxMembers: Int = DEFAULT_MEMBER_LIMIT,
    ): ServiceOutcome =
        query(rawRef, roots, QueryMode.MEMBERS, filters, maxMembers, declaredOnly, includeSynthetic)

    /**
     * Answers `outline <type>`: the members declared on the type itself —
     * `members --declared` under a different command name.
     */
    public fun outline(
        rawRef: String,
        roots: RootsSpec,
        filters: MemberFilters = MemberFilters(),
        includeSynthetic: Boolean = false,
        maxMembers: Int = DEFAULT_MEMBER_LIMIT,
    ): ServiceOutcome =
        query(rawRef, roots, QueryMode.OUTLINE, filters, maxMembers, declaredOnly = true, includeSynthetic)

    /** Presentation options for `body` (PROPOSAL.md §7.1). */
    public data class BodyOptions(
        /** Surrounding source lines shown each side of the member (`--context N`). */
        public val contextLines: Int = 0,
        /** Prefix each shown line with its 1-based number (`--line-numbers`). */
        public val lineNumbers: Boolean = false,
        /** Maximum shown lines; the rest become a truncation footer (`--max-lines N`). */
        public val maxLines: Int = DEFAULT_BODY_MAX_LINES,
        /** Prepend the resolved bytecode signature header (`--with-signature`, T-024). */
        public val withSignature: Boolean = false,
        /**
         * Member doc beside the slice (`--with-doc`, T-072): rendered
         * plain-text lines from the paired sources (direct, else inherited
         * for methods like `doc`); missing docs read as no block, never a
         * failure. Works over forced engines too — docs come from sources,
         * the body from the engine.
         */
        public val withDoc: Boolean = false,
        /**
         * Forced decompiler (`--engine vineflower|javap`, T-026/T-027): sources
         * are skipped and the class is always reconstructed. `null` is the
         * ladder default — paired sources first, Vineflower when they are absent.
         */
        public val engine: DecompilerId? = null,
        /**
         * The reconstruction engine behind the Vineflower fallback. Defaults to
         * the production Vineflower decompiler; tests inject fakes or temp-dir
         * instances so no test writes to the real cache.
         */
        public val decompiler: DecompilerEngine = VineflowerDecompiler(),
        /**
         * The raw-opcode engine behind `--engine javap` (T-027). Defaults to
         * the production `javap` subprocess wrapper; tests inject fakes or
         * temp-dir instances so no test writes to the real cache.
         */
        public val javapDecompiler: DecompilerEngine = JavapDecompiler(),
        /**
         * Home directory the Kotlin sidecar is probed under (T-039).
         * Defaults to the real user home; tests point it at a temp home
         * with a staged compiler set so no test writes to the real cache.
         *
         * Resolution follows the ambient OS/environment unless
         * [kotlinSidecarOs]/[kotlinSidecarEnv] pin it (tests: `LINUX` with an
         * empty env resolves under the temp home on every host OS — ambient
         * `%LOCALAPPDATA%`/`~/Library` would otherwise ignore the temp home
         * and share the real machine's cache across parallel tests).
         */
        public val kotlinUserHome: Path? = null,
        public val kotlinSidecarOs: JdxOs? = null,
        public val kotlinSidecarEnv: Map<String, String>? = null,
        /**
         * How a `.kt` body is read (`--kotlin-mode`, issue #16). The default
         * never opens the lexer, so existing answers stay byte-identical.
         * `jdx source` and `jdx doc` ignore this and stay on PSI.
         */
        public val kotlinMode: dev.jdx.sources.KotlinMode = dev.jdx.sources.KotlinMode.PSI,
    )

    /**
     * Answers `body <member>`: the member's verbatim source slice (T-022),
     * reconstructed by Vineflower when no paired sources exist (T-026).
     *
     * Structure is bytecode-authoritative (D-009): the declaring type resolves
     * with the same machinery as [show], overload ambiguity is decided from
     * bytecode *before* sources are read or the decompiler runs, and only
     * then is the winning root's paired sources sliced via the T-021 seam —
     * or, without sources, its bytes decompiled through the T-026 seam.
     * `--engine vineflower` forces the reconstructed path.
     */
    public fun body(rawRef: String, roots: RootsSpec, options: BodyOptions = BodyOptions()): ServiceOutcome {
        if (options.contextLines < 0) {
            return failure(3, rawRef, "usage error: --context must be >= 0, got ${options.contextLines}")
        }
        if (options.maxLines < 0) {
            return failure(3, rawRef, "usage error: --max-lines must be >= 0, got ${options.maxLines}")
        }
        val parsed = SymbolRefParser.parse(rawRef)
        if (parsed is SymbolRefParseResult.Failure) {
            return failure(
                3,
                rawRef,
                "usage error: invalid reference '$rawRef': ${parsed.message} at column ${parsed.position}",
            )
        }
        val ref = (parsed as SymbolRefParseResult.Ok).ref
        if (ref is TypeSymbolRef) {
            return failure(
                3,
                rawRef,
                "usage error: body takes a member reference like 'com.example.Foo#bar()', " +
                    "got type '$rawRef' (whole types: jdx source, T-023)",
            )
        }
        if (ref is PackageSymbolRef || ref is ModuleSymbolRef) {
            return failure(3, rawRef, "usage error: body takes a member reference, got '$rawRef'")
        }
        val memberRef = ref as MemberSymbolRef
        if (roots.jarSpecs.isEmpty() && !roots.includeJdk && memberRef.coordinate == null) {
            return failure(
                4,
                rawRef,
                "no workspace: no --jars given, no workspace selected (-w <name>, " +
                    "JDX_WORKSPACE, jdx ws use) and --no-jdk set " +
                    "(pass --jars <path>, select a workspace, or drop --no-jdk)",
            )
        }
        // A `g:a:v/` prefix scopes the query to one artifact (T-019): its jar
        // reads first (shadowing order), and candidates match inside it only —
        // while supertypes still resolve from the full workspace behind it.
        var scopedRoots = roots
        var candidateScope: Set<String>? = null
        val coordinate = memberRef.coordinate
        if (coordinate != null) {
            val coordText = "${coordinate.group}:${coordinate.artifact}:${coordinate.version}"
            val outcome = try {
                roots.mavenResolve(coordText, roots.allowFetch)
            } catch (e: Exception) {
                return failure(
                    6,
                    rawRef,
                    "internal error: coordinate resolution failed: ${e.message ?: e.javaClass.simpleName}",
                )
            }
            val artifact = when (outcome) {
                is MavenResolver.Outcome.Resolved -> outcome.artifact
                is MavenResolver.Outcome.Unresolved ->
                    return failure(5, rawRef, "artifact read error: ${outcome.message}")
            }
            val binarySpec = artifact.binaryJar.toString()
            val scope = try {
                ArtifactLoader.open(artifact.binaryJar, release = roots.release).use { root -> root.classEntryPaths().map(::entryToBinary).toSet() }
            } catch (e: ArtifactReadException) {
                return failure(5, rawRef, e.message ?: "artifact read error")
            } catch (e: Exception) {
                return caught(rawRef, e)
            }
            scopedRoots = roots.copy(jarSpecs = listOf(binarySpec) + roots.jarSpecs)
            candidateScope = scope
        }
        return try {
            executeBody(memberRef, rawRef, scopedRoots, options, candidateScope)
        } catch (e: ArtifactReadException) {
            failure(5, rawRef, e.message ?: "artifact read error")
        } catch (e: Exception) {
            caught(rawRef, e)
        }
    }

    /** Presentation options for `source` (PROPOSAL.md §7.1). */
    public data class SourceOptions(
        /**
         * The `--lines A:B` window (1-based inclusive). Mutually exclusive
         * with [aroundRef]; `null` serves the context window around the
         * `--around` member, or the whole file when that is also null.
         */
        public val lines: Pair<Int, Int>? = null,
        /**
         * The raw `--around <member-ref>` text centering the slice. Parsed
         * here (a member of the queried type, short form allowed); `--context`
         * expands its range each side.
         */
        public val aroundRef: String? = null,
        /** Surrounding source lines shown each side of the `--around` member (`--context N`). */
        public val contextLines: Int = 0,
        /** Prefix each shown line with its 1-based number (`--line-numbers`). */
        public val lineNumbers: Boolean = false,
        /** Maximum shown lines; the rest become a truncation footer (`--max-lines N`). */
        public val maxLines: Int = DEFAULT_SOURCE_MAX_LINES,
        /**
         * Forced decompiler (`--engine vineflower|javap`, T-026/T-027): sources
         * are skipped and the class is always reconstructed. `null` is the
         * ladder default — paired sources first, Vineflower when they are absent.
         */
        public val engine: DecompilerId? = null,
        /**
         * The reconstruction engine behind the Vineflower fallback. Defaults to
         * the production Vineflower decompiler; tests inject fakes or temp-dir
         * instances so no test writes to the real cache.
         */
        public val decompiler: DecompilerEngine = VineflowerDecompiler(),
        /**
         * The raw-opcode engine behind `--engine javap` (T-027). Defaults to
         * the production `javap` subprocess wrapper; tests inject fakes or
         * temp-dir instances so no test writes to the real cache.
         */
        public val javapDecompiler: DecompilerEngine = JavapDecompiler(),
        /**
         * Home directory the Kotlin sidecar is probed under (T-039).
         * Defaults to the real user home; tests point it at a temp home
         * with a staged compiler set so no test writes to the real cache.
         *
         * Resolution follows the ambient OS/environment unless
         * [kotlinSidecarOs]/[kotlinSidecarEnv] pin it (tests: `LINUX` with an
         * empty env resolves under the temp home on every host OS — ambient
         * `%LOCALAPPDATA%`/`~/Library` would otherwise ignore the temp home
         * and share the real machine's cache across parallel tests).
         */
        public val kotlinUserHome: Path? = null,
        public val kotlinSidecarOs: JdxOs? = null,
        public val kotlinSidecarEnv: Map<String, String>? = null,
    )

    /**
     * Answers `source <type>`: the type's verbatim source file or slice
     * (T-023), reconstructed by Vineflower when no paired sources exist
     * (T-026).
     *
     * Structure is bytecode-authoritative (D-009): the type resolves with the
     * same machinery as [show] *before* sources are read, and only then is the
     * winning root's paired sources served — or, without sources, its bytes
     * decompiled through the T-026 seam. Whole files and `--lines` windows
     * are served verbatim without parsing; only `--around` parses (via the
     * T-021 seam) to locate the member. `--engine vineflower` forces the
     * reconstructed path.
     */
    public fun source(rawRef: String, roots: RootsSpec, options: SourceOptions = SourceOptions()): ServiceOutcome {
        if (options.contextLines < 0) {
            return failure(3, rawRef, "usage error: --context must be >= 0, got ${options.contextLines}")
        }
        if (options.maxLines < 0) {
            return failure(3, rawRef, "usage error: --max-lines must be >= 0, got ${options.maxLines}")
        }
        val window = options.lines
        if (window != null && (window.first < 1 || window.second < window.first)) {
            return failure(
                3,
                rawRef,
                "usage error: --lines must be A:B with 1 <= A <= B, got '${window.first}:${window.second}'",
            )
        }
        if (window != null && options.aroundRef != null) {
            return failure(3, rawRef, "usage error: --lines and --around are mutually exclusive")
        }
        if (window != null && options.contextLines != 0) {
            return failure(3, rawRef, "usage error: --context needs --around (a --lines window is exact)")
        }
        val around = options.aroundRef
        if (around != null) {
            when (val parsed = SymbolRefParser.parse(around)) {
                is SymbolRefParseResult.Failure ->
                    return failure(
                        3,
                        rawRef,
                        "usage error: invalid --around reference '$around': " +
                            "${parsed.message} at column ${parsed.position}",
                    )
                is SymbolRefParseResult.Ok -> {
                    if (parsed.ref !is MemberSymbolRef) {
                        return failure(3, rawRef, "usage error: --around takes a member reference, got '$around'")
                    }
                }
            }
        }
        val parsed = SymbolRefParser.parse(rawRef)
        if (parsed is SymbolRefParseResult.Failure) {
            return failure(
                3,
                rawRef,
                "usage error: invalid reference '$rawRef': ${parsed.message} at column ${parsed.position}",
            )
        }
        val ref = (parsed as SymbolRefParseResult.Ok).ref
        if (ref is MemberSymbolRef) {
            return failure(
                3,
                rawRef,
                "usage error: source takes a type reference like 'com.example.Foo', " +
                    "got member '$rawRef' (member bodies: jdx body; center on one: --around '$rawRef')",
            )
        }
        if (ref is PackageSymbolRef || ref is ModuleSymbolRef) {
            return failure(3, rawRef, "usage error: source takes a type, got '$rawRef'")
        }
        val typeRef = ref as TypeSymbolRef
        val typeName = typeRef.type as? TypeName.ClassType
            ?: return failure(3, rawRef, "usage error: source takes a class, got '$rawRef'")
        if (roots.jarSpecs.isEmpty() && !roots.includeJdk && typeRef.coordinate == null) {
            return failure(
                4,
                rawRef,
                "no workspace: no --jars given, no workspace selected (-w <name>, " +
                    "JDX_WORKSPACE, jdx ws use) and --no-jdk set " +
                    "(pass --jars <path>, select a workspace, or drop --no-jdk)",
            )
        }
        // A `g:a:v/` prefix scopes the query to one artifact (T-019): its jar
        // reads first (shadowing order), and candidates match inside it only —
        // while supertypes still resolve from the full workspace behind it.
        var scopedRoots = roots
        var candidateScope: Set<String>? = null
        val coordinate = typeRef.coordinate
        if (coordinate != null) {
            val coordText = "${coordinate.group}:${coordinate.artifact}:${coordinate.version}"
            val outcome = try {
                roots.mavenResolve(coordText, roots.allowFetch)
            } catch (e: Exception) {
                return failure(
                    6,
                    rawRef,
                    "internal error: coordinate resolution failed: ${e.message ?: e.javaClass.simpleName}",
                )
            }
            val artifact = when (outcome) {
                is MavenResolver.Outcome.Resolved -> outcome.artifact
                is MavenResolver.Outcome.Unresolved ->
                    return failure(5, rawRef, "artifact read error: ${outcome.message}")
            }
            val binarySpec = artifact.binaryJar.toString()
            val scope = try {
                ArtifactLoader.open(artifact.binaryJar, release = roots.release).use { root -> root.classEntryPaths().map(::entryToBinary).toSet() }
            } catch (e: ArtifactReadException) {
                return failure(5, rawRef, e.message ?: "artifact read error")
            } catch (e: Exception) {
                return caught(rawRef, e)
            }
            scopedRoots = roots.copy(jarSpecs = listOf(binarySpec) + roots.jarSpecs)
            candidateScope = scope
        }
        return try {
            executeSource(typeName, rawRef, scopedRoots, options, candidateScope)
        } catch (e: ArtifactReadException) {
            failure(5, rawRef, e.message ?: "artifact read error")
        } catch (e: Exception) {
            caught(rawRef, e)
        }
    }

    // -- query pipeline ---------------------------------------------------------

    /** Presentation options for `signature` (PROPOSAL.md §7.1). */
    public data class SignatureOptions(
        /** Show bridge/synthetic members (`--include-synthetic`); hidden by default. */
        public val includeSynthetic: Boolean = false,
        /** Maximum shown signature rows; the rest become a truncation footer (`--limit N`). */
        public val maxSignatures: Int = DEFAULT_SIGNATURE_LIMIT,
        /**
         * Kotlin declaration view by default; `JVM` forces the raw JVM
         * projection (`--view jvm`, T-037).
         */
        public val view: MemberView = MemberView.KOTLIN,
    )

    /**
     * Answers `signature <member>`: one signature line per matching overload (T-024).
     *
     * Structure is bytecode-authoritative (D-009): the declaring type resolves
     * with the same machinery as [show], members match by name/arity/
     * simple-name narrowing, and each renders through the T-010
     * [SignatureLines] with real parameter names, generics, throws and
     * defaults. No sources are read, so sources-less jars answer by design.
     * An under-specified name lists every overload (exit 0) — a signature can
     * show many, unlike a body.
     */
    public fun signature(
        rawRef: String,
        roots: RootsSpec,
        options: SignatureOptions = SignatureOptions(),
    ): ServiceOutcome {
        if (options.maxSignatures < 0) {
            return failure(3, rawRef, "usage error: --limit must be >= 0, got ${options.maxSignatures}")
        }
        val parsed = SymbolRefParser.parse(rawRef)
        if (parsed is SymbolRefParseResult.Failure) {
            return failure(
                3,
                rawRef,
                "usage error: invalid reference '$rawRef': ${parsed.message} at column ${parsed.position}",
            )
        }
        val ref = (parsed as SymbolRefParseResult.Ok).ref
        if (ref is TypeSymbolRef) {
            return failure(
                3,
                rawRef,
                "usage error: signature takes a member reference like 'com.example.Foo#bar()', " +
                    "got type '$rawRef' (whole types: jdx show, member lists: jdx members)",
            )
        }
        if (ref is PackageSymbolRef || ref is ModuleSymbolRef) {
            return failure(3, rawRef, "usage error: signature takes a member reference, got '$rawRef'")
        }
        val memberRef = ref as MemberSymbolRef
        if (roots.jarSpecs.isEmpty() && !roots.includeJdk && memberRef.coordinate == null) {
            return failure(
                4,
                rawRef,
                "no workspace: no --jars given, no workspace selected (-w <name>, " +
                    "JDX_WORKSPACE, jdx ws use) and --no-jdk set " +
                    "(pass --jars <path>, select a workspace, or drop --no-jdk)",
            )
        }
        // A `g:a:v/` prefix scopes the query to one artifact (T-019): its jar
        // reads first (shadowing order), and candidates match inside it only —
        // while supertypes still resolve from the full workspace behind it.
        var scopedRoots = roots
        var candidateScope: Set<String>? = null
        val coordinate = memberRef.coordinate
        if (coordinate != null) {
            val coordText = "${coordinate.group}:${coordinate.artifact}:${coordinate.version}"
            val outcome = try {
                roots.mavenResolve(coordText, roots.allowFetch)
            } catch (e: Exception) {
                return failure(
                    6,
                    rawRef,
                    "internal error: coordinate resolution failed: ${e.message ?: e.javaClass.simpleName}",
                )
            }
            val artifact = when (outcome) {
                is MavenResolver.Outcome.Resolved -> outcome.artifact
                is MavenResolver.Outcome.Unresolved ->
                    return failure(5, rawRef, "artifact read error: ${outcome.message}")
            }
            val binarySpec = artifact.binaryJar.toString()
            val scope = try {
                ArtifactLoader.open(artifact.binaryJar, release = roots.release).use { root -> root.classEntryPaths().map(::entryToBinary).toSet() }
            } catch (e: ArtifactReadException) {
                return failure(5, rawRef, e.message ?: "artifact read error")
            } catch (e: Exception) {
                return caught(rawRef, e)
            }
            scopedRoots = roots.copy(jarSpecs = listOf(binarySpec) + roots.jarSpecs)
            candidateScope = scope
        }
        return try {
            executeSignature(memberRef, rawRef, scopedRoots, options, candidateScope)
        } catch (e: ArtifactReadException) {
            failure(5, rawRef, e.message ?: "artifact read error")
        } catch (e: Exception) {
            caught(rawRef, e)
        }
    }

    /** Options for `flow` (issue #288): [limit] caps exit rows (whole rows, footer names `--limit`). */
    public data class FlowOptions(
        public val limit: Int = dev.jdx.core.render.DEFAULT_FLOW_LIMIT,
    )

    /**
     * Answers `flow <method>` (issue #288, slice of #28): dataflow-lite for one
     * method — declared `throws`, every `throw` site with the type that reaches
     * it, every value `return` with what can reach it, and the `try`/`catch`
     * regions. Bytecode only ([FlowAnalyzer] over ASM's `Analyzer`; nothing is
     * loaded, no sources, no decompiler). One method per answer: a name that
     * matches several overloads exits 2 with every candidate, like `body`.
     */
    public fun flow(rawRef: String, roots: RootsSpec, options: FlowOptions = FlowOptions()): ServiceOutcome {
        if (options.limit < 0) {
            return failure(3, rawRef, "usage error: --limit must be >= 0, got ${options.limit}")
        }
        val parsed = SymbolRefParser.parse(rawRef)
        if (parsed is SymbolRefParseResult.Failure) {
            return failure(
                3,
                rawRef,
                "usage error: invalid reference '$rawRef': ${parsed.message} at column ${parsed.position}",
            )
        }
        val memberRef = (parsed as SymbolRefParseResult.Ok).ref as? MemberSymbolRef
            ?: return failure(
                3,
                rawRef,
                "usage error: flow takes a method reference like 'com.example.Foo#bar(java.lang.String)', got '$rawRef'",
            )
        if (roots.jarSpecs.isEmpty() && !roots.includeJdk && memberRef.coordinate == null) {
            return failure(
                4,
                rawRef,
                "no workspace: no --jars given, no workspace selected (-w <name>, " +
                    "JDX_WORKSPACE, jdx ws use) and --no-jdk set " +
                    "(pass --jars <path>, select a workspace, or drop --no-jdk)",
            )
        }
        var scopedRoots = roots
        var candidateScope: Set<String>? = null
        val coordinate = memberRef.coordinate
        if (coordinate != null) {
            val coordText = "${coordinate.group}:${coordinate.artifact}:${coordinate.version}"
            val outcome = try {
                roots.mavenResolve(coordText, roots.allowFetch)
            } catch (e: Exception) {
                return failure(6, rawRef, "internal error: coordinate resolution failed: ${e.message ?: e.javaClass.simpleName}")
            }
            val artifact = when (outcome) {
                is MavenResolver.Outcome.Resolved -> outcome.artifact
                is MavenResolver.Outcome.Unresolved -> return failure(5, rawRef, "artifact read error: ${outcome.message}")
            }
            val scope = try {
                ArtifactLoader.open(artifact.binaryJar, release = roots.release).use { root -> root.classEntryPaths().map(::entryToBinary).toSet() }
            } catch (e: ArtifactReadException) {
                return failure(5, rawRef, e.message ?: "artifact read error")
            } catch (e: Exception) {
                return caught(rawRef, e)
            }
            scopedRoots = roots.copy(jarSpecs = listOf(artifact.binaryJar.toString()) + roots.jarSpecs)
            candidateScope = scope
        }
        return try {
            executeFlow(memberRef, rawRef, scopedRoots, options, candidateScope)
        } catch (e: ArtifactReadException) {
            failure(5, rawRef, e.message ?: "artifact read error")
        } catch (e: Exception) {
            caught(rawRef, e)
        }
    }

    /** Presentation options for `doc` (PROPOSAL.md §7.1). */
    public data class DocOptions(
        /**
         * Walk supertypes for the nearest documenting method declaration
         * (`--no-inherited` disables; methods only, D-037).
         */
        public val inherit: Boolean = true,
        /** Serve the verbatim comment instead of rendered plain text (`--raw`). */
        public val raw: Boolean = false,
        /** Maximum shown doc lines; the rest become a truncation footer (`--max-lines N`). */
        public val maxLines: Int = DEFAULT_DOC_MAX_LINES,
        /**
         * Home directory the Kotlin sidecar is probed under (T-039).
         * Defaults to the real user home; tests point it at a temp home
         * with a staged compiler set so no test writes to the real cache.
         *
         * Resolution follows the ambient OS/environment unless
         * [kotlinSidecarOs]/[kotlinSidecarEnv] pin it (tests: `LINUX` with an
         * empty env resolves under the temp home on every host OS — ambient
         * `%LOCALAPPDATA%`/`~/Library` would otherwise ignore the temp home
         * and share the real machine's cache across parallel tests).
         */
        public val kotlinUserHome: Path? = null,
        public val kotlinSidecarOs: JdxOs? = null,
        public val kotlinSidecarEnv: Map<String, String>? = null,
    )

    /**
     * Answers `doc <symbol>`: one type's or member's rendered javadoc (T-025).
     *
     * Structure is bytecode-authoritative (D-009): the declaring type resolves
     * with the same machinery as [show], overload ambiguity is decided from
     * bytecode *before* sources are read, and only then is the winning root's
     * paired sources rendered via the T-025 seam. Undocumented methods fall
     * back to the nearest documenting supertype (IntelliJ quick-doc
     * semantics), labelled as such. No decompilation yet (T-026/T-027):
     * a symbol without paired sources is exit 1 naming that task.
     */
    public fun doc(
        rawRef: String,
        roots: RootsSpec,
        options: DocOptions = DocOptions(),
    ): ServiceOutcome {
        if (options.maxLines < 0) {
            return failure(3, rawRef, "usage error: --max-lines must be >= 0, got ${options.maxLines}")
        }
        val parsed = SymbolRefParser.parse(rawRef)
        if (parsed is SymbolRefParseResult.Failure) {
            return failure(
                3,
                rawRef,
                "usage error: invalid reference '$rawRef': ${parsed.message} at column ${parsed.position}",
            )
        }
        val ref = (parsed as SymbolRefParseResult.Ok).ref
        if (ref is PackageSymbolRef || ref is ModuleSymbolRef) {
            return failure(3, rawRef, "usage error: doc takes a type or member reference, got '$rawRef'")
        }
        val coordinate = (ref as? MemberSymbolRef)?.coordinate ?: (ref as? TypeSymbolRef)?.coordinate
        if (roots.jarSpecs.isEmpty() && !roots.includeJdk && coordinate == null) {
            return failure(
                4,
                rawRef,
                "no workspace: no --jars given, no workspace selected (-w <name>, " +
                    "JDX_WORKSPACE, jdx ws use) and --no-jdk set " +
                    "(pass --jars <path>, select a workspace, or drop --no-jdk)",
            )
        }
        // A `g:a:v/` prefix scopes the query to one artifact (T-019): its jar
        // reads first (shadowing order), and candidates match inside it only —
        // while supertypes still resolve from the full workspace behind it.
        var scopedRoots = roots
        var candidateScope: Set<String>? = null
        if (coordinate != null) {
            val coordText = "${coordinate.group}:${coordinate.artifact}:${coordinate.version}"
            val outcome = try {
                roots.mavenResolve(coordText, roots.allowFetch)
            } catch (e: Exception) {
                return failure(
                    6,
                    rawRef,
                    "internal error: coordinate resolution failed: ${e.message ?: e.javaClass.simpleName}",
                )
            }
            val artifact = when (outcome) {
                is MavenResolver.Outcome.Resolved -> outcome.artifact
                is MavenResolver.Outcome.Unresolved ->
                    return failure(5, rawRef, "artifact read error: ${outcome.message}")
            }
            val binarySpec = artifact.binaryJar.toString()
            val scope = try {
                ArtifactLoader.open(artifact.binaryJar, release = roots.release).use { root -> root.classEntryPaths().map(::entryToBinary).toSet() }
            } catch (e: ArtifactReadException) {
                return failure(5, rawRef, e.message ?: "artifact read error")
            } catch (e: Exception) {
                return caught(rawRef, e)
            }
            scopedRoots = roots.copy(jarSpecs = listOf(binarySpec) + roots.jarSpecs)
            candidateScope = scope
        }
        return try {
            executeDoc(ref, rawRef, scopedRoots, options, candidateScope)
        } catch (e: ArtifactReadException) {
            failure(5, rawRef, e.message ?: "artifact read error")
        } catch (e: Exception) {
            caught(rawRef, e)
        }
    }

    private enum class QueryMode(val flag: String) {
        SHOW("show"),
        MEMBERS("members"),
        OUTLINE("outline"),
    }

    private fun query(
        rawRef: String,
        roots: RootsSpec,
        mode: QueryMode,
        filters: MemberFilters,
        maxMembers: Int,
        declaredOnly: Boolean = false,
        includeSynthetic: Boolean = false,
    ): ServiceOutcome {
        if (maxMembers < 0) {
            return failure(3, rawRef, "usage error: --limit must be >= 0, got $maxMembers")
        }
        val parsed = SymbolRefParser.parse(rawRef)
        if (parsed is SymbolRefParseResult.Failure) {
            return failure(
                3,
                rawRef,
                "usage error: invalid reference '$rawRef': ${parsed.message} at column ${parsed.position}",
            )
        }
        val ref = (parsed as SymbolRefParseResult.Ok).ref
        if (ref is MemberSymbolRef) {
            return failure(
                3,
                rawRef,
                "usage error: ${mode.flag} takes a type, got member reference '$rawRef'",
            )
        }
        if (ref is PackageSymbolRef || ref is ModuleSymbolRef) {
            return failure(3, rawRef, "usage error: ${mode.flag} takes a type, got '$rawRef'")
        }
        val typeRef = ref as TypeSymbolRef
        val typeName = typeRef.type as? TypeName.ClassType
            ?: return failure(3, rawRef, "usage error: ${mode.flag} takes a class, got '$rawRef'")
        if (roots.jarSpecs.isEmpty() && !roots.includeJdk && typeRef.coordinate == null) {
            return failure(
                4,
                rawRef,
                "no workspace: no --jars given, no workspace selected (-w <name>, " +
                    "JDX_WORKSPACE, jdx ws use) and --no-jdk set " +
                    "(pass --jars <path>, select a workspace, or drop --no-jdk)",
            )
        }
        // A `g:a:v/` prefix scopes the query to one artifact (T-019): its jar
        // reads first (shadowing order), and candidates match inside it only —
        // while supertypes still resolve from the full workspace behind it.
        var scopedRoots = roots
        var candidateScope: Set<String>? = null
        val coordinate = typeRef.coordinate
        if (coordinate != null) {
            val coordText = "${coordinate.group}:${coordinate.artifact}:${coordinate.version}"
            val outcome = try {
                roots.mavenResolve(coordText, roots.allowFetch)
            } catch (e: Exception) {
                return failure(
                    6,
                    rawRef,
                    "internal error: coordinate resolution failed: ${e.message ?: e.javaClass.simpleName}",
                )
            }
            val artifact = when (outcome) {
                is MavenResolver.Outcome.Resolved -> outcome.artifact
                is MavenResolver.Outcome.Unresolved ->
                    return failure(5, rawRef, "artifact read error: ${outcome.message}")
            }
            val binarySpec = artifact.binaryJar.toString()
            val scope = try {
                ArtifactLoader.open(artifact.binaryJar, release = roots.release).use { root -> root.classEntryPaths().map(::entryToBinary).toSet() }
            } catch (e: ArtifactReadException) {
                return failure(5, rawRef, e.message ?: "artifact read error")
            } catch (e: Exception) {
                return caught(rawRef, e)
            }
            scopedRoots = roots.copy(jarSpecs = listOf(binarySpec) + roots.jarSpecs)
            candidateScope = scope
        }
        return try {
            execute(typeName, rawRef, scopedRoots, mode, filters, maxMembers, declaredOnly, includeSynthetic, candidateScope)
        } catch (e: ArtifactReadException) {
            failure(5, rawRef, e.message ?: "artifact read error")
        } catch (e: Exception) {
            caught(rawRef, e)
        }
    }

    private fun failure(code: Int, query: String, message: String): ServiceOutcome.Failure =
        ServiceOutcome.Failure(ErrorResult.generic(query, message = message, exitCode = code))

    /**
     * Maps a caught exception to an outcome. A rejected `--release` is exit 3
     * even when it surfaces inside a block that otherwise means "internal".
     */
    private fun caught(query: String, e: Exception): ServiceOutcome.Failure {
        if (e is ReleaseUsageException) {
            return failure(3, query, e.message ?: "usage error: --release")
        }
        return failure(6, query, "internal error: ${e.javaClass.simpleName}: ${e.message ?: "no detail"}")
    }

    /** The versioned feature that supplied [binary] in [opened], or null for a base entry. */
    private fun classRelease(opened: List<OpenRoot>, winner: Int, binary: String): Int? =
        opened[winner].root.variantRelease(entryForBinary(binary))

    /** An opened root plus its JDK-module lookup (non-null for `jrt:/` only). */
    private data class OpenRoot(
        val root: ArtifactRoot,
        val jrtModuleFor: ((String) -> String?)? = null,
        /** The `--release` this root was opened with (`null` = running JDK); part of the edge-cache key. */
        val release: Int? = null,
    )

    /**
     * Test seam for the opt-in edge cache (issue #5 / #225): when set, every graph
     * scan reads through this cache regardless of `JDX_INDEX_CACHE`.
     */
    @Volatile
    internal var edgeCacheOverride: EdgeCache? = null

    /**
     * Runs [block] with every graph scan reading through an edge cache rooted at [dir]
     * (created when missing), regardless of `JDX_INDEX_CACHE`, then restores the previous
     * setting. Used by `jdx bench --include-usages` to time the warm edge-cache path
     * (issue #234) without touching the user's cache. Not for concurrent callers.
     */
    public fun <T> withEdgeCacheDir(dir: Path, block: () -> T): T {
        java.nio.file.Files.createDirectories(dir)
        val previous = edgeCacheOverride
        edgeCacheOverride = EdgeCache(dir)
        try {
            return block()
        } finally {
            edgeCacheOverride = previous
        }
    }

    /** Set by [withoutEdgeCache]: forces the live scan even with `JDX_INDEX_CACHE` on. */
    @Volatile
    private var edgeCacheDisabled: Boolean = false

    /**
     * Runs [block] with the edge cache off (live scan only), even when
     * `JDX_INDEX_CACHE` is set — the cold `usages-cold` bench row (issue #234).
     * Not for concurrent callers.
     */
    public fun <T> withoutEdgeCache(block: () -> T): T {
        val previous = edgeCacheDisabled
        edgeCacheDisabled = true
        try {
            return block()
        } finally {
            edgeCacheDisabled = previous
        }
    }

    /** The edge cache for this query, or `null` (the default: live scan only). */
    private fun activeEdgeCache(): EdgeCache? {
        if (edgeCacheDisabled) return null
        edgeCacheOverride?.let { return it }
        if (!EdgeCache.isEnabled(System.getenv(EdgeCache.ENV_INDEX_CACHE))) return null
        return runCatching { EdgeCache(EdgeCache.dirUnder(CacheService.defaultCacheRoot())) }.getOrNull()
    }

    /**
     * Visits every class of [open] that passes [include] (by binary name) with its
     * reference edges — the one loop behind `usages`, `callers`/`calls` and `samples`.
     * With [cache] set and the root cacheable, edges come from the on-disk edge cache
     * (issue #5); otherwise each class is read and run through [ReferenceExtractor].
     * [needBytes] also hands the class bytes to [visit] (read live even on a cache
     * hit — the metadata views parse them). Unreadable classes go to [unreadable] with
     * the live scan's detail text and are not visited.
     */
    private fun scanClassEdges(
        open: OpenRoot,
        cache: EdgeCache?,
        needEdges: Boolean,
        needBytes: Boolean,
        include: (String) -> Boolean,
        unreadable: (fromBinary: String, detail: String) -> Unit,
        visit: (fromBinary: String, bytes: ByteArray?, edges: List<ReferenceEdge>) -> Unit,
    ) {
        val key = if (cache != null && needEdges) cache.keyFor(open.root, open.release) else null
        if (cache != null && key != null) {
            cache.scan(open.root, key) { entry, result ->
                val fromBinary = entryToBinary(entry)
                if (!include(fromBinary)) return@scan
                when (result) {
                    is ClassEdges.Unreadable -> unreadable(fromBinary, result.detail)
                    is ClassEdges.Read -> {
                        val bytes = if (needBytes) {
                            try {
                                open.root.openClass(entry).use { it.readBytes() }
                            } catch (e: Exception) {
                                unreadable(fromBinary, e.message ?: e.javaClass.simpleName)
                                return@scan
                            }
                        } else {
                            null
                        }
                        visit(fromBinary, bytes, result.edges)
                    }
                }
            }
            return
        }
        for (entry in open.root.classEntryPaths()) {
            val fromBinary = entryToBinary(entry)
            if (!include(fromBinary)) continue
            val bytes = try {
                open.root.openClass(entry).use { it.readBytes() }
            } catch (e: Exception) {
                unreadable(fromBinary, e.message ?: e.javaClass.simpleName)
                continue
            }
            visit(fromBinary, if (needBytes) bytes else null, if (needEdges) ReferenceExtractor.extract(bytes) else emptyList())
        }
    }

    /** The `CORRUPT_CLASS` warning every graph scan emits once per unreadable class. */
    private fun corruptClassWarning(fromBinary: String, open: OpenRoot, detail: String): Warning =
        Warning(
            code = WarningCode.CORRUPT_CLASS,
            message = "cannot read $fromBinary from ${open.root.displayName}: $detail",
            subject = fromBinary,
        )

    /** One [WarningCode.NESTED_JAR_SKIPPED] warning per nested jar that could not be opened (issue #188). */
    private fun skippedNestedWarnings(opened: List<OpenRoot>): List<Warning> =
        opened.flatMap { it.root.warnings }.filter { it.code == WarningCode.NESTED_JAR_SKIPPED }

    /** A `; skipped nested jar …` tail for a not-found detail, empty when nothing was skipped (issue #188). */
    private fun skippedNestedNote(opened: List<OpenRoot>): String {
        val skipped = skippedNestedWarnings(opened).mapNotNull { it.subject }
        if (skipped.isEmpty()) return ""
        val noun = if (skipped.size > 1) "jars" else "jar"
        return "; skipped nested $noun: ${skipped.joinToString(", ")}"
    }

    private fun execute(
        typeName: TypeName.ClassType,
        rawRef: String,
        roots: RootsSpec,
        mode: QueryMode,
        filters: MemberFilters,
        maxMembers: Int,
        declaredOnly: Boolean,
        includeSynthetic: Boolean,
        candidateScope: Set<String>? = null,
    ): ServiceOutcome {
        val opened = openRoots(roots)
        try {
            // Cheap entry index first (names only, no parsing): powers exact
            // lookup, short-name search, duplicates and did-you-mean alike.
            val binariesByRoot = opened.map { it.root.classEntryPaths().map(::entryToBinary).toSet() }
            val providers = mutableMapOf<String, MutableList<Int>>()
            binariesByRoot.forEachIndexed { index, binaries ->
                for (binary in binaries) providers.getOrPut(binary) { mutableListOf() }.add(index)
            }
            val allBinaries = providers.keys

            // A coordinate prefix restricts candidates to the scoped artifact;
            // everything else (supertype reads, did-you-mean breadth) stays full.
            val candidates = matchCandidates(typeName, candidateScope ?: allBinaries)
            if (candidates.isEmpty()) {
                val suggestions = suggestSimilar(typeName.simpleName, allBinaries)
                return ServiceOutcome.Failure(ErrorResult.notFound(rawRef, suggestions, detail = gameJarHint(typeName.packageName, roots.extraWarnings)))
            }
            if (candidates.size > 1) {
                return ServiceOutcome.Failure(ErrorResult.ambiguous(rawRef, candidates))
            }
            val binary = candidates.single()
            val winner = providers.getValue(binary).first()

            val warnings = mutableListOf<Warning>()
            // Resolution-time warnings (e.g. project-discovery fallback) lead, so the
            // agent sees why the root set looks the way it does before artifact notes.
            warnings.addAll(roots.extraWarnings)
            for (open in opened) warnings.addAll(open.root.warnings)
            val extraProviders = providers.getValue(binary).drop(1)
            if (extraProviders.isNotEmpty()) {
                val names = listOf(winner).plus(extraProviders).map { rootLabel(opened[it], binary) }
                warnings.add(
                    Warning(
                        code = WarningCode.DUPLICATE_FQN,
                        message = "$binary is provided by ${names.joinToString(", ")}; " +
                            "showing ${names.first()} (classpath order)",
                        subject = binary,
                    ),
                )
            }

            val workspace = Workspace(opened, providers, warnings, languageViews = true)
            val target = workspace.load(binary)
            if (target == null) {
                // The entry exists but its bytes cannot serve the query.
                return failure(
                    5,
                    rawRef,
                    "artifact read error: $binary in ${rootLabel(opened[winner], binary)} cannot be parsed",
                )
            }

            // `--from` names a second type; resolve it with the same machinery so
            // a mistyped supertype reports itself instead of matching nothing.
            val fromBinary = filters.fromRef?.let { from ->
                val parsedFrom = SymbolRefParser.parse(from)
                val fromType = (parsedFrom as? SymbolRefParseResult.Ok)?.ref as? TypeSymbolRef
                val fromClass = fromType?.type as? TypeName.ClassType
                if (fromClass == null) {
                    return failure(3, from, "usage error: invalid --from type '$from'")
                }
                val fromCandidates = matchCandidates(fromClass, allBinaries)
                if (fromCandidates.isEmpty()) {
                    return ServiceOutcome.Failure(
                        ErrorResult.notFound(from, suggestSimilar(fromClass.simpleName, allBinaries)),
                    )
                }
                if (fromCandidates.size > 1) {
                    return ServiceOutcome.Failure(ErrorResult.ambiguous(from, fromCandidates))
                }
                fromCandidates.single()
            }

            val provenance = listOf(
                Provenance(
                    artifact = rootLabel(opened[winner], binary),
                    origin = if (opened[winner].root.kind == ArtifactKind.JRT) Origin.JRT else Origin.BYTECODE,
                    release = classRelease(opened, winner, binary),
                ),
            )
            val sortedWarnings = relevantTo(filters.view, warnings).sortedBy { it.code }
            if (mode == QueryMode.SHOW) {
                return ServiceOutcome.Card(buildClassCard(target, provenance, sortedWarnings))
            }
            val inheritance = if (filters.view == MemberView.JVM) null else workspace.scalaInheritance(target)
            val resolved = MemberResolver.resolve(
                inheritance?.view(target) ?: target,
                { name -> workspace.loadByName(name)?.let { inheritance?.view(it) ?: it } },
                MemberResolutionOptions(
                    includeSynthetic = includeSynthetic,
                    // `--view jvm` (T-037): the JVM projection ignores every Kotlin view.
                    jvmView = filters.view == MemberView.JVM,
                ),
            )
            val filtered = applyFilters(resolved, filters.copy(fromRef = null), fromBinary)
            val listing = buildMemberListing(
                target = target,
                resolved = filtered,
                provenance = provenance,
                options = MemberListingOptions(
                    declaredOnly = declaredOnly,
                    // An explicit `--from java.lang.Object` is the documented escape
                    // hatch out of the collapse (PROPOSAL.md §7.1) — collapsing
                    // after it would hide exactly what was asked for.
                    collapseObjectMembers = fromBinary != OBJECT_BINARY_NAME,
                    maxMembers = maxMembers,
                    sort = filters.sort,
                ),
            )
            // Resolver warnings (UNRESOLVED_SUPERTYPE) join the artifact ones.
            val merged = listing.copy(warnings = (sortedWarnings + listing.warnings).sortedBy { it.code })
            val enriched = if (filters.withDoc) {
                enrichListingWithDocs(merged, opened, providers, workspace)
            } else {
                merged
            }
            return ServiceOutcome.MemberList(if (filters.since) withSinceLabels(enriched) else enriched)
        } finally {
            opened.forEach { it.root.close() }
        }
    }

    private fun rootLabel(open: OpenRoot, binary: String): String {
        // T-012 reports the JDK module as the artifact (e.g. `java.base`).
        val module = open.jrtModuleFor?.invoke(entryForBinary(binary))
        if (module != null) return module
        return open.root.displayName
    }

    /** `--view jvm` asked for no Scala view, so the lack of one is not worth a warning. */
    private fun relevantTo(view: MemberView, warnings: List<Warning>): List<Warning> =
        if (view == MemberView.JVM) warnings.filterNot { it.code == WarningCode.SCALA_SIGNATURE_UNREADABLE } else warnings

    /**
     * [target] with the Scala lines of the methods its traits mixed in (issue #352).
     * Reads supertypes the caller did not ask about, so their warnings are dropped.
     */
    private fun withMixedInMembers(target: ClassInfo, opened: List<OpenRoot>, providers: Map<String, List<Int>>): ClassInfo =
        Workspace(opened, providers, mutableListOf(), languageViews = true).scalaInheritance(target)?.view(target) ?: target

    // -- workspace: lazy per-class loading over open roots ----------------------

    /**
     * Reads classes on demand (one ASM parse per class, cached): a `members`
     * query touches the target plus its supertypes, never the whole artifact —
     * which is what keeps `jdx members java.util.HashMap` cheap with no index.
     * Parse failures read as missing (resolver reports the hole) and are warned
     * once each; the *target* failing is the caller's artifact error instead.
     */
    private class Workspace(
        private val opened: List<OpenRoot>,
        private val providers: Map<String, List<Int>>,
        private val warnings: MutableList<Warning>,
        /**
         * Whether to build the Scala and Groovy views (issue #30): only for the queries that print
         * declarations. Graph queries print none, and must not: how many classes they load
         * depends on the edge cache, so a broken signature would warn cold and not warm.
         */
        private val languageViews: Boolean = false,
    ) {
        private val cache = mutableMapOf<String, ClassInfo?>()
        private val reported = mutableSetOf<String>()
        private val scalaSiblings = mutableMapOf<OpenRoot, ScalaSiblings>()

        /** One per root, so a class and its companion decode their shared signature once. */
        private fun scalaSiblingsOf(open: OpenRoot): ScalaSiblings = scalaSiblings.getOrPut(open) {
            ScalaSiblings(
                classBytes = { name -> open.root.openClass("$name.class").use { it.readBytes() } },
                resourceBytes = { path -> open.root.openResource(path).use { it.readBytes() } },
            )
        }

        /** Where [target], or its [method], sits in its `.scala` file (issue #351). */
        fun locateScala(target: ClassInfo, method: MethodInfo?): ScalaSourceResult {
            val winner = providers[target.name.binaryName]?.firstOrNull() ?: return ScalaSourceResult.Unknown
            return ScalaSources.locate(target, method, scalaSiblingsOf(opened[winner]))
        }

        /** Scala views as seen from [target] (issue #352); `null` for any other language. */
        fun scalaInheritance(target: ClassInfo): ScalaInheritance? {
            if (!languageViews || !target.isScala) return null
            return ScalaInheritance(target, ::load) { internalName ->
                providers[internalName.replace('/', '.')]?.firstOrNull()?.let { ScalaViews.unitOf(internalName, scalaSiblingsOf(opened[it])) }
            }
        }

        fun load(binary: String): ClassInfo? {
            val winner = providers[binary]?.firstOrNull() ?: return null
            return cache.getOrPut(binary) { readFrom(opened[winner], binary) }
        }

        /** The root [load] reads [binary] from, or `null` when no root has it. */
        fun winnerOf(binary: String): Int? = providers[binary]?.firstOrNull()

        fun loadByName(name: TypeName): ClassInfo? {
            val binary = (name as? TypeName.ClassType)?.binaryName ?: return null
            return load(binary)
        }

        private fun readFrom(open: OpenRoot, binary: String): ClassInfo? {
            val bytes = try {
                open.root.openClass(entryForBinary(binary)).use { it.readBytes() }
            } catch (e: Exception) {
                // A broken deflate stream throws ZipException, not ArtifactReadException: one
                // bad entry must not abort the query (D-017).
                if (reported.add(binary)) {
                    warnings.add(
                        Warning(
                            WarningCode.CORRUPT_CLASS,
                            "cannot read $binary from ${open.root.displayName}: ${e.message ?: e.javaClass.simpleName}",
                            binary,
                        ),
                    )
                }
                return null
            }
            val hint = "$binary in ${open.root.displayName}"
            // Multi-file facade umbrellas need each part's KmPackage (issue #12).
            val partResolver: (String) -> ByteArray? = { partInternal ->
                try {
                    open.root.openClass("$partInternal.class").use { it.readBytes() }
                } catch (_: Exception) {
                    null
                }
            }
            return when (val read = AsmClassReader.read(bytes, hint, partResolver, if (languageViews) scalaSiblingsOf(open) else null)) {
                is ClassReadResult.Ok -> {
                    // Once per artifact: an unsupported format affects every class in it, and a
                    // class loads its supertypes too, so per-class lines would bury the answer.
                    if (read.warnings.isNotEmpty() && reported.add("scala:" + open.root.displayName)) {
                        warnings.addAll(read.warnings)
                    }
                    read.info
                }
                is ClassReadResult.UnsupportedVersion -> {
                    if (reported.add(binary)) warnings.add(read.warning.copy(subject = binary))
                    null
                }
                is ClassReadResult.Corrupt -> {
                    if (reported.add(binary)) warnings.add(read.warning.copy(subject = binary))
                    null
                }
            }
        }
    }

    // -- roots ------------------------------------------------------------------

    private fun openRoots(spec: RootsSpec): List<OpenRoot> {
        val opened = mutableListOf<OpenRoot>()
        try {
            // Dedupe identical files before opening (T-068): explicit `--jars`
            // merged in front of a workspace holding the same jar (e.g. once as a
            // direct path, once via a workspace glob) would otherwise open one
            // file as two roots — doubling every `search` hit and suffixing
            // `tree` artifacts with `(2)`. The key is the normalised absolute
            // path, so the same file *name* in different directories (shading)
            // keeps per-provider rows. First occurrence wins, preserving the
            // explicit-first shadowing order.
            val seen = mutableSetOf<String>()
            for (jarSpec in spec.jarSpecs) {
                for (path in expandJarSpec(jarSpec)) {
                    // `toRealPath` canonicalises case and symlinks (Windows
                    // `C:\Foo` vs `c:\foo` index once, not twice); missing or
                    // unreadable paths fall back to the absolute spelling.
                    val key = runCatching { path.toRealPath().toString() }
                        .getOrElse { path.toAbsolutePath().normalize().toString() }
                    if (!seen.add(key)) continue
                    val root = ArtifactLoader.open(path, release = spec.release)
                    opened.add(OpenRoot(root, release = spec.release))
                    // Jar-in-jar (issue #176): nested `META-INF/jars/NAME.jar` libraries
                    // read as their own roots right after the outer jar, labelled
                    // `outer.jar!META-INF/jars/lib.jar`. Never extracted to disk.
                    for (nested in NestedJars.openAll(root, spec.release)) opened.add(OpenRoot(nested))
                }
            }
            if (spec.includeJdk) {
                val jrt = ArtifactLoader.openJdk()
                opened.add(OpenRoot(jrt, jrtModuleFor = { entry -> jrt.moduleForClass(entry) }, release = spec.release))
            }
            return opened
        } catch (e: Exception) {
            opened.forEach { runCatching { it.root.close() } }
            throw e
        }
    }

    /**
     * Expands one `--jars` value: a plain jar/dir path, or a glob (`*`, `?`,
     * `[`, `{`). A leading `~` expands to the home directory (`~/` and
     * `~\` alike, so Windows shells pass through). An empty glob
     * match is an artifact error, not silence — the agent asked for something
     * that names nothing.
     *
     * Public (not internal) so `jdx bench` (T-050) samples the same roots the
     * queries read — one expansion rule, no drift between the cases.
     */
    public fun expandJarSpec(spec: String): List<Path> =
        expandJarSpec(spec, System.getProperty("user.home", ""))

    /**
     * [expandJarSpec] with the home directory injected (tests script
     * `~\`-on-Windows layouts without environment surgery).
     */
    internal fun expandJarSpec(spec: String, userHome: String): List<Path> {
        val expanded = expandUser(spec, userHome)
        if (!hasGlobChars(expanded)) {
            // Never let a malformed spelling escape as InvalidPathException:
            // the contract is ArtifactReadException (exit 5), never a throw.
            val path = try {
                Path.of(expanded)
            } catch (e: InvalidPathException) {
                // A pasted classpath may not parse as one path (Windows).
                classpathParts(expanded, userHome)?.let { return it }
                throw ArtifactReadException("artifact read error: no such artifact: $spec")
            }
            if (!path.isRegularFile() && !path.isDirectory()) {
                classpathParts(expanded, userHome)?.let { return it }
                throw ArtifactReadException("artifact read error: no such artifact: $spec")
            }
            if (path.isDirectory()) {
                val jars = jarsOfJarFolder(path)
                if (jars.isNotEmpty()) return jars
            }
            return listOf(path)
        }
        // Slash-normalised before any string math: on Windows the absolute
        // path holds `\` separators, which are `glob:` escape characters —
        // matching against `/` reads identically on both filesystems while
        // splitting the static prefix stays meaningful for drive (`C:/…`)
        // and UNC (`//host/…`) roots alike. Never Path.of the raw spec:
        // `*?[{` are illegal path chars on Windows (InvalidPathException)
        // while legal on POSIX — the static prefix splits off with string
        // math first, and only the glob-free prefix ever becomes a Path.
        val firstGlob = expanded.indexOfFirst { it == '*' || it == '?' || it == '[' || it == '{' }
        val sep = maxOf(expanded.lastIndexOf('/', firstGlob), expanded.lastIndexOf('\\', firstGlob))
        val prefix = if (sep < 0) "." else expanded.substring(0, sep)
        val rest = if (sep < 0) expanded else expanded.substring(sep + 1)
        val absPrefix = try {
            Path.of(prefix).toAbsolutePath().normalize()
        } catch (e: InvalidPathException) {
            throw ArtifactReadException("artifact read error: no artifacts match: $spec")
        }
        val absolute = absPrefix.toString().replace('\\', '/') + "/" + rest.replace('\\', '/')
        val matcher = try {
            FileSystems.getDefault().getPathMatcher("glob:$absolute")
        } catch (e: IllegalArgumentException) {
            throw ArtifactReadException("artifact read error: no artifacts match: $spec")
        } catch (e: InvalidPathException) {
            throw ArtifactReadException("artifact read error: no artifacts match: $spec")
        }
        val walkRoot = absPrefix
        if (!Files.isDirectory(walkRoot)) {
            throw ArtifactReadException("artifact read error: no artifacts match: $spec")
        }
        val hits = mutableListOf<Path>()
        try {
            // No FOLLOW_LINKS: symlinked dirs read as entries, never as
            // descents — a symlink loop cannot hang the walk. The catch below
            // pins that even a loop-reporting filesystem degrades, not throws.
            Files.walk(walkRoot).use { walk ->
                walk.filter { candidate ->
                    // Re-parse slash-normalised: the walked candidate holds
                    // the platform separator (`\` on Windows) while the
                    // pattern reads `/` — compare one spelling.
                    val slashCandidate = try {
                        Path.of(candidate.toString().replace('\\', '/'))
                    } catch (e: InvalidPathException) {
                        return@filter false
                    }
                    matcher.matches(slashCandidate) &&
                        (candidate.isDirectory() || isJarFile(candidate))
                }.forEach { hits.add(it) }
            }
        } catch (e: java.nio.file.FileSystemLoopException) {
            throw ArtifactReadException("artifact read error: no artifacts match: $spec")
        } catch (e: InvalidPathException) {
            throw ArtifactReadException("artifact read error: no artifacts match: $spec")
        }
        if (hits.isEmpty()) throw ArtifactReadException("artifact read error: no artifacts match: $spec")
        // String sort, never Path.compareTo: path ordering is
        // filesystem-sensitive (Windows orders case-insensitively) while the
        // agent-facing hit order must read identically everywhere (D-007).
        return hits.sortedBy { it.toString() }
    }

    /**
     * `~`/`~/…`/`~\…` expand to [userHome]; everything else is untouched.
     * Pure — unit-tested, including the `~\` Windows spelling.
     */
    internal fun expandUser(spec: String, userHome: String): String =
        if (spec == "~" || spec.startsWith("~/") || spec.startsWith("~\\")) {
            userHome + spec.substring(1)
        } else {
            spec
        }

    /**
     * Why a Minecraft class is missing (issue #170): `net.minecraft` and
     * `com.mojang` classes ship in the game jar, not in mods or Fabric API,
     * so `--jars mods` alone never has them. Null for every other package.
     */
    internal fun gameJarHint(packageName: String, rootWarnings: List<Warning> = emptyList()): String? =
        if (packageName == "net.minecraft" || packageName.startsWith("net.minecraft.") ||
            packageName == "com.mojang" || packageName.startsWith("com.mojang.")
        ) {
            // A Loom project whose game jar is not built yet (issue #336) says
            // exactly which version is missing and how to build it.
            rootWarnings.firstOrNull { LoomDiscovery.isLoomWarning(it) }?.let { "hint: ${it.message}" }
                ?: (
                    "hint: Minecraft classes are in the game jar, not in mods: add it with --jars " +
                        "(Loom keeps the mapped jar under ~/.gradle/caches/fabric-loom/). jdx does not remap."
                    )
        } else {
            null
        }

    /**
     * A pasted classpath string (issue #168): `a.jar:b.jar` on Linux and
     * macOS, `a.jar;b.jar` on Windows ([File.pathSeparatorChar]), as printed
     * by Gradle, Maven `dependency:build-classpath` or a launcher's `-cp`.
     * Only tried when [expanded] names no file itself, and only when every
     * non-empty part exists as a file or folder, so a typo still reads as
     * `no such artifact`. Each part expands by the plain-path rules (a folder
     * of jars included). Null when the rule does not apply.
     */
    internal fun classpathParts(
        expanded: String,
        userHome: String,
        separator: Char = java.io.File.pathSeparatorChar,
    ): List<Path>? {
        if (separator !in expanded) return null
        val parts = expanded.split(separator).map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.size < 2) return null
        val paths = parts.map { part ->
            val path = try {
                Path.of(expandUser(part, userHome))
            } catch (e: InvalidPathException) {
                return null
            }
            if (!path.isRegularFile() && !path.isDirectory()) return null
            path
        }
        return paths.flatMap { path ->
            if (path.isDirectory()) jarsOfJarFolder(path).ifEmpty { listOf(path) } else listOf(path)
        }
    }

    /**
     * A folder of jars, such as a Minecraft `mods/` folder or a `libs/`
     * folder, read as the jars inside it (issue #164). Before this,
     * `--jars mods` opened the folder as a class directory and answered
     * nothing, because it holds no `.class` files. The rule only applies when
     * [dir] holds at least one `.jar`/`.zip` and no `.class` file anywhere
     * below it, so a real class directory never changes. Jars in subfolders
     * (`mods/client/`, `mods/1.21/`) are opened too (issue #177); symlinked
     * folders are not followed; jars nested inside a jar are opened later, per
     * root, by [openRoots] (issue #176). String sorted, like glob hits. Empty
     * when the rule does not apply.
     */
    internal fun jarsOfJarFolder(dir: Path): List<Path> {
        val jars = mutableListOf<Path>()
        var hasClasses = false
        try {
            Files.walk(dir).use { walk ->
                val entries = walk.iterator()
                while (!hasClasses && entries.hasNext()) {
                    val entry = entries.next()
                    val name = entry.fileName?.toString().orEmpty()
                    if (name.endsWith(".class") && entry.isRegularFile()) {
                        hasClasses = true
                    } else if (isJarFile(entry)) {
                        jars.add(entry)
                    }
                }
            }
        } catch (e: java.io.IOException) {
            return emptyList()
        } catch (e: java.io.UncheckedIOException) {
            return emptyList()
        }
        if (hasClasses || jars.isEmpty()) return emptyList()
        return jars.sortedBy { it.toString() }
    }

    private fun hasGlobChars(spec: String): Boolean =
        spec.any { it == '*' || it == '?' || it == '[' || it == '{' }

    private fun isJarFile(path: Path): Boolean {
        if (!path.isRegularFile()) return false
        val name = path.fileName.toString().lowercase()
        return name.endsWith(".jar") || name.endsWith(".zip")
    }

    // -- name matching (pure, unit-tested) --------------------------------------

    /**
     * Resolves a parsed type name against the workspace's binary names.
     * A packaged name is exact; a short name matches every class with the same
     * simple (or nested `$`-joined) name. Sorted, so ambiguity lists are stable.
     *
     * **D-025 uppercase-package recovery (issue #1):** the ref parser's
     * lowercase-initial heuristic can eat an uppercase package segment into
     * [TypeName.ClassType.nestedNames] (e.g. `…win32.COM.DispatchVTable` →
     * package `…win32`, nested `[COM, DispatchVTable]`). When the exact
     * binary miss happens and there is more than one nested segment, every
     * non-empty prefix of those segments is tried as additional package
     * path — whichever recovered binary exists in [binaries] is returned.
     * The package can be missing altogether when its first segment is the one
     * misread (`_COROUTINE.ArtificialStackFrames`, issue #372).
     * Several recoveries (or a primary hit plus a recovery) stay as multiple
     * candidates so resolution exits `2` rather than guessing.
     */
    internal fun matchCandidates(ref: TypeName.ClassType, binaries: Set<String>): List<String> {
        val hits = linkedSetOf<String>()
        if (ref.packageName.isEmpty()) {
            val nested = ref.nestedNames.joinToString("$")
            hits += binaries.filter { binary -> binary.substringAfterLast('.') == nested }
        } else if (ref.binaryName in binaries) {
            hits.add(ref.binaryName)
        }
        // Move a prefix of nestedNames into the package (uppercase package
        // segments the D-025 heuristic misclassified as nested class names).
        if (ref.nestedNames.size > 1) {
            for (packExtra in 1 until ref.nestedNames.size) {
                val packageSegments = listOf(ref.packageName).filter { it.isNotEmpty() } +
                    ref.nestedNames.subList(0, packExtra)
                val classNesting = ref.nestedNames.subList(packExtra, ref.nestedNames.size)
                val candidate = packageSegments.joinToString(".") + '.' + classNesting.joinToString("$")
                if (candidate in binaries) hits.add(candidate)
            }
        }
        return hits.sorted()
    }

    /**
     * Did-you-mean suggestions for a missed type: same simple name in another
     * package first, then Levenshtein-near simple names — capped, sorted.
     */
    internal fun suggestSimilar(missedSimple: String, binaries: Set<String>, cap: Int = 5): List<String> {
        val bySimple = binaries.groupBy { it.substringAfterLast('.').substringAfterLast('$') }
        val sameName = (bySimple[missedSimple] ?: emptyList()).sorted()
        if (sameName.size >= cap) return sameName.take(cap)
        val near = bySimple.keys
            .filter { it != missedSimple && levenshtein(it, missedSimple) <= 2 }
            .sorted()
            .flatMap { bySimple.getValue(it).sorted() }
        return (sameName + near).take(cap)
    }

    /**
     * Edit distance, behind did-you-mean (PROPOSAL.md §16). Delegates to
     * [SymbolSearch] so the CLI and the search fallback share one implementation.
     */
    internal fun levenshtein(a: String, b: String): Int = SymbolSearch.levenshtein(a, b)

    // -- member filtering (pure, unit-tested) -----------------------------------

    /**
     * Applies the §7.1 `members` filters to a resolved set: kind, access level
     * (default public+protected), static/instance, `--from` declaring type and
     * `--grep` name pattern. Linearisation and missing supertypes pass through —
     * filtering hides rows, never hierarchy edges. The caller resolves
     * `--from` text to [fromBinary] first; [MemberFilters.fromRef] is ignored
     * here (it is the CLI's unresolved input form).
     */
    internal fun applyFilters(
        resolved: ResolvedMembers,
        filters: MemberFilters,
        fromBinary: String? = null,
    ): ResolvedMembers {
        val access = filters.access ?: MemberFilters.DEFAULT_ACCESS
        val methods = resolved.methods.filter { method ->
            if (filters.kind == KindFilter.FIELD || filters.kind == KindFilter.PROPERTY) return@filter false
            val isCtor = method.member.name == "<init>"
            if (filters.kind == KindFilter.CTOR && !isCtor) return@filter false
            if (filters.kind == KindFilter.METHOD && isCtor) return@filter false
            if (method.member.access.visibility !in access) return@filter false
            if (filters.staticOnly != null &&
                method.member.access.has(AccessFlag.STATIC) != filters.staticOnly
            ) {
                return@filter false
            }
            if (fromBinary != null && method.declaringType.binaryName != fromBinary) return@filter false
            if (filters.grep != null && !filters.grep.containsMatchIn(method.member.name)) return@filter false
            true
        }
        val fields = resolved.fields.filter { field ->
            if (filters.kind == KindFilter.METHOD || filters.kind == KindFilter.CTOR ||
                filters.kind == KindFilter.PROPERTY
            ) {
                return@filter false
            }
            if (field.member.access.visibility !in access) return@filter false
            if (filters.staticOnly != null &&
                field.member.access.has(AccessFlag.STATIC) != filters.staticOnly
            ) {
                return@filter false
            }
            if (fromBinary != null && field.declaringType.binaryName != fromBinary) return@filter false
            if (filters.grep != null && !filters.grep.containsMatchIn(field.member.name)) return@filter false
            true
        }
        val properties = resolved.properties.filter { property ->
            if (filters.kind == KindFilter.METHOD || filters.kind == KindFilter.CTOR ||
                filters.kind == KindFilter.FIELD
            ) {
                return@filter false
            }
            if (property.property.access.visibility !in access) return@filter false
            if (filters.staticOnly != null &&
                property.property.access.has(AccessFlag.STATIC) != filters.staticOnly
            ) {
                return@filter false
            }
            if (fromBinary != null && property.declaringType.binaryName != fromBinary) return@filter false
            if (filters.grep != null && !filters.grep.containsMatchIn(property.property.propertyName)) {
                return@filter false
            }
            true
        }
        return resolved.copy(methods = methods, fields = fields, properties = properties)
    }

    // -- search / resolve / ls / tree (T-017) ------------------------------------

    /** `--kind` values for `search` (PROPOSAL.md §7.2), plus `type` and `all`. */
    public enum class SearchKindFilter(public val flag: String) {
        ALL("all"),
        TYPE("type"),
        CLASS("class"),
        INTERFACE("interface"),
        ENUM("enum"),
        RECORD("record"),
        ANNOTATION("annotation"),
        OBJECT("object"),
        COMPANION("companion"),
        METHOD("method"),
        FIELD("field"),
        PACKAGE("package"),
        MODULE("module"),
    }

    /**
     * Detail line on a default-kind search miss (issue #86): members are opt-in
     * under `--kind all` so a method-name miss must name the next flag rather
     * than look like a true "not found". Kept out of [ErrorResult.candidates] —
     * it is a flag tip, not a copy-pasteable symbol ref.
     */
    public const val SEARCH_MEMBERS_OPT_IN_HINT: String =
        "default search skips members — retry with --kind method (or --kind field)"

    /**
     * Options for `search`: which symbols match and how much to show. `inArtifact`
     * is the `--in` glob over artifact labels (jar file names, class-dir names,
     * JDK module names); `inPackage` is `--package` over dotted package names.
     * Both accept globs, else match as case-insensitive substrings (D-031).
     */
    public data class SearchOptions(
        public val kind: SearchKindFilter = SearchKindFilter.ALL,
        public val regex: Boolean = false,
        public val fuzzy: Boolean = false,
        public val inArtifact: String? = null,
        public val inPackage: String? = null,
        public val limit: Int = DEFAULT_SEARCH_LIMIT,
    )

    /**
     * Answers `search <pattern>`: symbol search across the workspace's roots.
     * Name matching is [SymbolSearch] (glob, regex, camel-hump, fuzzy fallback);
     * orchestration here only enumerates entry names and parses the classes the
     * pattern actually touches — a live-roots search, no persistent index yet
     * (index-backed search will land with the M4 graph work).
     */
    public fun search(rawPattern: String, roots: RootsSpec, options: SearchOptions = SearchOptions()): ServiceOutcome {
        if (options.limit < 0) {
            return failure(3, rawPattern, "usage error: --limit must be >= 0, got ${options.limit}")
        }
        if (options.regex && !SymbolSearch.isValidRegex(rawPattern)) {
            return failure(3, rawPattern, "usage error: invalid --regex pattern '$rawPattern'")
        }
        if (roots.jarSpecs.isEmpty() && !roots.includeJdk) {
            return failure(
                4,
                rawPattern,
                "no workspace: no --jars given, no workspace selected (-w <name>, " +
                    "JDX_WORKSPACE, jdx ws use) and --no-jdk set " +
                    "(pass --jars <path>, select a workspace, or drop --no-jdk)",
            )
        }
        return try {
            executeSearch(rawPattern, roots, options)
        } catch (e: ArtifactReadException) {
            failure(5, rawPattern, e.message ?: "artifact read error")
        } catch (e: Exception) {
            caught(rawPattern, e)
        }
    }

    /**
     * Answers `resolve <name>`: exact-match disambiguation for an unqualified or
     * partial name. Every candidate lists kind and artifact; several candidates
     * are success (exit 0) here — that is the point of the command — while none
     * is exit 1 with did-you-mean suggestions.
     */
    public fun resolve(rawName: String, roots: RootsSpec, limit: Int = DEFAULT_SEARCH_LIMIT): ServiceOutcome {
        if (limit < 0) {
            return failure(3, rawName, "usage error: --limit must be >= 0, got $limit")
        }
        if (roots.jarSpecs.isEmpty() && !roots.includeJdk) {
            return failure(
                4,
                rawName,
                "no workspace: no --jars given, no workspace selected (-w <name>, " +
                    "JDX_WORKSPACE, jdx ws use) and --no-jdk set " +
                    "(pass --jars <path>, select a workspace, or drop --no-jdk)",
            )
        }
        return try {
            executeResolve(rawName, roots, limit)
        } catch (e: ArtifactReadException) {
            failure(5, rawName, e.message ?: "artifact read error")
        } catch (e: Exception) {
            caught(rawName, e)
        }
    }

    /**
     * Answers `ls [package-glob]`: packages matching the glob with type counts —
     * or, when the glob names one exact package, the types inside it.
     */
    public fun ls(packageGlob: String?, roots: RootsSpec, limit: Int = DEFAULT_SEARCH_LIMIT): ServiceOutcome {
        val query = packageGlob ?: "*"
        if (limit < 0) {
            return failure(3, query, "usage error: --limit must be >= 0, got $limit")
        }
        if (roots.jarSpecs.isEmpty() && !roots.includeJdk) {
            return failure(
                4,
                query,
                "no workspace: no --jars given, no workspace selected (-w <name>, " +
                    "JDX_WORKSPACE, jdx ws use) and --no-jdk set " +
                    "(pass --jars <path>, select a workspace, or drop --no-jdk)",
            )
        }
        return try {
            executeLs(query, packageGlob, roots, limit)
        } catch (e: ArtifactReadException) {
            failure(5, query, e.message ?: "artifact read error")
        } catch (e: Exception) {
            caught(query, e)
        }
    }

    /**
     * Answers `tree [artifact-glob]`: the package forest of each matching
     * artifact, nested to [depth] (0 shows top-level segments only).
     */
    public fun tree(
        artifactGlob: String?,
        roots: RootsSpec,
        depth: Int = DEFAULT_TREE_DEPTH,
        withCounts: Boolean = false,
        limit: Int = DEFAULT_SEARCH_LIMIT,
    ): ServiceOutcome {
        val query = artifactGlob ?: "*"
        if (limit < 0) {
            return failure(3, query, "usage error: --limit must be >= 0, got $limit")
        }
        if (depth < 0) {
            return failure(3, query, "usage error: --depth must be >= 0, got $depth")
        }
        if (roots.jarSpecs.isEmpty() && !roots.includeJdk) {
            return failure(
                4,
                query,
                "no workspace: no --jars given, no workspace selected (-w <name>, " +
                    "JDX_WORKSPACE, jdx ws use) and --no-jdk set " +
                    "(pass --jars <path>, select a workspace, or drop --no-jdk)",
            )
        }
        return try {
            executeTree(query, roots, depth, withCounts, limit)
        } catch (e: ArtifactReadException) {
            failure(5, query, e.message ?: "artifact read error")
        } catch (e: Exception) {
            caught(query, e)
        }
    }

    // -- search execution -------------------------------------------------------

    private data class SearchEntry(
        val binary: String,
        val packageName: String,
        val artifact: String,
        val rootIndex: Int,
    )

    private class SearchWorkspace(
        val entries: List<SearchEntry>,
        val workspace: Workspace,
        val warnings: MutableList<Warning>,
        val opened: List<OpenRoot>,
    )

    private fun openSearchWorkspace(roots: RootsSpec): SearchWorkspace {
        val opened = openRoots(roots)
        try {
            val warnings = mutableListOf<Warning>()
            warnings.addAll(roots.extraWarnings)
            for (open in opened) warnings.addAll(open.root.warnings)
            // Per-provider rows: shadowing duplicates list one hit per artifact
            // (the honest answer for search — D-031), so nothing is keyed away.
            // `rootIndex` disambiguates same-named artifacts in `tree` (D-031).
            val entries = opened.flatMapIndexed { rootIndex, open ->
                open.root.classEntryPaths().map { path ->
                    val binary = entryToBinary(path)
                    SearchEntry(
                        binary = binary,
                        packageName = binary.substringBeforeLast('.', ""),
                        artifact = rootLabel(open, binary),
                        rootIndex = rootIndex,
                    )
                }
            }
            val providers = mutableMapOf<String, MutableList<Int>>()
            for (entry in entries) providers.getOrPut(entry.binary) { mutableListOf() }.add(entry.rootIndex)
            return SearchWorkspace(entries, Workspace(opened, providers, warnings), warnings, opened)
        } catch (e: Exception) {
            opened.forEach { runCatching { it.root.close() } }
            throw e
        }
    }

    private fun SearchWorkspace.close(): Unit = opened.forEach { it.root.close() }

    private fun executeSearch(rawPattern: String, roots: RootsSpec, options: SearchOptions): ServiceOutcome {
        val search = openSearchWorkspace(roots)
        try {
            val scope = search.entries.filter { entry ->
                matchesArtifactFilter(options.inArtifact, entry.artifact) &&
                    matchesPackageFilter(options.inPackage, entry.packageName)
            }
            val hits = mutableListOf<SearchHit>()
            val wantTypes = options.kind == SearchKindFilter.ALL ||
                options.kind == SearchKindFilter.TYPE || isTypeKind(options.kind)
            val wantMembers = options.kind == SearchKindFilter.METHOD || options.kind == SearchKindFilter.FIELD
            val wantPackages = options.kind == SearchKindFilter.ALL || options.kind == SearchKindFilter.PACKAGE
            val wantModules = options.kind == SearchKindFilter.ALL || options.kind == SearchKindFilter.MODULE
            if (wantTypes) hits.addAll(matchTypes(search, scope, rawPattern, options))
            if (wantMembers) hits.addAll(matchMembers(search, scope, rawPattern, options))
            if (wantPackages) hits.addAll(matchPackages(scope, rawPattern, options))
            if (wantModules) hits.addAll(matchModules(search, rawPattern, options))
            // The `--fuzzy` fallback runs only when the precise modes find nothing.
            if (hits.isEmpty() && options.fuzzy && !options.regex) {
                hits.addAll(fuzzyMatchTypes(search, scope, rawPattern, options))
            }
            if (hits.isEmpty()) {
                val suggestions = suggestSimilar(
                    rawPattern.substringAfterLast('.').substringAfterLast('$'),
                    scope.map { it.binary }.toSet(),
                )
                // Default --kind all searches types/packages/modules only (members are
                // the slow path). A silent miss for a method name is the #1 dogfood
                // burn (issue #86) — say the next flag instead of guessing a symbol.
                val detail = if (options.kind == SearchKindFilter.ALL) {
                    SEARCH_MEMBERS_OPT_IN_HINT
                } else {
                    null
                }
                return ServiceOutcome.Failure(ErrorResult.notFound(rawPattern, suggestions, detail = detail))
            }
            val sorted = hits.sortedWith(compareBy({ it.ref }, { it.artifact }))
            val warnings = search.warnings.sortedBy { it.code }
            val listing = buildSearchListing(rawPattern, sorted, options.limit, warnings)
            return ServiceOutcome.SearchList(listing)
        } finally {
            search.close()
        }
    }

    private fun isTypeKind(kind: SearchKindFilter): Boolean = when (kind) {
        SearchKindFilter.CLASS, SearchKindFilter.INTERFACE, SearchKindFilter.ENUM,
        SearchKindFilter.RECORD, SearchKindFilter.ANNOTATION,
        SearchKindFilter.OBJECT, SearchKindFilter.COMPANION -> true
        else -> false
    }

    private fun matchTypes(
        search: SearchWorkspace,
        scope: List<SearchEntry>,
        pattern: String,
        options: SearchOptions,
    ): List<SearchHit> {
        // Name-match first (entry names only, no parsing), then look up the winners'
        // kind words — at most one ASM parse per *matched* class.
        val nameMatched = scope.filter { matchesTypeName(pattern, it.binary, options.regex) }
        if (nameMatched.isEmpty()) return emptyList()
        val kinds = kindsOf(search, nameMatched)
        return nameMatched
            .filter { entry ->
                when (options.kind) {
                    SearchKindFilter.ALL, SearchKindFilter.TYPE -> true
                    else -> {
                        val kind = kinds[entry.binary] ?: return@filter false
                        searchKindWord(kind).equals(options.kind.flag, ignoreCase = true)
                    }
                }
            }
            .map { entry ->
                val kind = kinds[entry.binary]
                SearchHit(
                    kind = if (kind == null) "class" else searchKindWord(kind),
                    ref = entry.binary,
                    artifact = entry.artifact,
                    packageName = entry.packageName,
                )
            }
    }

    /**
     * The [TypeKind] of each distinct class in [matched] (`null` = cannot be loaded, with the
     * warning loading it adds). With the index cache on, a root with many matches answers
     * from its [ClassRow] table (issue #356); classes the table cannot vouch for still load.
     */
    private fun kindsOf(search: SearchWorkspace, matched: List<SearchEntry>): Map<String, TypeKind?> {
        val binaries = matched.mapTo(LinkedHashSet()) { it.binary }
        val tables = searchTables(search, binaries)
        return binaries.associateWith { binary ->
            val row = search.workspace.winnerOf(binary)?.let { tables[it] }?.get(binary)
            row?.kind ?: search.workspace.load(binary)?.kind
        }
    }

    /** Fewer matches than this in one root are parsed live rather than looked up in its table. */
    private const val MIN_TABLE_MATCHES: Int = 128

    /**
     * Tables worth using for [binaries], by root index. Reading a table costs about as much
     * as parsing [MIN_TABLE_MATCHES] classes, and building one parses the whole root, so a
     * table is built only when at least a quarter of its root's classes matched.
     */
    private fun searchTables(search: SearchWorkspace, binaries: Set<String>): Map<Int, Map<String, ClassRow>> {
        val edgeCache = activeEdgeCache() ?: return emptyMap()
        val cache = SupertypeCache(edgeCache.dir)
        val matches = binaries.groupingBy { search.workspace.winnerOf(it) }.eachCount()
        val tables = HashMap<Int, Map<String, ClassRow>>()
        for ((rootIndex, count) in matches) {
            if (rootIndex == null || count < MIN_TABLE_MATCHES) continue
            val open = search.opened[rootIndex]
            val key = edgeCache.keyFor(open.root, open.release) ?: continue
            val build = count * 4 >= open.root.classEntryPaths().size
            val table = if (build) runCatching { cache.rows(open.root, key) }.getOrNull() else cache.read(key)
            if (table != null) tables[rootIndex] = table
        }
        return tables
    }

    private fun fuzzyMatchTypes(
        search: SearchWorkspace,
        scope: List<SearchEntry>,
        pattern: String,
        options: SearchOptions,
    ): List<SearchHit> {
        val nameMatched = scope.filter {
            SymbolSearch.fuzzyMatches(pattern, it.binary.substringAfterLast('.').substringAfterLast('$'))
        }
        if (nameMatched.isEmpty()) return emptyList()
        val kinds = kindsOf(search, nameMatched)
        return nameMatched
            .filter { entry ->
                when (options.kind) {
                    SearchKindFilter.ALL, SearchKindFilter.TYPE -> true
                    else -> {
                        val kind = kinds[entry.binary] ?: return@filter false
                        searchKindWord(kind).equals(options.kind.flag, ignoreCase = true)
                    }
                }
            }
            .map { entry ->
                val kind = kinds[entry.binary]
                SearchHit(
                    kind = if (kind == null) "class" else searchKindWord(kind),
                    ref = entry.binary,
                    artifact = entry.artifact,
                    packageName = entry.packageName,
                )
            }
    }

    private fun matchMembers(
        search: SearchWorkspace,
        scope: List<SearchEntry>,
        pattern: String,
        options: SearchOptions,
    ): List<SearchHit> {
        // Member search parses every in-scope class (the slow path — index-backed
        // member search will lift this with the M4 graph work). Bridge/synthetic
        // members stay hidden, mirroring `members` (D-031).
        val wantMethods = options.kind == SearchKindFilter.METHOD
        val hits = mutableListOf<SearchHit>()
        for (entry in scope.distinctBy { it.binary }) {
            val info = search.workspace.load(entry.binary) ?: continue
            val methodSiblings = info.methods.groupingBy {
                it.name to it.descriptor.parameters.joinToString("") { parameter -> parameter.descriptor }
            }.eachCount()
            if (wantMethods) {
                for (method in info.methods) {
                    if (method.name == "<clinit>") continue
                    if (method.access.has(AccessFlag.SYNTHETIC) || method.access.has(AccessFlag.BRIDGE)) continue
                    if (!matchesMemberName(pattern, method.name, options.regex)) continue
                    val baseRef = SymbolRefPrinter.print(
                        MemberSymbolRef(
                            declaringType = info.name,
                            name = method.name,
                            parameterTypes = method.descriptor.parameters,
                        ),
                    )
                    val key = method.name to
                        method.descriptor.parameters.joinToString("") { parameter -> parameter.descriptor }
                    val ref = if ((methodSiblings[key] ?: 0) > 1 && method.name != "<init>") {
                        baseRef + ":" + SignatureLines.renderTypeName(method.descriptor.returnType)
                    } else {
                        baseRef
                    }
                    providersOf(search, entry.binary, entry).forEach { artifact ->
                        hits.add(
                            SearchHit(
                                kind = if (method.name == "<init>") "constructor" else "method",
                                ref = ref,
                                artifact = artifact,
                                packageName = entry.packageName,
                            ),
                        )
                    }
                }
            } else {
                for (field in info.fields) {
                    if (field.access.has(AccessFlag.SYNTHETIC)) continue
                    if (!matchesMemberName(pattern, field.name, options.regex)) continue
                    val ref = SymbolRefPrinter.print(MemberSymbolRef(info.name, field.name))
                    providersOf(search, entry.binary, entry).forEach { artifact ->
                        hits.add(
                            SearchHit(
                                kind = "field",
                                ref = ref,
                                artifact = artifact,
                                packageName = entry.packageName,
                            ),
                        )
                    }
                }
            }
        }
        return hits
    }

    private fun providersOf(search: SearchWorkspace, binary: String, entry: SearchEntry): List<String> {
        // Every provider of the binary lists its own artifact label (D-031).
        return search.entries.filter { it.binary == binary }.map { it.artifact }.distinct().ifEmpty {
            listOf(entry.artifact)
        }
    }

    private fun matchPackages(
        scope: List<SearchEntry>,
        pattern: String,
        options: SearchOptions,
    ): List<SearchHit> {
        val pairs = scope.map { it.packageName to it.artifact }.distinct()
            .filter { (packageName, _) -> matchesPackageName(pattern, packageName, options.regex) }
        return pairs.map { (packageName, artifact) ->
            SearchHit(kind = "package", ref = packageName, artifact = artifact, packageName = packageName)
        }
    }

    private fun matchModules(
        search: SearchWorkspace,
        pattern: String,
        options: SearchOptions,
    ): List<SearchHit> {
        // A JDK class's artifact label is its module.
        val modules = search.entries
            .filter { search.opened[it.rootIndex].jrtModuleFor != null }
            .mapTo(LinkedHashSet()) { it.artifact }
        return modules.filter { matchesMemberName(pattern, it, options.regex) }.map { module ->
            SearchHit(kind = "module", ref = module, artifact = module, packageName = "")
        }
    }

    // -- name matching over workspace names (pure, unit-tested) ------------------

    /**
     * Matches [pattern] against a binary type name. Regex tries the binary, dotted
     * and simple forms; a dotted glob tries binary and dotted forms; a bare glob
     * tries the simple name and the binary. A dotted plain word names a location:
     * it matches exactly or as a `.`-boundary suffix (`dev.jdx.fixtures.Generics`
     * finds that type but not `Generics$Recursive` — the TESTING.md metamorphic
     * law). A bare plain word is a case-insensitive substring or a camel-hump on
     * the simple name (`JsonAdapter` also finds `JsonAdapterAnnotation...`, D-031).
     */
    internal fun matchesTypeName(pattern: String, binary: String, regex: Boolean): Boolean {
        // Lazy: only some pattern shapes compare the dotted form, and this runs per class.
        val dotted by lazy(LazyThreadSafetyMode.NONE) { binary.replace('$', '.') }
        val simple = binary.substringAfterLast('.').substringAfterLast('$')
        if (regex) {
            return SymbolSearch.matchesRegex(pattern, binary) ||
                SymbolSearch.matchesRegex(pattern, dotted) ||
                SymbolSearch.matchesRegex(pattern, simple)
        }
        if (SymbolSearch.isGlobPattern(pattern)) {
            return if ('.' in pattern) {
                SymbolSearch.matchesGlob(pattern, binary) || SymbolSearch.matchesGlob(pattern, dotted)
            } else {
                SymbolSearch.matchesGlob(pattern, simple) || SymbolSearch.matchesGlob(pattern, binary)
            }
        }
        if ('.' in pattern) {
            return binary == pattern || dotted == pattern ||
                (binary.endsWith(pattern) && binary[binary.length - pattern.length - 1] == '.') ||
                (dotted.endsWith(pattern) && dotted[dotted.length - pattern.length - 1] == '.')
        }
        return SymbolSearch.matchesSubstring(pattern, simple) ||
            SymbolSearch.matchesSubstring(pattern, binary) ||
            SymbolSearch.camelHumpMatches(pattern, simple)
    }

    /** Matches [pattern] against a member or module name (no package structure). */
    internal fun matchesMemberName(pattern: String, name: String, regex: Boolean): Boolean {
        if (regex) return SymbolSearch.matchesRegex(pattern, name)
        if (SymbolSearch.isGlobPattern(pattern)) return SymbolSearch.matchesGlob(pattern, name)
        return SymbolSearch.matchesSubstring(pattern, name) || SymbolSearch.camelHumpMatches(pattern, name)
    }

    /** Matches [pattern] against a dotted package name. */
    internal fun matchesPackageName(pattern: String, packageName: String, regex: Boolean): Boolean {
        if (regex) return SymbolSearch.matchesRegex(pattern, packageName)
        if (SymbolSearch.isGlobPattern(pattern)) return SymbolSearch.matchesGlob(pattern, packageName)
        return SymbolSearch.matchesSubstring(pattern, packageName) ||
            SymbolSearch.camelHumpMatches(pattern, packageName.substringAfterLast('.'))
    }

    /** `--in` matches artifact labels: glob when wild, substring otherwise. */
    internal fun matchesArtifactFilter(filter: String?, artifact: String): Boolean {
        if (filter == null) return true
        return if (SymbolSearch.isGlobPattern(filter)) SymbolSearch.matchesGlob(filter, artifact)
        else artifact.contains(filter, ignoreCase = true)
    }

    /** `--package` matches dotted package names: glob when wild, substring otherwise. */
    internal fun matchesPackageFilter(filter: String?, packageName: String): Boolean {
        if (filter == null) return true
        return if (SymbolSearch.isGlobPattern(filter)) SymbolSearch.matchesGlob(filter, packageName)
        else packageName.contains(filter, ignoreCase = true)
    }

    // -- resolve / ls / tree execution ------------------------------------------

    private fun executeResolve(rawName: String, roots: RootsSpec, limit: Int): ServiceOutcome {
        val search = openSearchWorkspace(roots)
        try {
            // A `#`/`::` suffix names a member; anything else is a type or package.
            val hashIndex = rawName.indexOf('#').takeIf { it >= 0 }
                ?: rawName.indexOf("::").takeIf { it >= 0 }
            val typePart = if (hashIndex == null) rawName else rawName.substring(0, hashIndex)
            val memberPart = if (hashIndex == null) {
                null
            } else if (rawName[hashIndex] == '#') {
                rawName.substring(hashIndex + 1)
            } else {
                rawName.substring(hashIndex + 2)
            }
            val scope = search.entries
            val typeBinaries = scope.map { it.binary }.distinct().filter { binary ->
                binary == typePart ||
                    binary.replace('$', '.') == typePart ||
                    binary.substringAfterLast('.') == typePart ||
                    binary.substringAfterLast('.').substringAfterLast('$') == typePart
            }
            val hits = mutableListOf<SearchHit>()
            if (memberPart == null) {
                for (binary in typeBinaries) {
                    // An entry that cannot be parsed (corrupt, or newer than ASM) is still a
                    // candidate: list it as `class` like `ls`/`search`, and let the read warning
                    // explain why — never "not found" with the same name as did-you-mean.
                    val kind = search.workspace.load(binary)?.kind
                    val word = if (kind == null) "class" else searchKindWord(kind)
                    for (artifact in scope.filter { it.binary == binary }.map { it.artifact }.distinct()) {
                        val packageName = binary.substringBeforeLast('.', "")
                        hits.add(SearchHit(word, binary, artifact, packageName))
                    }
                }
                if (hits.isEmpty()) {
                    // An exact package name resolves to its providers (D-031).
                    for (artifact in scope.filter { it.packageName == typePart }.map { it.artifact }.distinct()) {
                        hits.add(SearchHit("package", typePart, artifact, typePart))
                    }
                }
            } else {
                for (binary in typeBinaries) {
                    val info = search.workspace.load(binary) ?: continue
                    val packageName = binary.substringBeforeLast('.', "")
                    val artifacts = scope.filter { it.binary == binary }.map { it.artifact }.distinct()
                    for (method in info.methods.filter { it.name == memberPart }) {
                        if (method.name == "<clinit>") continue
                        val ref = SymbolRefPrinter.print(
                            MemberSymbolRef(
                                declaringType = info.name,
                                name = method.name,
                                parameterTypes = method.descriptor.parameters,
                            ),
                        )
                        for (artifact in artifacts) {
                            hits.add(
                                SearchHit(
                                    if (method.name == "<init>") "constructor" else "method",
                                    ref,
                                    artifact,
                                    packageName,
                                ),
                            )
                        }
                    }
                    for (field in info.fields.filter { it.name == memberPart }) {
                        val ref = SymbolRefPrinter.print(MemberSymbolRef(info.name, field.name))
                        for (artifact in artifacts) {
                            hits.add(SearchHit("field", ref, artifact, packageName))
                        }
                    }
                }
            }
            if (hits.isEmpty()) {
                val suggestions = suggestSimilar(
                    typePart.substringAfterLast('.').substringAfterLast('$'),
                    scope.map { it.binary }.toSet(),
                )
                return ServiceOutcome.Failure(
                    ErrorResult.notFound(rawName, suggestions, detail = gameJarHint(typePart.substringBeforeLast('.', ""), roots.extraWarnings)),
                )
            }
            val sorted = hits.sortedWith(compareBy({ it.ref }, { it.artifact }))
            val listing = buildSearchListing(rawName, sorted, limit, search.warnings.sortedBy { it.code })
            return ServiceOutcome.SearchList(listing)
        } finally {
            search.close()
        }
    }

    private fun executeLs(query: String, packageGlob: String?, roots: RootsSpec, limit: Int): ServiceOutcome {
        val search = openSearchWorkspace(roots)
        try {
            if (packageGlob != null && !SymbolSearch.isGlobPattern(packageGlob)) {
                // Exact package: the types directly inside it (D-031).
                val inPackage = search.entries.filter { it.packageName == packageGlob }.distinct()
                if (inPackage.isEmpty()) {
                    return ServiceOutcome.Failure(ErrorResult.notFound(query))
                }
                val kinds = inPackage.distinctBy { it.binary }.associate { entry ->
                    entry.binary to search.workspace.load(entry.binary)?.kind
                }
                val types = inPackage.map { entry ->
                    val kind = kinds[entry.binary]
                    LsTypeEntry(
                        kind = if (kind == null) "class" else searchKindWord(kind),
                        ref = entry.binary,
                        artifact = entry.artifact,
                    )
                }.sortedWith(compareBy({ it.ref }, { it.artifact }))
                val packages = listOf(PackageEntry(packageGlob, inPackage.distinctBy { it.binary }.size))
                val listing = buildLsListing(query, packages, types, limit, search.warnings.sortedBy { it.code })
                return ServiceOutcome.LsList(listing)
            }
            val binariesByPackage = search.entries.distinctBy { it.binary to it.artifact }
                .groupBy({ it.packageName }, { it.binary })
            val packages = binariesByPackage
                .filter { (packageName, _) ->
                    packageGlob == null || SymbolSearch.matchesGlob(packageGlob, packageName)
                }
                .map { (packageName, binaries) -> PackageEntry(packageName, binaries.distinct().size) }
                .sortedBy { it.name }
            if (packages.isEmpty()) {
                return ServiceOutcome.Failure(ErrorResult.notFound(query))
            }
            val listing = buildLsListing(query, packages, emptyList(), limit, search.warnings.sortedBy { it.code })
            return ServiceOutcome.LsList(listing)
        } finally {
            search.close()
        }
    }

    private fun executeTree(
        query: String,
        roots: RootsSpec,
        depth: Int,
        withCounts: Boolean,
        limit: Int,
    ): ServiceOutcome {
        val search = openSearchWorkspace(roots)
        try {
            // JRT entries group by module (the artifact an agent recognises);
            // jars and dirs group by display label. A label served by several
            // roots gains a `(2)`-style suffix — deterministic by root order.
            val jrtModules = search.opened.flatMap { open ->
                val moduleFor = open.jrtModuleFor ?: return@flatMap emptyList<String>()
                open.root.classEntryPaths().mapNotNull { moduleFor(it) }
            }.toSet()
            val rootsByLabel = search.entries.groupBy({ it.artifact }, { it.rootIndex })
                .mapValues { it.value.toSet() }
            fun groupLabel(entry: SearchEntry): String {
                if (entry.artifact in jrtModules) return entry.artifact
                val rootIndexes = rootsByLabel.getValue(entry.artifact).sorted()
                if (rootIndexes.size == 1) return entry.artifact
                val ordinal = rootIndexes.indexOf(entry.rootIndex) + 1
                return if (ordinal <= 1) entry.artifact else "${entry.artifact} ($ordinal)"
            }
            val labels = mutableMapOf<String, MutableSet<String>>()
            val packagesOf = mutableMapOf<String, MutableMap<String, MutableSet<String>>>()
            for (entry in search.entries) {
                val label = groupLabel(entry)
                labels.getOrPut(label) { mutableSetOf() }.add(entry.binary)
                packagesOf.getOrPut(label) { mutableMapOf() }
                    .getOrPut(entry.packageName) { mutableSetOf() }.add(entry.binary)
            }
            val matched = labels.keys.filter { label -> matchesArtifactFilter(query, label) }.sorted()
            if (matched.isEmpty()) {
                return ServiceOutcome.Failure(ErrorResult.notFound(query))
            }
            val trees = matched.map { label ->
                val packageNames = packagesOf.getValue(label).keys.filter { it.isNotEmpty() }.sorted()
                val direct = packagesOf.getValue(label)
                val subtree = mutableMapOf<String, Int>()
                for (packageName in packageNames) {
                    val segments = packageName.split('.')
                    for (end in 1..segments.size) {
                        val path = segments.take(end).joinToString(".")
                        if (path == packageName) {
                            subtree[path] = (subtree[path] ?: 0) + direct.getValue(packageName).size
                        } else {
                            subtree.putIfAbsent(path, 0)
                        }
                    }
                }
                // Roll up descendant counts after the direct pass.
                val ordered = subtree.keys.sortedByDescending { it.length }
                for (path in ordered) {
                    val parent = path.substringBeforeLast('.', "")
                    if (parent.isNotEmpty() && subtree.containsKey(parent)) {
                        subtree[parent] = subtree.getValue(parent) + subtree.getValue(path)
                    }
                }
                buildArtifactTree(label, packageNames, typeCountOf = { subtree.getValue(it) }, depth = depth)
            }
            val nodeTotal = trees.sumOf { countNodes(it.roots) }
            val listing = buildTreeListing(
                query,
                trees,
                withCounts,
                nodeTotal,
                limit,
                search.warnings.sortedBy { it.code },
            )
            return ServiceOutcome.TreeList(listing)
        } finally {
            search.close()
        }
    }

    // -- diff (issue #23) -------------------------------------------------------

    /**
     * One side of a diff: what to read, and how hard to try when it names a
     * Maven coordinate. [allowFetch] is the per-invocation `--fetch` opt-in
     * (D-006) and [repos] the `--repo` mirrors tried before Central; both apply
     * to a coordinate side only — a path is either there or it is not.
     */
    public data class ArtifactSpec(
        public val spec: String,
        public val allowFetch: Boolean = false,
        public val repos: List<String> = emptyList(),
    )

    /**
     * Presentation and gate options for `diff`. [visibility] picks the surface
     * that enters a snapshot (`--visibility public|all`); [includeSynthetic]
     * keeps bridges and compiler-generated members in it.
     * [severityFilter] and [maxFindings] shape what is *printed*; [failOn] is
     * the only one that can change the exit code.
     */
    public data class DiffOptions(
        public val visibility: ApiSurface = ApiSurface.PUBLIC,
        public val includeSynthetic: Boolean = false,
        public val severityFilter: SeverityFilter = SeverityFilter.ALL,
        public val failOn: FailOn = FailOn.NONE,
        public val maxFindings: Int = DEFAULT_DIFF_LIMIT,
        /**
         * Multi-release feature for both sides (`jdx diff --release`). `null`
         * keeps the running JDK. The diff footer does not name one class's
         * release; a versioned winner still warns `MULTI_RELEASE_VARIANT`.
         */
        public val release: Int? = null,
        /** `--package`/`--exclude-package` (issue #338): narrows counts and gate, not just print. */
        public val scope: DiffScope = DiffScope.ALL,
        /**
         * `--used-by` specs (issue #338): jars, class directories or globs whose
         * bytecode decides which findings are kept. Empty keeps every finding.
         */
        public val usedBy: List<String> = emptyList(),
    )

    /**
     * Answers `diff <old> <new>`: the API difference between two artifacts
     * (issue #23), most severe change first, with an optional CI gate.
     *
     * **No classpath, no workspace, no JDK — deliberately.** Every other command
     * here answers "what does this symbol mean on *this* classpath", which is
     * why they need roots and exit 4 without them. A diff names the two
     * artifacts it compares and resolves them itself, so it is answerable with
     * nothing selected, and the JDK is not part of the question — adding
     * `java.base` to both sides would only drown the report in its own noise.
     * That is why this entry point takes no [RootsSpec].
     *
     * **Bytecode only.** Both sides are read with [AsmClassReader] and nothing
     * else — no sources pairing, no decompilation, no class loading (D-017). A
     * diff compares *structure*, and the truth model (structure-from-bytecode,
     * D-009) has no flesh to reconcile here: bodies, parameter docs and javadoc
     * are not part of the question a caller asked.
     *
     * A comparison that ran exits 0, or 1 when `--fail-on` trips — that gate is
     * the only non-zero exit a successful diff can produce. A side that names
     * nothing is exit 3, a side that cannot be read is exit 5, and both fail
     * before any comparison happens.
     */
    public fun diff(
        old: ArtifactSpec,
        new: ArtifactSpec,
        options: DiffOptions = DiffOptions(),
    ): ServiceOutcome {
        val query = "${old.spec} -> ${new.spec}"
        val release = options.release
        if (release != null && release < MultiRelease.MIN_SELECTABLE) {
            return failure(3, query, "usage error: ${MultiRelease.releaseUsageDetail(release)}")
        }
        if (options.maxFindings < 0) {
            return failure(3, query, "usage error: --limit must be >= 0, got ${options.maxFindings}")
        }
        // No "no workspace" gate here, though every other entry point has one:
        // the two specs are the whole classpath this command needs, by design.
        return try {
            executeDiff(old, new, options, query)
        } catch (e: ArtifactReadException) {
            failure(5, query, e.message ?: "artifact read error")
        } catch (e: Exception) {
            caught(query, e)
        }
    }

    private fun executeDiff(
        old: ArtifactSpec,
        new: ArtifactSpec,
        options: DiffOptions,
        query: String,
    ): ServiceOutcome {
        val oldResolved = when (val side = resolveDiffSide(old, "old", query)) {
            is DiffSide.Failed -> return side.outcome
            is DiffSide.Ready -> side
        }
        val newResolved = when (val side = resolveDiffSide(new, "new", query)) {
            is DiffSide.Failed -> return side.outcome
            is DiffSide.Ready -> side
        }
        // Two different files with one name (`26.3/minecraft-common.jar` vs
        // `26.4/...`) would print `x.jar -> x.jar`; grow both labels by parent
        // directories until they differ (issue #338). Coordinates never collide.
        val sameName = oldResolved.label == newResolved.label
        val (oldSide, newSide) = if (sameName && oldResolved.isPath && newResolved.isPath) {
            val (oldLabel, newLabel) = distinctSideLabels(
                pathSegments(oldResolved.jar),
                pathSegments(newResolved.jar),
            )
            oldResolved.copy(label = oldLabel) to newResolved.copy(label = newLabel)
        } else {
            oldResolved to newResolved
        }
        val consumers = when (val read = readConsumers(options.usedBy, query)) {
            is Consumers.Failed -> return read.outcome
            is Consumers.Ready -> read
        }
        val before = snapshotOf(oldSide, options)
        val after = snapshotOf(newSide, options)
        val uses = if (options.usedBy.isEmpty()) {
            null
        } else {
            ConsumerUses(
                edges = consumers.facts.flatMap { it.edges },
                classes = consumers.facts.flatMap { it.classes },
                old = before.snapshot,
                lambdas = consumers.facts.flatMap { it.lambdas },
            )
        }
        return ServiceOutcome.Diff(
            buildDiffReport(
                diff = ApiDiffer.diff(before.snapshot, after.snapshot),
                surface = options.visibility,
                includeSynthetic = options.includeSynthetic,
                severityFilter = options.severityFilter,
                failOn = options.failOn,
                maxFindings = options.maxFindings,
                scope = options.scope,
                uses = uses,
                usedBy = consumers.labels,
                // Two entries, old first: a diff can always supply the provenance
                // of its own inputs, and it is the one fact the report needs to
                // be readable.
                provenance = listOf(
                    Provenance(artifact = oldSide.label, origin = Origin.BYTECODE),
                    Provenance(artifact = newSide.label, origin = Origin.BYTECODE),
                ),
                // Each side's warnings are attributed before unioning, so a
                // CORRUPT_CLASS/UNNAMEABLE_CLASS warning names the artifact it
                // came from (AGENTS.md §2.4, §2.8). Without the side an agent
                // cannot tell whether the class was dropped from the old jar or
                // the new one — exactly what a diff exists to answer. The
                // reader's own text is left untouched (it is shared by every
                // command and pinned in other goldens); the copy here is the
                // diff's union only. After attribution the same unreadable class
                // in both jars is two facts (one per side) and reports twice;
                // a self-diff (same label twice) still dedupes in distinct().
                warnings = sortedDiffWarnings(
                    before.warnings.map { it.copy(message = "in ${oldSide.label}: ${it.message}") } +
                        after.warnings.map { it.copy(message = "in ${newSide.label}: ${it.message}") } +
                        consumers.facts.flatMap { it.warnings },
                ),
            ),
        )
    }

    /** The `--used-by` roots, read, or the exit-coded outcome a bad spec produces. */
    private sealed interface Consumers {
        data class Ready(val labels: List<String>, val facts: List<ConsumerFacts>) : Consumers
        data class Failed(val outcome: ServiceOutcome.Failure) : Consumers
    }

    /**
     * Expands and reads every `--used-by` spec with the `--jars` rules (globs,
     * `~`, class directories). A spec that names nothing is exit 3; an unreadable
     * artifact throws [ArtifactReadException] (exit 5) like a diff side does.
     */
    private fun readConsumers(specs: List<String>, query: String): Consumers {
        val labels = mutableListOf<String>()
        val facts = mutableListOf<ConsumerFacts>()
        for (raw in specs) {
            val spec = raw.trim()
            if (spec.isEmpty()) {
                return Consumers.Failed(failure(3, query, "usage error: --used-by is empty; pass a jar, class directory or glob"))
            }
            val paths = try {
                expandJarSpec(spec)
            } catch (e: ArtifactReadException) {
                if (hasGlobChars(spec)) {
                    return Consumers.Failed(failure(3, query, "usage error: --used-by '$spec' matches no artifact"))
                }
                throw e
            }
            for (path in paths) {
                val label = labelOf(path)
                labels.add(label)
                facts.add(ArtifactLoader.open(path).use { root -> ArtifactSnapshots.consumer(root, label) })
            }
        }
        return Consumers.Ready(labels, facts)
    }

    /** Reads one resolved side and closes its root. Bytecode only — see [diff]. */
    private fun snapshotOf(side: DiffSide.Ready, options: DiffOptions): ApiSnapshotResult =
        ArtifactLoader.open(side.jar, release = options.release).use { root ->
            ArtifactSnapshots.of(root, side.label, options.visibility, options.includeSynthetic)
        }

    /**
     * How one side of a diff resolved: a single jar to read, or an exit-coded
     * outcome to serialise instead. A diff compares *two artifacts*, so "several"
     * is a failure state here rather than a set of roots.
     */
    private sealed interface DiffSide {
        data class Ready(val jar: Path, val label: String, val isPath: Boolean = true) : DiffSide
        data class Failed(val outcome: ServiceOutcome.Failure) : DiffSide
    }

    private fun resolveDiffSide(side: ArtifactSpec, which: String, query: String): DiffSide {
        val text = side.spec.trim()
        if (text.isEmpty()) {
            return DiffSide.Failed(failure(3, query, noArtifactMessage(which, "the argument is empty")))
        }
        if (isCoordinateShaped(text)) {
            val coordinate = MavenCoords.parse(text)
                ?: return DiffSide.Failed(failure(3, query, "usage error: ${MavenCoords.invalidReason(text)}"))
            return resolveCoordinateSide(coordinate, side, query)
        }
        return resolvePathSide(text, which, query)
    }

    /**
     * Whether a side is *trying* to be a coordinate: two or more colons, never
     * one, because a single colon is a Windows drive letter (`C:\libs\api.jar`)
     * and must stay a path. A shape that claims a coordinate but is malformed is
     * a usage error, not a missing file — `--coord` reports the same input the
     * same way, and "no such artifact" for `g:a` would send an agent looking at
     * its filesystem instead of at its coordinates.
     */
    private fun isCoordinateShaped(text: String): Boolean = text.count { it == ':' } >= 2

    /**
     * A coordinate side, resolved exactly as `--coord` resolves one: the fetch
     * cache, then the Gradle files cache, then `~/.m2`, and only with
     * `allowFetch` the `--repo` mirrors followed by Central (D-006, T-069).
     * Local caches first is what keeps a diff off the network unless the caller
     * opted in.
     *
     * Unresolvable is exit 5 carrying the resolver's own message, which is what
     * `--coord` reports for the same failure — an artifact that is not there is
     * a read problem, not a syntax one, and the message already names `--fetch`.
     */
    private fun resolveCoordinateSide(
        coordinate: MavenCoordinate,
        side: ArtifactSpec,
        query: String,
    ): DiffSide {
        val outcome = MavenResolver.resolve(
            coordinateText = MavenCoords.format(coordinate),
            allowFetch = side.allowFetch,
            repositories = MavenResolver.Repositories(repoBaseUrls = diffRepoBaseUrls(side.repos)),
        )
        val label = MavenCoords.format(coordinate)
        return when (outcome) {
            is MavenResolver.Outcome.Resolved -> DiffSide.Ready(outcome.artifact.binaryJar, label, isPath = false)
            is MavenResolver.Outcome.Unresolved -> DiffSide.Failed(
                failure(5, query, "artifact read error: ${outcome.message}"),
            )
        }
    }

    /**
     * A path side, expanded by [expandJarSpec] so `~`, globs, class directories,
     * case-insensitive `.jar`/`.zip` and the dedupe rules are the `--jars` rules
     * an agent already knows. Exactly one artifact may come back: a glob that
     * matches two jars is a set of roots, and a diff has no root to hold them.
     */
    private fun resolvePathSide(text: String, which: String, query: String): DiffSide {
        val paths = try {
            expandJarSpec(text)
        } catch (e: ArtifactReadException) {
            // A glob that matched nothing names a set of artifacts that does not
            // exist — a typo, so exit 3 naming the fix. A plain path that is
            // absent or unreadable is an artifact read error, exactly what
            // `--jars` reports for the same input everywhere else; rethrowing
            // keeps that one message and that one exit code.
            if (hasGlobChars(text)) {
                return DiffSide.Failed(
                    failure(3, query, noArtifactMessage(which, "'$text' matches no artifact")),
                )
            }
            throw e
        }
        if (paths.size != 1) {
            return DiffSide.Failed(
                failure(
                    3,
                    query,
                    "usage error: diff compares two artifacts; '$text' resolved to ${paths.size} jars " +
                        "(pass exactly one jar, class directory or Maven coordinate per side)",
                ),
            )
        }
        val jar = paths.single()
        return DiffSide.Ready(jar, labelOf(jar))
    }

    /**
     * The display label for a path side: the file (or class-directory) name,
     * which is what [dev.jdx.index.artifact.ArtifactRoot.displayName] reports for
     * both shapes. Never the absolute path — default output must not leak the
     * machine's layout (AGENTS.md §2.5) — and the caller already knows which of
     * its own two arguments each side came from.
     */
    private fun labelOf(path: Path): String = path.fileName?.toString() ?: path.toString()

    /** A path's name segments, leaf last, for [distinctSideLabels]. */
    private fun pathSegments(path: Path): List<String> =
        path.toAbsolutePath().normalize().map { it.toString() }

    /**
     * The `--repo` fetch order: the caller's mirrors in the order given, then
     * Maven Central last (T-069). Mirrors `ReadCommandSupport.buildRepoBaseUrls`
     * in `cli` one-for-one; the two cannot be one function because `cli` is an
     * adapter over `index` and this module cannot call up into it. If that
     * helper ever moves down, this is the copy to delete.
     */
    private fun diffRepoBaseUrls(customRepos: List<String>): List<String> {
        val seen = LinkedHashSet<String>()
        val ordered = ArrayList<String>(customRepos.size + 1)
        for (url in customRepos) {
            if (seen.add(url.trimEnd('/'))) ordered.add(url)
        }
        if (seen.add(MavenCoords.CENTRAL_BASE_URL.trimEnd('/'))) ordered.add(MavenCoords.CENTRAL_BASE_URL)
        return ordered
    }

    /**
     * The one message for "this side names no artifact": which side, what was
     * wrong with it, and the four spellings a side accepts — an agent must be
     * able to fix the call from this line alone (AGENTS.md §2.1).
     */
    private fun noArtifactMessage(which: String, why: String): String =
        "usage error: diff $which: $why; pass one jar path, one class directory, " +
            "one glob (e.g. 'libs/*.jar') or one Maven coordinate (group:artifact:version)"

    // -- usages (T-030) ------------------------------------------------------------

    /**
     * `--kind` values for `usages` (PROPOSAL.md §7.3). The five T-030 kinds map
     * onto the closed [ReferenceKind] vocabulary (D-042); `impl`/`override`
     * are parsed here so `--help` shows the full proposal vocabulary, but
     * rejected naming the hierarchy commands. `new` filters the vocabulary to
     * constructor `<init>` calls; `throw`/`annotation` read `ClassInfo`
     * metadata (`throws` declarations, annotations) over the same live-roots
     * scan (T-075, D-053). `throw` is declaration-level only: it reads
     * `throws` declarations, not `ATHROW` sites — the extractor deliberately
     * skips `ATHROW` (no data-flow to attribute the thrown type); site
     * attribution is deferred to future `jdx flow` work.
     */
    public enum class UsageKindFilter(public val flag: String) {
        ALL("all"),
        CALL("call"),
        READ("read"),
        WRITE("write"),
        REF("ref"),
        IMPL("impl"),
        OVERRIDE("override"),
        NEW("new"),
        THROW("throw"),
        ANNOTATION("annotation"),
    }

    /**
     * Options for `usages`: which edges count and how much to show. [inArtifact]
     * is the `--in` glob over artifact labels (jar file names, class-dir names,
     * JDK module names); [exclude] drops matching labels. Both accept globs,
     * else match as case-insensitive substrings (D-031).
     */
    public data class UsageOptions(
        public val kind: UsageKindFilter = UsageKindFilter.ALL,
        public val inArtifact: String? = null,
        public val exclude: String? = null,
        public val limit: Int = DEFAULT_USAGES_LIMIT,
        /**
         * Source lines around each call site (`--context N`, issue #10).
         * Zero (default) is location-only (`file:line` from issue #8); a
         * positive N slices paired sources / `--src` files around the line.
         * Cap at render time is [MAX_SAMPLE_SNIPPET_LINES]. Missing sources
         * or stripped classes degrade to a snippet-less row.
         */
        public val contextLines: Int = 0,
        /**
         * Annotation value predicates (`--where key=value`, issue #26).
         * Only meaningful with [UsageKindFilter.ANNOTATION]; every clause
         * must match the rendered [AnnotationInfo.values] map (AND). Empty
         * means no value filter.
         */
        public val where: List<AnnotationWhere> = emptyList(),
        /**
         * `--sites` (issue #313): with [UsageKindFilter.THROW], list the real
         * `athrow` sites whose traced producer is statically the queried type
         * (flow analyzer, one method at a time) instead of `throws`
         * declarations. Opt-in: it runs the analyzer on every method holding
         * an `athrow` in the scanned (`--in`/`--exclude`) artifacts.
         */
        public val sites: Boolean = false,
    )

    /**
     * Answers `usages <symbol>`: every referencing method across the
     * workspace's roots, grouped by artifact.
     *
     * Live-roots scan (D-031 precedent): each class's edges are extracted with
     * the T-029 [ReferenceExtractor] and filtered by target — no persistent
     * index read yet (indexed acceleration lands with the daemon/`jdx index`
     * work). Structure is bytecode-authoritative (D-009): the target resolves
     * with the T-011 machinery before any scan, so a typo reports
     * did-you-mean instead of an empty answer.
     */
    public fun usages(
        rawRef: String,
        roots: RootsSpec,
        options: UsageOptions = UsageOptions(),
    ): ServiceOutcome {
        if (options.limit < 0) {
            return failure(3, rawRef, "usage error: --limit must be >= 0, got ${options.limit}")
        }
        if (options.contextLines < 0) {
            return failure(3, rawRef, "usage error: --context must be >= 0, got ${options.contextLines}")
        }
        if (options.where.isNotEmpty() && options.kind != UsageKindFilter.ANNOTATION) {
            return failure(
                3,
                rawRef,
                "usage error: --where requires --kind annotation " +
                    "(annotation value predicates; issue #26)",
            )
        }
        if (options.sites && options.kind != UsageKindFilter.THROW) {
            return failure(
                3,
                rawRef,
                "usage error: --sites requires --kind throw " +
                    "(athrow sites traced by the flow analyzer; issue #313)",
            )
        }
        when (options.kind) {
            UsageKindFilter.IMPL, UsageKindFilter.OVERRIDE ->
                return failure(
                    3,
                    rawRef,
                    "usage error: --kind ${options.kind.flag} is not supported for usages yet " +
                        "(type hierarchy: jdx hierarchy, implementors: jdx implementors)",
                )
            // T-075: NEW/THROW/ANNOTATION are live (graph enrichment over the
            // T-029 vocabulary + ClassInfo metadata). `--context N` (issue #10)
            // slices paired sources around LineNumberTable sites.
            // `--where` (issue #26) filters annotation rows by element values.
            // Annotation-use spelling `@Fqn(k=v)` peels into the type ref +
            // where clauses below (issue #26 shortcut).
            else -> Unit
        }
        // Issue #26 shortcut: `@Deprecated(forRemoval=true)` peels into a type
        // ref + where clauses. Only `--kind annotation` accepts this spelling;
        // a leading `@` without that kind is a usage error (never guess).
        val peeled = peelAnnotationUseQuery(rawRef)
        if (peeled != null && options.kind != UsageKindFilter.ANNOTATION) {
            return failure(
                3,
                rawRef,
                "usage error: annotation-use spelling '$rawRef' requires --kind annotation " +
                    "(issue #26 — e.g. jdx usages '$rawRef' --kind annotation)",
            )
        }
        if (peeled != null && peeled.isFailure) {
            return failure(3, rawRef, peeled.exceptionOrNull()!!.message!!)
        }
        val annotationUse = peeled?.getOrThrow()
        val effectiveRef = annotationUse?.typeRef ?: rawRef
        val effectiveWhere = (annotationUse?.where ?: emptyList()) + options.where
        val parsed = SymbolRefParser.parse(effectiveRef)
        if (parsed is SymbolRefParseResult.Failure) {
            return failure(
                3,
                rawRef,
                "usage error: invalid reference '$effectiveRef': ${parsed.message} at column ${parsed.position}",
            )
        }
        val ref = (parsed as SymbolRefParseResult.Ok).ref
        if (ref is PackageSymbolRef || ref is ModuleSymbolRef) {
            return failure(3, rawRef, "usage error: usages takes a type or member reference, got '$rawRef'")
        }
        val coordinate = (ref as? MemberSymbolRef)?.coordinate ?: (ref as? TypeSymbolRef)?.coordinate
        if (roots.jarSpecs.isEmpty() && !roots.includeJdk && coordinate == null) {
            return failure(
                4,
                rawRef,
                "no workspace: no --jars given, no workspace selected (-w <name>, " +
                    "JDX_WORKSPACE, jdx ws use) and --no-jdk set " +
                    "(pass --jars <path>, select a workspace, or drop --no-jdk)",
            )
        }
        // A `g:a:v/` prefix scopes the query to one artifact (T-019): its jar
        // reads first (shadowing order), and candidates match inside it only —
        // while the scan still covers the full workspace behind it.
        var scopedRoots = roots
        var candidateScope: Set<String>? = null
        if (coordinate != null) {
            val coordText = "${coordinate.group}:${coordinate.artifact}:${coordinate.version}"
            val outcome = try {
                roots.mavenResolve(coordText, roots.allowFetch)
            } catch (e: Exception) {
                return failure(
                    6,
                    rawRef,
                    "internal error: coordinate resolution failed: ${e.message ?: e.javaClass.simpleName}",
                )
            }
            val artifact = when (outcome) {
                is MavenResolver.Outcome.Resolved -> outcome.artifact
                is MavenResolver.Outcome.Unresolved ->
                    return failure(5, rawRef, "artifact read error: ${outcome.message}")
            }
            val binarySpec = artifact.binaryJar.toString()
            val scope = try {
                ArtifactLoader.open(artifact.binaryJar, release = roots.release).use { root -> root.classEntryPaths().map(::entryToBinary).toSet() }
            } catch (e: ArtifactReadException) {
                return failure(5, rawRef, e.message ?: "artifact read error")
            } catch (e: Exception) {
                return caught(rawRef, e)
            }
            scopedRoots = roots.copy(jarSpecs = listOf(binarySpec) + roots.jarSpecs)
            candidateScope = scope
        }
        val effectiveOptions = options.copy(where = effectiveWhere)
        return try {
            executeUsages(ref, rawRef, scopedRoots, effectiveOptions, candidateScope)
        } catch (e: ArtifactReadException) {
            failure(5, rawRef, e.message ?: "artifact read error")
        } catch (e: Exception) {
            caught(rawRef, e)
        }
    }

    /**
     * Serves `usages <symbol>`: resolves the target type from bytecode (D-009),
     * then scans every class in every open root with the T-029 extractor.
     * Unreadable classes warn once each ([WarningCode.CORRUPT_CLASS]) and are
     * skipped — one bad entry never aborts the scan (D-017).
     */
    private fun executeUsages(
        ref: SymbolRef,
        rawRef: String,
        roots: RootsSpec,
        options: UsageOptions,
        candidateScope: Set<String>? = null,
    ): ServiceOutcome {
        val declaring = when (ref) {
            is MemberSymbolRef -> ref.declaringType as? TypeName.ClassType
            is TypeSymbolRef -> ref.type as? TypeName.ClassType
            else -> null
        } ?: return failure(3, rawRef, "usage error: usages takes a type or member reference, got '$rawRef'")
        val opened = openRoots(roots)
        try {
            val binariesByRoot = opened.map { it.root.classEntryPaths().map(::entryToBinary).toSet() }
            val providers = mutableMapOf<String, MutableList<Int>>()
            binariesByRoot.forEachIndexed { index, binaries ->
                for (binary in binaries) providers.getOrPut(binary) { mutableListOf() }.add(index)
            }
            val allBinaries = providers.keys

            val candidates = matchCandidates(declaring, candidateScope ?: allBinaries)
            if (candidates.isEmpty()) {
                val suggestions = suggestSimilar(declaring.simpleName, allBinaries)
                return ServiceOutcome.Failure(ErrorResult.notFound(rawRef, suggestions, detail = gameJarHint(declaring.packageName, roots.extraWarnings)))
            }
            if (candidates.size > 1) {
                return ServiceOutcome.Failure(ErrorResult.ambiguous(rawRef, candidates))
            }
            val binary = candidates.single()
            val winner = providers.getValue(binary).first()

            val warnings = mutableListOf<Warning>()
            warnings.addAll(roots.extraWarnings)
            for (open in opened) warnings.addAll(open.root.warnings)
            val extraProviders = providers.getValue(binary).drop(1)
            if (extraProviders.isNotEmpty()) {
                val names = listOf(winner).plus(extraProviders).map { rootLabel(opened[it], binary) }
                warnings.add(
                    Warning(
                        code = WarningCode.DUPLICATE_FQN,
                        message = "$binary is provided by ${names.joinToString(", ")}; " +
                            "showing ${names.first()} (classpath order)",
                        subject = binary,
                    ),
                )
            }

            val workspace = Workspace(opened, providers, warnings)
            val target = workspace.load(binary)
            if (target == null) {
                return failure(
                    5,
                    rawRef,
                    "artifact read error: $binary in ${rootLabel(opened[winner], binary)} cannot be parsed",
                )
            }

            // The target member set is structural (D-009): a member proven
            // absent from bytecode reports did-you-mean instead of scanning.
            // Member-only refs are overload-blind by design (D-042 §5) — every
            // overload's edges count — and narrow to one overload only when
            // the ref carries a parameter list.
            val memberName: String?
            // Issue #212: the type that declares the queried member — the
            // queried type itself, or the supertype it inherits it from.
            var memberDeclaringOwner: String = binary
            val memberDescriptors: Set<String>?
            val wantFieldEdges: Boolean
            val canonicalTarget: String
            if (ref is MemberSymbolRef) {
                if (ref.name == "<clinit>") {
                    return failure(3, rawRef, "usage error: static initialisers have no usages to show: '$rawRef'")
                }
                val declaredMatches = matchBytecodeMembers(target, ref, workspace = workspace)
                // Issue #212: a member the type only inherits resolves through
                // its declaring supertype (what `members` lists as inherited).
                val inherited = if (declaredMatches.isEmpty()) findInheritedMember(target, ref, workspace) else null
                val matches = if (declaredMatches.isNotEmpty()) declaredMatches else inherited?.second.orEmpty()
                if (matches.isEmpty()) {
                    return ServiceOutcome.Failure(
                        ErrorResult.notFound(rawRef, suggestSimilarMember(target, ref.name)),
                    )
                }
                memberDeclaringOwner = inherited?.first?.name?.binaryName ?: binary
                memberName = ref.name
                memberDescriptors = if (ref.parameterTypes != null) {
                    matches.filterIsInstance<BytecodeMember.Method>()
                        .map { it.info.descriptor.descriptor }.toSet()
                } else {
                    null
                }
                wantFieldEdges = ref.parameterTypes == null && ref.returnType == null
                canonicalTarget = SymbolRefPrinter.print(MemberSymbolRef(target.name, ref.name))
            } else {
                memberName = null
                memberDescriptors = null
                wantFieldEdges = true
                canonicalTarget = binary
            }

            // T-075 graph enrichment (D-053): `new` is a filtered view over
            // the T-029 vocabulary (METHOD_CALL to `<init>`); `throw` reads
            // `throws` declarations (declaration-level, not `ATHROW` sites —
            // the extractor deliberately skips `ATHROW`/data-flow; site
            // attribution is deferred to future `jdx flow` work) and
            // `annotation` reads annotation uses from ClassInfo metadata over
            // the same live-roots scan. `all`
            // is edges plus the two metadata kinds (constructors stay under
            // their `call`/`ref` rows there, so nothing double-counts).
            // Metadata kinds are type-level: a member ref with `throw` or
            // `annotation` scans nothing and reports no usages (exit 1).
            val isTypeQuery = ref is TypeSymbolRef
            val edgeKinds: Set<ReferenceKind>
            var newOnly = false
            var wantThrows = false
            var wantSites = false
            var wantAnnotations = false
            when (options.kind) {
                UsageKindFilter.ALL -> {
                    edgeKinds = ReferenceKind.entries.toSet()
                    wantThrows = isTypeQuery
                    wantAnnotations = isTypeQuery
                }
                UsageKindFilter.CALL -> edgeKinds = setOf(ReferenceKind.METHOD_CALL)
                UsageKindFilter.READ -> edgeKinds = setOf(ReferenceKind.FIELD_READ)
                UsageKindFilter.WRITE -> edgeKinds = setOf(ReferenceKind.FIELD_WRITE)
                UsageKindFilter.REF -> edgeKinds = setOf(ReferenceKind.TYPE_REFERENCE)
                UsageKindFilter.NEW -> {
                    edgeKinds = setOf(ReferenceKind.METHOD_CALL)
                    newOnly = true
                }
                UsageKindFilter.THROW -> {
                    edgeKinds = emptySet()
                    // Issue #313: --sites swaps throws declarations for athrow sites.
                    wantThrows = isTypeQuery && !options.sites
                    wantSites = isTypeQuery && options.sites
                }
                UsageKindFilter.ANNOTATION -> {
                    edgeKinds = emptySet()
                    wantAnnotations = isTypeQuery
                }
                // impl/override exit 3 in usages() before any scan reaches here.
                else -> return failure(3, rawRef, "usage error: --kind ${options.kind.flag} is not supported yet")
            }

            // Pending rows keep just enough provenance to attach `--context`
            // snippets after `--limit` truncation (only the shown prefix is
            // sourced — same pattern as samples).
            val pending = mutableListOf<PendingUsage>()
            val reported = mutableSetOf<String>()
            // Issue #212: per (owner, member, descriptor) — does an edge naming a
            // subtype resolve to the queried member through [binary]?
            val resolvesCache = mutableMapOf<Triple<String, String, String?>, Boolean>()
            val inheritedOwnerResolves = { owner: String, name: String, descriptor: String? ->
                resolvesCache.getOrPut(Triple(owner, name, descriptor)) {
                    val ownerInfo = workspace.load(owner)
                    ownerInfo != null &&
                        resolutionOrder(ownerInfo, workspace).any { it.name.binaryName == binary } &&
                        declaringOwnerOf(owner, name, descriptor, workspace) == memberDeclaringOwner
                }
            }
            // Issue #211: annotation uses of the target that `--where` dropped,
            // so an empty result can say "found, but none matched".
            val whereFiltered = intArrayOf(0)
            // Issue #26: annotation-element defaults from the resolved
            // annotation type fill omitted bytecode values for `--where`
            // matching only (renderUse stays explicit-values).
            val annotationDefaults = if (wantAnnotations && options.where.isNotEmpty()) {
                target.annotationElementDefaults()
            } else {
                emptyMap()
            }
            val edgeCache = activeEdgeCache()
            val useIndexedEdges = edgeCache != null && !wantSites &&
                (edgeKinds.isNotEmpty() || wantThrows || wantAnnotations)
            // Issue #269: for a member query, inherited call sites (issue #212) can name
            // any subtype of [binary], so widen the indexed target set with SupertypeCache.
            // The live scan loads every owner a matching edge names, and warns when one (or
            // a supertype) cannot be loaded; those owners stay in the set so it warns too.
            val indexedTargetOwners: Set<String> = when {
                !useIndexedEdges || edgeKinds.isEmpty() -> emptySet()
                memberName == null -> setOf(binary)
                else -> classTables(opened)?.let { possibleSubtypes(binary, it, providers) }.orEmpty() + binary
            }
            fun processEdge(edge: ReferenceEdge, label: String, rootIndex: Int) {
                if (edge.toOwner != binary) {
                    // Issue #212: `sub.inheritedMember()` compiles to an
                    // edge naming the subtype — it still resolves to
                    // this declaration when nothing in between
                    // redeclares it.
                    if (memberName == null || edge.toMember != memberName) return
                    if (!inheritedOwnerResolves(edge.toOwner, memberName, edge.toDescriptor)) return
                }
                if (edge.kind !in edgeKinds) return
                if (newOnly && edge.toMember != "<init>") return
                if (memberName != null) {
                    if (edge.toMember != memberName) return
                    val edgeDescriptor = edge.toDescriptor
                    if (memberDescriptors != null) {
                        if (edgeDescriptor == null || edgeDescriptor !in memberDescriptors) return
                    } else if (!wantFieldEdges && edgeDescriptor != null && !edgeDescriptor.startsWith("(")) {
                        // A return-qualified ref names a method, never a field.
                        return
                    }
                }
                pending.add(
                    PendingUsage(
                        hit = UsageHit(
                            fromRef = canonicalFromRef(edge.fromClass, edge.fromMember, edge.fromDescriptor),
                            artifact = label,
                            kind = if (newOnly) "new" else usageKindWord(edge.kind),
                            targetRef = edgeTargetRef(edge),
                            file = edge.sourceFile,
                            line = edge.line,
                        ),
                        fromClass = edge.fromClass,
                        rootIndex = rootIndex,
                    ),
                )
            }
            // Issue #326: [excludedOnly] re-runs the same scan over just the
            // artifacts `--exclude` dropped, so an empty answer can say the
            // target resolved and its rows sit in excluded jars.
            fun scanRoots(excludedOnly: Boolean) {
                opened.forEachIndexed { rootIndex, open ->
                    val includeEntry: (String) -> Boolean = { fromBinary ->
                        // T-012 reports the JDK module as the artifact (e.g.
                        // `java.base`) — per entry, since one `jrt:/` root spans
                        // many modules.
                        val label = rootLabel(open, fromBinary)
                        matchesArtifactFilter(options.inArtifact, label) &&
                            if (excludedOnly) {
                                options.exclude != null && matchesArtifactFilter(options.exclude, label)
                            } else {
                                options.exclude == null || !matchesArtifactFilter(options.exclude, label)
                            }
                    }
                    val key = if (useIndexedEdges) edgeCache.keyFor(open.root, open.release) else null
                    if (useIndexedEdges && key != null) {
                        edgeCache.lookupTargets(
                            root = open.root,
                            key = key,
                            targetOwners = indexedTargetOwners,
                            metaTarget = binary,
                            wantThrows = wantThrows,
                            wantAnnotations = wantAnnotations,
                            visitUnreadable = { entry, detail ->
                                val fromBinary = entryToBinary(entry)
                                if (includeEntry(fromBinary) && reported.add(fromBinary)) {
                                    warnings.add(corruptClassWarning(fromBinary, open, detail))
                                }
                            },
                            visitEdge = { entry, edge ->
                                val fromBinary = entryToBinary(entry)
                                if (includeEntry(fromBinary)) {
                                    processEdge(edge, rootLabel(open, fromBinary), rootIndex)
                                }
                            },
                            visitMetaWarning = { entry, warning ->
                                val fromBinary = entryToBinary(entry)
                                if (includeEntry(fromBinary) && reported.add(fromBinary)) {
                                    warnings.add(warning)
                                }
                            },
                            visitMetaCandidate = { entry, preloadedBytes ->
                                val fromBinary = entryToBinary(entry)
                                if (includeEntry(fromBinary)) {
                                    val bytes = preloadedBytes ?: try {
                                        open.root.openClass(entry).use { it.readBytes() }
                                    } catch (e: Exception) {
                                        if (reported.add(fromBinary)) {
                                            warnings.add(
                                                corruptClassWarning(
                                                    fromBinary,
                                                    open,
                                                    e.message ?: e.javaClass.simpleName,
                                                ),
                                            )
                                        }
                                        null
                                    }
                                    if (bytes != null) {
                                        val label = rootLabel(open, fromBinary)
                                        val metaHits = mutableListOf<UsageHit>()
                                        collectMetadataUsages(
                                            bytes, fromBinary, label, binary, wantThrows, wantAnnotations,
                                            options.where, annotationDefaults, reported, warnings, metaHits,
                                            whereFiltered,
                                        )
                                        for (hit in metaHits) pending.add(PendingUsage(hit = hit))
                                    }
                                }
                            },
                        )
                    } else {
                        scanClassEdges(
                            open,
                            cache = null,
                            needEdges = edgeKinds.isNotEmpty(),
                            needBytes = wantThrows || wantAnnotations || wantSites,
                            include = includeEntry,
                            unreadable = { fromBinary, detail ->
                                if (reported.add(fromBinary)) warnings.add(corruptClassWarning(fromBinary, open, detail))
                            },
                        ) { fromBinary, bytes, edges ->
                            val label = rootLabel(open, fromBinary)
                            for (edge in edges) {
                                processEdge(edge, label, rootIndex)
                            }
                            if (bytes != null) {
                                val metaHits = mutableListOf<UsageHit>()
                                collectMetadataUsages(
                                    bytes, fromBinary, label, binary, wantThrows, wantAnnotations,
                                    options.where, annotationDefaults, reported, warnings, metaHits,
                                    whereFiltered,
                                )
                                for (hit in metaHits) pending.add(PendingUsage(hit = hit))
                                if (wantSites) {
                                    for (hit in throwSiteHits(bytes, fromBinary, label, binary)) {
                                        pending.add(
                                            PendingUsage(hit = hit, fromClass = fromBinary, rootIndex = rootIndex),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            scanRoots(excludedOnly = false)

            // T-031 source-dir scan (D-010), issue #182: textual whole-word
            // mentions, classified best-effort from the line (call / read /
            // write / new / ref), so `--kind call|read|write|new` keeps the
            // source rows whose kind matches. `--kind ref` keeps only rows
            // that stay `ref`. Missing dirs fail (exit 5, like missing
            // `--jars`); unreadable files read as no mentions inside the
            // scanner (never abort the scan).
            val sourceKinds: Set<String> = when (options.kind) {
                UsageKindFilter.ALL -> setOf("call", "read", "write", "new", "ref")
                UsageKindFilter.CALL -> setOf("call")
                UsageKindFilter.READ -> setOf("read")
                UsageKindFilter.WRITE -> setOf("write")
                UsageKindFilter.NEW -> setOf("new")
                UsageKindFilter.REF -> setOf("ref")
                else -> emptySet()
            }
            if (sourceKinds.isNotEmpty()) {
                val memberQuery = memberName != null && memberName != "<init>"
                val wanted = if (memberName != null && memberQuery) memberName else declaring.simpleName
                val seenDirs = LinkedHashSet<String>()
                for (spec in roots.srcSpecs) {
                    val dir = java.nio.file.Paths.get(expandUser(spec, System.getProperty("user.home", "")))
                    if (!java.nio.file.Files.isDirectory(dir)) {
                        return failure(5, rawRef, "artifact read error: source dir '$spec' does not exist or is not a directory")
                    }
                    val key = runCatching { dir.toAbsolutePath().normalize().toString() }.getOrElse { spec }
                    if (!seenDirs.add(key)) continue
                    val label = dir.fileName?.toString() ?: spec
                    if (!matchesArtifactFilter(options.inArtifact, label) ||
                        (options.exclude != null && matchesArtifactFilter(options.exclude, label))
                    ) {
                        continue
                    }
                    for (mention in dev.jdx.index.usages.SourceUsages.scanSourceDir(dir, wanted, memberQuery)) {
                        if (mention.kind !in sourceKinds) continue
                        pending.add(
                            PendingUsage(
                                hit = UsageHit(
                                    fromRef = "${mention.relativePath}:${mention.line}",
                                    artifact = label,
                                    kind = mention.kind,
                                    targetRef = canonicalTarget,
                                ),
                                srcDir = dir,
                            ),
                        )
                    }
                }
            }

            if (pending.isEmpty()) {
                val filtered = whereFiltered[0]
                val detail = if (filtered > 0 && options.where.isNotEmpty()) {
                    // Issue #211: the annotation is used — the filter emptied it.
                    val clauses = options.where.joinToString(" ") { "--where ${it.key}=${it.value}" }
                    val noun = if (filtered == 1) "element carries" else "elements carry"
                    "$filtered annotated $noun '@$canonicalTarget' but none match $clauses " +
                        "(drop --where to list them with their values)"
                } else {
                    excludedUsagesDetail(canonicalTarget, options) { scanRoots(excludedOnly = true); pending }
                        ?: "no usages of '$canonicalTarget' in the workspace"
                }
                return ServiceOutcome.Failure(
                    ErrorResult.notFound(rawRef, emptyList(), detail = detail, targetResolved = true),
                )
            }
            val sorted = pending.sortedWith(
                compareBy(
                    { it.hit.artifact },
                    { it.hit.fromRef },
                    { it.hit.kind },
                    { it.hit.targetRef },
                    { it.hit.annotation ?: "" },
                ),
            )
            val plainHits = sorted.map { it.hit }
            val listing = buildUsageListing(
                query = rawRef,
                targetRef = canonicalTarget,
                hits = plainHits,
                limit = options.limit,
                warnings = warnings.sortedBy { it.code },
                showTargets = ref is TypeSymbolRef,
            )
            if (options.contextLines == 0) {
                return ServiceOutcome.UsageList(listing)
            }
            val sourceCache = mutableMapOf<Int, dev.jdx.sources.SourceRoot?>()
            try {
                val withSnippets = listing.hits.mapIndexed { index, hit ->
                    val pendingHit = sorted[index]
                    val snippet = usageContextSnippet(
                        hit = hit,
                        fromClass = pendingHit.fromClass,
                        rootIndex = pendingHit.rootIndex,
                        srcDir = pendingHit.srcDir,
                        contextLines = options.contextLines,
                        opened = opened,
                        sourceCache = sourceCache,
                    )
                    if (snippet == null) hit else hit.copy(snippet = snippet)
                }
                return ServiceOutcome.UsageList(listing.copy(hits = withSnippets))
            } finally {
                sourceCache.values.forEach { root -> runCatching { root?.close() } }
            }
        } finally {
            opened.forEach { it.root.close() }
        }
    }

    /**
     * Options for `annotated` (issue #26 dedicated command): always
     * `--kind annotation` under the hood. [where] AND-merges with any
     * recipe-supplied clauses from [resolveAnnotatedQuery].
     */
    public data class AnnotatedOptions(
        public val inArtifact: String? = null,
        public val exclude: String? = null,
        public val limit: Int = DEFAULT_USAGES_LIMIT,
        public val contextLines: Int = 0,
        public val where: List<AnnotationWhere> = emptyList(),
    )

    /**
     * Answers `annotated <query>`: every class/member carrying the named
     * annotation across the workspace's roots (issue #26 dedicated command).
     *
     * Thin over [usages] with [UsageKindFilter.ANNOTATION]: recipes
     * (`deprecated`, `forRemoval`, `test`, `bean`, …) expand first via
     * [resolveAnnotatedQuery]; annotation-use spelling and bare types then
     * follow the same peel / resolve path as `usages --kind annotation`.
     * The listing shape is identical so text/JSON goldens stay shared.
     */
    public fun annotated(
        rawRef: String,
        roots: RootsSpec,
        options: AnnotatedOptions = AnnotatedOptions(),
    ): ServiceOutcome {
        if (options.limit < 0) {
            return failure(3, rawRef, "usage error: --limit must be >= 0, got ${options.limit}")
        }
        if (options.contextLines < 0) {
            return failure(3, rawRef, "usage error: --context must be >= 0, got ${options.contextLines}")
        }
        val resolved = resolveAnnotatedQuery(rawRef)
        return usages(
            resolved.query,
            roots,
            UsageOptions(
                kind = UsageKindFilter.ANNOTATION,
                inArtifact = options.inArtifact,
                exclude = options.exclude,
                limit = options.limit,
                contextLines = options.contextLines,
                where = resolved.recipeWhere + options.where,
            ),
        )
    }

    /**
     * The kind word an edge renders as: `call` (method invocation), `read` /
     * `write` (field access), `ref` (any other mention of the type —
     * `checkcast`, `instanceof`, class constants). Constructor invocations
     * render as `new` only under `--kind new` (a filtered view, T-075); under
     * `all` they keep their `call` row plus the `NEW` instruction's `ref`
     * row, so nothing double-counts. The D-042 vocabulary.
     */
    private fun usageKindWord(kind: ReferenceKind): String = when (kind) {
        ReferenceKind.METHOD_CALL -> "call"
        ReferenceKind.FIELD_READ -> "read"
        ReferenceKind.FIELD_WRITE -> "write"
        ReferenceKind.TYPE_REFERENCE -> "ref"
    }

    /**
     * Collects the T-075 metadata hits for one class file: `throw` rows for
     * every method whose `throws` declares [targetBinary] (declaration-level,
     * not `ATHROW` sites — the extractor deliberately skips `ATHROW` since
     * attributing the thrown type needs data-flow; site attribution is
     * deferred to future `jdx flow` work), `annotation` rows
     * for the class and each member annotated with it. One row per declaring
     * method / annotated element, kind-led like the edge rows. [where]
     * (issue #26) keeps only annotation uses whose values match every clause
     * (structured [dev.jdx.core.model.AnnotationValue] AST when present,
     * else rendered map); [annotationDefaults] fills elements omitted in
     * bytecode from the annotation type's `AnnotationDefault`s. Matching
     * rows carry [UsageHit.annotation] (explicit values only); uses of the
     * target that [where] rejects bump [whereFiltered] (issue #211). Never throws:
     * unparseable bytes warn once via [reported] and read as no hits (D-017).
     */
    private fun collectMetadataUsages(
        bytes: ByteArray,
        fromBinary: String,
        label: String,
        targetBinary: String,
        wantThrows: Boolean,
        wantAnnotations: Boolean,
        where: List<AnnotationWhere>,
        annotationDefaults: Map<String, String>,
        reported: MutableSet<String>,
        warnings: MutableList<Warning>,
        hits: MutableList<UsageHit>,
        whereFiltered: IntArray? = null,
    ) {
        val info = when (val read = AsmClassReader.read(bytes, fromBinary)) {
            is ClassReadResult.Ok -> read.info
            is ClassReadResult.UnsupportedVersion -> {
                if (reported.add(fromBinary)) warnings.add(read.warning.copy(subject = fromBinary))
                return
            }
            is ClassReadResult.Corrupt -> {
                if (reported.add(fromBinary)) warnings.add(read.warning.copy(subject = fromBinary))
                return
            }
        }
        // The target itself never reports itself: `throws Foo` on Foo's own
        // method or `@Foo` on Foo is a declaration, not a usage.
        val hostBinary = info.name.binaryName
        if (hostBinary == targetBinary) return
        val canonicalTarget = targetBinary
        if (wantThrows) {
            for (method in info.methods) {
                if (method.throwsTypes.any { (it as? TypeName.ClassType)?.binaryName == targetBinary }) {
                    hits.add(
                        UsageHit(
                            fromRef = SymbolRefPrinter.print(
                                MemberSymbolRef(
                                    declaringType = info.name,
                                    name = method.name,
                                    parameterTypes = method.descriptor.parameters,
                                ),
                            ),
                            artifact = label,
                            kind = "throw",
                            targetRef = canonicalTarget,
                        ),
                    )
                }
            }
        }
        if (wantAnnotations) {
            fun matching(annotations: List<AnnotationInfo>): List<AnnotationInfo> =
                annotations.filter { annotation ->
                    if ((annotation.type as? TypeName.ClassType)?.binaryName != targetBinary) {
                        false
                    } else if (annotation.matchesWhere(where, annotationDefaults)) {
                        true
                    } else {
                        if (whereFiltered != null) whereFiltered[0]++
                        false
                    }
                }
            for (annotation in matching(info.annotations)) {
                hits.add(
                    UsageHit(
                        fromRef = hostBinary,
                        artifact = label,
                        kind = "annotation",
                        targetRef = canonicalTarget,
                        annotation = annotation.renderUse(),
                    ),
                )
            }
            for (member in info.members) {
                for (annotation in matching(member.annotations)) {
                    val fromRef = when (member) {
                        is MethodInfo -> SymbolRefPrinter.print(
                            MemberSymbolRef(
                                declaringType = info.name,
                                name = member.name,
                                parameterTypes = member.descriptor.parameters,
                            ),
                        )
                        else -> "$hostBinary#${member.name}"
                    }
                    hits.add(
                        UsageHit(
                            fromRef = fromRef,
                            artifact = label,
                            kind = "annotation",
                            targetRef = canonicalTarget,
                            annotation = annotation.renderUse(),
                        ),
                    )
                }
            }
        }
    }

    /**
     * Renders a call site as `Binary#member(params)`: the erased descriptor
     * parses back to parameter types (pure string work, never throws — hostile
     * bytes yield the bare `Binary#member` instead of a failure).
     */
    private fun canonicalFromRef(fromClass: String, fromMember: String, fromDescriptor: String): String {
        val declaring = runCatching { typeNameFromBinaryName(fromClass) }.getOrNull()
            as? TypeName.ClassType ?: return "$fromClass#$fromMember"
        val parameters = (JvmDescriptor.parse(fromDescriptor) as? JvmDescriptor.Method)?.parameters
            ?: return "$fromClass#$fromMember"
        return SymbolRefPrinter.print(
            MemberSymbolRef(declaringType = declaring, name = fromMember, parameterTypes = parameters),
        )
    }

    /**
     * Renders the touched member as `Owner#member(params)`: fields print bare
     * (`Owner#name`), methods with their erased parameter list, pure type
     * edges as the bare owner. Descriptors arrive from class files we do not
     * control, so anything unparseable degrades to the bare member — never a
     * throw (fault injection, TESTING.md §7).
     */
    private fun edgeTargetRef(edge: ReferenceEdge): String {
        val member = edge.toMember ?: return edge.toOwner
        val descriptor = edge.toDescriptor
        if (descriptor == null || !descriptor.startsWith("(")) return "${edge.toOwner}#$member"
        val declaring = runCatching { typeNameFromBinaryName(edge.toOwner) }.getOrNull()
            as? TypeName.ClassType ?: return "${edge.toOwner}#$member"
        val parameters = (JvmDescriptor.parse(descriptor) as? JvmDescriptor.Method)?.parameters
            ?: return "${edge.toOwner}#$member"
        return SymbolRefPrinter.print(
            MemberSymbolRef(declaringType = declaring, name = member, parameterTypes = parameters),
        )
    }

    // -- hierarchy (T-032) ------------------------------------------------------

    /**
     * Options for `hierarchy`/`implementors`: which directions to show and how
     * much of the workspace to cover. [depth] caps transitive levels (1 =
     * direct supertypes/subtypes only); [directOnly] is `--direct`, spelled
     * separately so `implementors --direct` reads naturally. [inArtifact] and
     * [exclude] scope the downward workspace scan by artifact label (jar file
     * names, class-dir names, JDK module names); the upward lineage always
     * shows — it is the type's own ancestry, not a workspace search.
     */
    public data class HierarchyOptions(
        public val up: Boolean = true,
        public val down: Boolean = true,
        public val directOnly: Boolean = false,
        public val depth: Int = Int.MAX_VALUE,
        public val inArtifact: String? = null,
        public val exclude: String? = null,
        public val limit: Int = DEFAULT_HIERARCHY_LIMIT,
    )

    /**
     * Answers `hierarchy <type>`: supertypes upward and subtypes downward.
     *
     * Live-roots scan (D-043 precedent): the upward chain walks lazily-loaded
     * supertypes and the downward scan parses every class in every open root
     * with ASM — no persistent index read yet (indexed acceleration lands with
     * the daemon/`jdx index` work). Structure is bytecode-authoritative
     * (D-009): the target resolves with the T-011 machinery before any scan,
     * so a typo reports did-you-mean instead of an empty answer.
     */
    public fun hierarchy(
        rawRef: String,
        roots: RootsSpec,
        options: HierarchyOptions = HierarchyOptions(),
    ): ServiceOutcome {
        if (options.limit < 0) {
            return failure(3, rawRef, "usage error: --limit must be >= 0, got ${options.limit}")
        }
        if (options.depth < 1) {
            return failure(3, rawRef, "usage error: --depth must be >= 1, got ${options.depth}")
        }
        if (!options.up && !options.down) {
            return failure(3, rawRef, "usage error: select --up and/or --down (both off shows nothing)")
        }
        val parsed = SymbolRefParser.parse(rawRef)
        if (parsed is SymbolRefParseResult.Failure) {
            return failure(
                3,
                rawRef,
                "usage error: invalid reference '$rawRef': ${parsed.message} at column ${parsed.position}",
            )
        }
        val ref = (parsed as SymbolRefParseResult.Ok).ref
        if (ref is MemberSymbolRef) {
            return failure(3, rawRef, "usage error: hierarchy takes a type reference, got '$rawRef'")
        }
        if (ref is PackageSymbolRef || ref is ModuleSymbolRef) {
            return failure(3, rawRef, "usage error: hierarchy takes a type reference, got '$rawRef'")
        }
        val coordinate = (ref as? TypeSymbolRef)?.coordinate
        if (roots.jarSpecs.isEmpty() && !roots.includeJdk && coordinate == null) {
            return failure(
                4,
                rawRef,
                "no workspace: no --jars given, no workspace selected (-w <name>, " +
                    "JDX_WORKSPACE, jdx ws use) and --no-jdk set " +
                    "(pass --jars <path>, select a workspace, or drop --no-jdk)",
            )
        }
        // A `g:a:v/` prefix scopes the query to one artifact (T-019): its jar
        // reads first (shadowing order), and candidates match inside it only —
        // while the downward scan still covers the full workspace behind it.
        var scopedRoots = roots
        var candidateScope: Set<String>? = null
        if (coordinate != null) {
            val coordText = "${coordinate.group}:${coordinate.artifact}:${coordinate.version}"
            val outcome = try {
                roots.mavenResolve(coordText, roots.allowFetch)
            } catch (e: Exception) {
                return failure(
                    6,
                    rawRef,
                    "internal error: coordinate resolution failed: ${e.message ?: e.javaClass.simpleName}",
                )
            }
            val artifact = when (outcome) {
                is MavenResolver.Outcome.Resolved -> outcome.artifact
                is MavenResolver.Outcome.Unresolved ->
                    return failure(5, rawRef, "artifact read error: ${outcome.message}")
            }
            val binarySpec = artifact.binaryJar.toString()
            val scope = try {
                ArtifactLoader.open(artifact.binaryJar, release = roots.release).use { root -> root.classEntryPaths().map(::entryToBinary).toSet() }
            } catch (e: ArtifactReadException) {
                return failure(5, rawRef, e.message ?: "artifact read error")
            } catch (e: Exception) {
                return caught(rawRef, e)
            }
            scopedRoots = roots.copy(jarSpecs = listOf(binarySpec) + roots.jarSpecs)
            candidateScope = scope
        }
        return try {
            executeHierarchy(ref, rawRef, scopedRoots, options, candidateScope)
        } catch (e: ArtifactReadException) {
            failure(5, rawRef, e.message ?: "artifact read error")
        } catch (e: Exception) {
            caught(rawRef, e)
        }
    }

    /**
     * Serves `hierarchy <type>`: resolves the target type from bytecode
     * (D-009), walks its supertype chain upward through lazily-loaded parents
     * and scans every distinct workspace class once for transitive subtypes
     * downward. Unreadable classes warn once each ([WarningCode.CORRUPT_CLASS])
     * and are skipped — one bad entry never aborts the scan (D-017).
     */
    private fun executeHierarchy(
        ref: SymbolRef,
        rawRef: String,
        roots: RootsSpec,
        options: HierarchyOptions,
        candidateScope: Set<String>? = null,
    ): ServiceOutcome {
        val declaring = (ref as? TypeSymbolRef)?.type as? TypeName.ClassType
            ?: return failure(3, rawRef, "usage error: hierarchy takes a type reference, got '$rawRef'")
        val opened = openRoots(roots)
        try {
            val binariesByRoot = opened.map { it.root.classEntryPaths().map(::entryToBinary).toSet() }
            val providers = mutableMapOf<String, MutableList<Int>>()
            binariesByRoot.forEachIndexed { index, binaries ->
                for (binary in binaries) providers.getOrPut(binary) { mutableListOf() }.add(index)
            }
            val allBinaries = providers.keys

            val candidates = matchCandidates(declaring, candidateScope ?: allBinaries)
            if (candidates.isEmpty()) {
                val suggestions = suggestSimilar(declaring.simpleName, allBinaries)
                return ServiceOutcome.Failure(ErrorResult.notFound(rawRef, suggestions, detail = gameJarHint(declaring.packageName, roots.extraWarnings)))
            }
            if (candidates.size > 1) {
                return ServiceOutcome.Failure(ErrorResult.ambiguous(rawRef, candidates))
            }
            val binary = candidates.single()
            val winner = providers.getValue(binary).first()

            val warnings = mutableListOf<Warning>()
            warnings.addAll(roots.extraWarnings)
            for (open in opened) warnings.addAll(open.root.warnings)
            val extraProviders = providers.getValue(binary).drop(1)
            if (extraProviders.isNotEmpty()) {
                val names = listOf(winner).plus(extraProviders).map { rootLabel(opened[it], binary) }
                warnings.add(
                    Warning(
                        code = WarningCode.DUPLICATE_FQN,
                        message = "$binary is provided by ${names.joinToString(", ")}; " +
                            "showing ${names.first()} (classpath order)",
                        subject = binary,
                    ),
                )
            }

            val workspace = Workspace(opened, providers, warnings)
            val target = workspace.load(binary)
            if (target == null) {
                return failure(
                    5,
                    rawRef,
                    "artifact read error: $binary in ${rootLabel(opened[winner], binary)} cannot be parsed",
                )
            }

            val maxDepth = if (options.directOnly) 1 else options.depth
            val supertypes = if (options.up) {
                collectSupertypes(binary, target, workspace, opened, providers, maxDepth, warnings)
            } else {
                emptyList()
            }
            val classTables = if (options.down) classTables(opened) else null
            val possible = classTables?.let { possibleSubtypes(binary, it, providers) }
            val subtypes = if (options.down) {
                collectSubtypes(binary, workspace, opened, providers, options, maxDepth, possible)
            } else {
                emptyList()
            }
            // Lambdas and method references typed as this interface (issue #178): only an
            // interface can be a lambda's target, and only the downward walk lists them.
            val lambdas = if (options.down && target.kind == TypeKind.INTERFACE) {
                collectLambdas(binary, workspace, opened, providers, options, maxDepth, classTables, possible)
            } else {
                emptyList()
            }
            val listing = buildHierarchyListing(
                query = rawRef,
                targetRef = binary,
                supertypes = supertypes,
                subtypes = subtypes.sortedBy { it.binary },
                lambdas = lambdas,
                showUp = options.up,
                showDown = options.down,
                limit = options.limit,
                warnings = warnings.sortedBy { it.code },
            )
            return ServiceOutcome.Hierarchy(listing)
        } finally {
            opened.forEach { it.root.close() }
        }
    }

    /**
     * The direct supertype edges out of one class: its superclass (`extends`)
     * plus its interfaces (`implements` — or `extends` when the child is
     * itself an interface or annotation, mirroring `ClassCard`, since
     * interfaces extend their superinterfaces).
     */
    private fun directSupertypeEdges(info: ClassInfo): List<Pair<String, String>> {
        val edges = mutableListOf<Pair<String, String>>()
        (info.superclass as? TypeName.ClassType)?.let { edges.add("extends" to it.binaryName) }
        val interfaceRelation = if (info.kind == TypeKind.INTERFACE || info.kind == TypeKind.ANNOTATION) {
            "extends"
        } else {
            "implements"
        }
        for (iface in info.interfaces) {
            (iface as? TypeName.ClassType)?.let { edges.add(interfaceRelation to it.binaryName) }
        }
        return edges
    }

    /**
     * Walks the supertype chain upward, breadth-first (superclass then
     * interfaces per level, first visit wins) and cycle-safe. Rows for
     * supertypes outside the workspace still print — the edge is known from
     * the child's bytes — with a null artifact; every genuinely missing
     * supertype warns [WarningCode.UNRESOLVED_SUPERTYPE] once, except
     * `java.lang.Object` (the universal root: absent under `--no-jdk` by
     * design, with no supertypes of its own to lose).
     */
    private fun collectSupertypes(
        binary: String,
        target: ClassInfo,
        workspace: Workspace,
        opened: List<OpenRoot>,
        providers: Map<String, List<Int>>,
        maxDepth: Int,
        warnings: MutableList<Warning>,
    ): List<SupertypeEntry> {
        val entries = mutableListOf<SupertypeEntry>()
        val visited = mutableSetOf(binary)
        val warned = mutableSetOf<String>()
        val queue = ArrayDeque<Pair<ClassInfo, Int>>()
        queue.add(target to 0)
        while (queue.isNotEmpty()) {
            val (info, depth) = queue.removeFirst()
            if (depth >= maxDepth) continue
            for ((relation, parent) in directSupertypeEdges(info)) {
                if (!visited.add(parent)) continue
                val parentDepth = depth + 1
                val provider = providers[parent]?.firstOrNull()
                entries.add(
                    SupertypeEntry(
                        binary = parent,
                        relation = relation,
                        artifact = provider?.let { rootLabel(opened[it], parent) },
                        depth = parentDepth,
                    ),
                )
                if (provider == null) {
                    if (parent != OBJECT_BINARY_NAME && warned.add(parent)) {
                        warnings.add(
                            Warning(
                                code = WarningCode.UNRESOLVED_SUPERTYPE,
                                message = "$parent (a supertype of ${info.name.binaryName}) " +
                                    "is not in the workspace; the chain above it is unknown",
                                subject = parent,
                            ),
                        )
                    }
                    continue
                }
                if (parentDepth < maxDepth) {
                    workspace.load(parent)?.let { queue.add(it to parentDepth) }
                }
            }
        }
        return entries
    }

    /**
     * Scans every distinct workspace class once for transitive subtypes of
     * [binary]. Each class's supertype closure is walked breadth-first and
     * cycle-safe; the first step of the winning path becomes the row's `via`
     * note (`extends h.Middle`), null for direct children. One FQN in two
     * roots resolves to its shadowing winner (first provider) rather than
     * printing twice. [possible] is [possibleSubtypes]' pre-filter, `null` for none.
     */
    private fun collectSubtypes(
        binary: String,
        workspace: Workspace,
        opened: List<OpenRoot>,
        providers: Map<String, List<Int>>,
        options: HierarchyOptions,
        maxDepth: Int,
        possible: Set<String>?,
    ): List<SubtypeEntry> {
        val found = mutableListOf<SubtypeEntry>()
        for (candidate in providers.keys) {
            if (candidate == binary) continue
            if (possible != null && candidate !in possible) continue
            val info = workspace.load(candidate) ?: continue
            val match = findSubtypePath(candidate, info, binary, workspace, maxDepth)
            if (match is SubtypeMatch.Absent) continue
            val label = rootLabel(opened[providers.getValue(candidate).first()], candidate)
            if (!matchesArtifactFilter(options.inArtifact, label) ||
                (options.exclude != null && matchesArtifactFilter(options.exclude, label))
            ) {
                continue
            }
            found.add(SubtypeEntry(binary = candidate, artifact = label, via = (match as SubtypeMatch.Present).via))
        }
        return found
    }

    /**
     * With the opt-in index cache on: each root's [ClassRow] table by binary name, built
     * (one full read of the root) when it is not cached yet; a `null` element is a root that
     * cannot be cached. `null` when the cache is off.
     */
    private fun classTables(opened: List<OpenRoot>): List<Map<String, ClassRow>?>? {
        val edgeCache = activeEdgeCache() ?: return null
        val tables = SupertypeCache(edgeCache.dir)
        return opened.map { open ->
            edgeCache.keyFor(open.root, open.release)?.let { key ->
                runCatching { tables.rows(open.root, key) }.getOrNull()
            }
        }
    }

    /**
     * The candidates that can possibly be subtypes of [binary] (issue #242, slice of #5),
     * from the direct supertype edges in each root's [classTables] —
     * every class that reaches [binary] through them, plus every class whose edges are
     * unknown (uncacheable root, class that cannot be loaded), which keeps its live load.
     * So the result also holds every class that warns, itself or on the walk up its
     * supertypes (issues #269, #355): leaving one out would lose the warning.
     */
    private fun possibleSubtypes(
        binary: String,
        classTables: List<Map<String, ClassRow>?>,
        providers: Map<String, List<Int>>,
    ): Set<String> {
        // Direct supertypes of each candidate as its winning root declares them; null = unknown.
        fun supersOf(candidate: String): List<String>? {
            val winner = providers[candidate]?.firstOrNull() ?: return emptyList()
            return classTables[winner]?.get(candidate)?.supers
        }
        val memo = HashMap<String, Boolean>()
        fun reaches(start: String): Boolean {
            memo[start]?.let { return it }
            val visited = HashSet<String>()
            val stack = ArrayDeque(listOf(start))
            var result = false
            while (stack.isNotEmpty() && !result) {
                val current = stack.removeLast()
                if (!visited.add(current)) continue
                if (memo[current] == true) {
                    result = true
                    break
                }
                val supers = supersOf(current)
                if (supers == null) {
                    result = true // unknown edges: keep the live check
                    break
                }
                for (parent in supers) {
                    if (parent == binary) {
                        result = true
                        break
                    }
                    if (memo[parent] != false) stack.add(parent)
                }
            }
            memo[start] = result
            if (!result) visited.forEach { memo[it] = false }
            return result
        }
        return providers.keys.filterTo(HashSet()) { it != binary && reaches(it) }
    }

    /**
     * Lambdas and method references whose target type is [binary] or one of its
     * functional sub-interfaces within [maxDepth] levels (issue #178). Each
     * workspace class outside the JDK is scanned once for `invokedynamic`
     * LambdaMetafactory call sites; the JDK's own lambdas are not reported
     * (and not scanned). The capturing class is not a subtype, so these rows
     * stay out of the named list and are marked as lambda or method reference.
     *
     * With [classTables] (issue #356) a class is read only when one of its lambda interfaces
     * matches. An interface outside [possible] is no subtype and has nothing to warn about,
     * so it is not loaded either; the rest load in the order the live scan meets them.
     */
    private fun collectLambdas(
        binary: String,
        workspace: Workspace,
        opened: List<OpenRoot>,
        providers: Map<String, List<Int>>,
        options: HierarchyOptions,
        maxDepth: Int,
        classTables: List<Map<String, ClassRow>?>?,
        possible: Set<String>?,
    ): List<LambdaEntry> {
        val matchByInterface = mutableMapOf<String, SubtypeMatch>()
        fun matchOf(iface: String): SubtypeMatch = matchByInterface.getOrPut(iface) {
            // A callback typed as a sub-interface sits one level below that sub-interface,
            // so it needs one more level of depth.
            when {
                iface == binary -> SubtypeMatch.Present(null)
                maxDepth < 2 || (possible != null && iface !in possible) -> SubtypeMatch.Absent
                else -> workspace.load(iface)?.let { findSubtypePath(iface, it, binary, workspace, maxDepth - 1) }
                    ?: SubtypeMatch.Absent
            }
        }
        val found = mutableListOf<LambdaEntry>()
        for ((candidate, rootIndexes) in providers) {
            val open = opened[rootIndexes.first()]
            if (open.jrtModuleFor != null) continue
            val label = rootLabel(open, candidate)
            if (!matchesArtifactFilter(options.inArtifact, label) ||
                (options.exclude != null && matchesArtifactFilter(options.exclude, label))
            ) {
                continue
            }
            // Match every interface, not just up to the first hit: each may load and warn.
            val known = classTables?.get(rootIndexes.first())?.get(candidate)?.lambdaInterfaces
            if (known != null && known.count { matchOf(it) !is SubtypeMatch.Absent } == 0) continue
            val bytes = try {
                open.root.openClass(entryForBinary(candidate)).use { it.readBytes() }
            } catch (_: Exception) {
                continue
            }
            for (site in LambdaExtractor.extract(bytes)) {
                val iface = site.interfaceBinary
                val match = matchOf(iface)
                if (match is SubtypeMatch.Absent) continue
                found.add(
                    LambdaEntry(
                        binary = candidate,
                        artifact = label,
                        kind = site.kind,
                        host = canonicalFromRef(candidate, site.hostMember, site.hostDescriptor),
                        target = if (site.kind == LambdaExtractor.KIND_METHOD_REFERENCE) {
                            canonicalFromRef(site.implOwner, site.implName, site.implDescriptor)
                        } else {
                            null
                        },
                        asType = iface.takeIf { it != binary },
                    ),
                )
            }
        }
        // Several lambdas in one method read identically: one row with a count.
        return found
            .groupBy { listOf(it.binary, it.artifact, it.kind, it.host, it.target, it.asType) }
            .values
            .map { group -> group.first().copy(count = group.size) }
            .sortedWith(
                compareBy({ it.binary }, { it.host }, { it.kind }, { it.target ?: "" }, { it.asType ?: "" }),
            )
    }

    /**
     * Whether [candidate] is a subtype of [binary] within [maxDepth] levels:
     * [Absent], or [Present] carrying the `via` note (null for a direct
     * child, `extends h.Middle` for a transitive path's first step).
     */
    private sealed interface SubtypeMatch {
        data class Present(val via: String?) : SubtypeMatch

        data object Absent : SubtypeMatch
    }

    /**
     * Returns [SubtypeMatch.Present] when [binary] is a supertype of
     * [candidate] within [maxDepth] levels, [SubtypeMatch.Absent] otherwise.
     * Breadth-first and cycle-safe; paths through supertypes missing from the
     * workspace simply end.
     */
    private fun findSubtypePath(
        candidate: String,
        info: ClassInfo,
        binary: String,
        workspace: Workspace,
        maxDepth: Int,
    ): SubtypeMatch {
        // The direct edges first: a direct child answers without any loads.
        for ((_, parent) in directSupertypeEdges(info)) {
            if (parent == binary) return SubtypeMatch.Present(null)
        }
        if (maxDepth < 2) return SubtypeMatch.Absent
        val visited = mutableSetOf(candidate)
        // Each queued node carries the first step out of the candidate, so the
        // row can name the direct parent even on a transitive path.
        val queue = ArrayDeque<Triple<String, String, Int>>()
        for ((relation, parent) in directSupertypeEdges(info)) {
            if (visited.add(parent)) queue.add(Triple(parent, "$relation $parent", 1))
        }
        while (queue.isNotEmpty()) {
            val (current, firstStep, depth) = queue.removeFirst()
            val currentInfo = workspace.load(current) ?: continue
            for ((_, parent) in directSupertypeEdges(currentInfo)) {
                if (parent == binary) return SubtypeMatch.Present(firstStep)
                if (depth + 1 < maxDepth && visited.add(parent)) {
                    queue.add(Triple(parent, firstStep, depth + 1))
                }
            }
        }
        return SubtypeMatch.Absent
    }

    // -- callers/calls (T-033) --------------------------------------------------------

    /**
     * Options for `callers`/`calls`: how deep the transitive walk goes and how
     * much to show. [depth] counts displayed levels (1 = direct callers/callees
     * only); [inArtifact] and [exclude] scope rows by artifact label (jar file
     * names, class-dir names, JDK module names) with the D-031 glob-or-substring
     * match, mirroring `usages`/`hierarchy`; [externalOnly] (`calls` only,
     * Appendix B) prunes callees in the query target's own artifact.
     */
    public data class CallOptions(
        public val depth: Int = DEFAULT_CALLS_DEPTH,
        public val inArtifact: String? = null,
        public val exclude: String? = null,
        public val limit: Int = DEFAULT_CALLS_LIMIT,
        public val externalOnly: Boolean = false,
        /**
         * When true, `callers` matches invoke owners exactly (pre-issue-#6).
         * Default false: virtual-dispatch expansion includes call sites through
         * overrides and through declaring supertypes. `calls` ignores this —
         * callees stay the bytecode edge's named owner.
         */
        public val exact: Boolean = false,
    )

    /**
     * Answers `callers <method>`: every method calling it, transitively to
     * [CallOptions.depth].
     *
     * Live-roots scan (D-043 precedent): every class's `METHOD_CALL` edges are
     * extracted once with the T-029 [ReferenceExtractor], then the tree is
     * walked in memory — no persistent index read yet (indexed acceleration
     * lands with the daemon/`jdx index` work). Structure is
     * bytecode-authoritative (D-009): the target resolves with the T-011
     * machinery before any scan, so a typo reports did-you-mean instead of an
     * empty answer. Matching is override-aware by default (issue #6): call sites
     * through subtypes that override the method and through declaring
     * supertypes (polymorphic receivers) are included, as are call sites naming
     * a subtype that only inherits the method (issue #212); a member the
     * queried type inherits resolves through its declaring supertype.
     * [CallOptions.exact] restores exact name+descriptor matching. Constructors, static and private
     * methods stay exact. Overload-blind at the root unless the ref carries a
     * parameter list (the usages rule, D-042 §5).
     */
    public fun callers(
        rawRef: String,
        roots: RootsSpec,
        options: CallOptions = CallOptions(),
    ): ServiceOutcome =
        callGraph(rawRef, roots, options, CallDirection.CALLERS)

    /**
     * Answers `calls <method>`: every method it calls, transitively to
     * [CallOptions.depth]. Same live-roots machinery as [callers]; `--depth`
     * walks the callee tree instead of the caller tree.
     */
    public fun calls(
        rawRef: String,
        roots: RootsSpec,
        options: CallOptions = CallOptions(),
    ): ServiceOutcome =
        callGraph(rawRef, roots, options, CallDirection.CALLS)

    private fun callGraph(
        rawRef: String,
        roots: RootsSpec,
        options: CallOptions,
        direction: CallDirection,
    ): ServiceOutcome {
        if (options.limit < 0) {
            return failure(3, rawRef, "usage error: --limit must be >= 0, got ${options.limit}")
        }
        if (options.depth < 1) {
            return failure(3, rawRef, "usage error: --depth must be >= 1, got ${options.depth}")
        }
        if (options.externalOnly && direction == CallDirection.CALLERS) {
            return failure(3, rawRef, "usage error: --external-only is a calls flag (callers has no artifact to be external to)")
        }
        val parsed = SymbolRefParser.parse(rawRef)
        if (parsed is SymbolRefParseResult.Failure) {
            return failure(
                3,
                rawRef,
                "usage error: invalid reference '$rawRef': ${parsed.message} at column ${parsed.position}",
            )
        }
        val ref = (parsed as SymbolRefParseResult.Ok).ref
        if (ref is TypeSymbolRef) {
            return failure(
                3,
                rawRef,
                "usage error: ${direction.flag} takes a member reference like " +
                    "'com.example.Foo#bar()', got type '$rawRef'",
            )
        }
        if (ref is PackageSymbolRef || ref is ModuleSymbolRef) {
            return failure(3, rawRef, "usage error: ${direction.flag} takes a member reference, got '$rawRef'")
        }
        val memberRef = ref as MemberSymbolRef
        if (memberRef.name == "<clinit>" && direction == CallDirection.CALLERS) {
            return failure(3, rawRef, "usage error: static initialisers are never called: '$rawRef'")
        }
        val coordinate = memberRef.coordinate
        if (roots.jarSpecs.isEmpty() && !roots.includeJdk && coordinate == null) {
            return failure(
                4,
                rawRef,
                "no workspace: no --jars given, no workspace selected (-w <name>, " +
                    "JDX_WORKSPACE, jdx ws use) and --no-jdk set " +
                    "(pass --jars <path>, select a workspace, or drop --no-jdk)",
            )
        }
        // A `g:a:v/` prefix scopes the query to one artifact (T-019): its jar
        // reads first (shadowing order), and candidates match inside it only —
        // while the edge scan still covers the full workspace behind it.
        var scopedRoots = roots
        var candidateScope: Set<String>? = null
        if (coordinate != null) {
            val coordText = "${coordinate.group}:${coordinate.artifact}:${coordinate.version}"
            val outcome = try {
                roots.mavenResolve(coordText, roots.allowFetch)
            } catch (e: Exception) {
                return failure(
                    6,
                    rawRef,
                    "internal error: coordinate resolution failed: ${e.message ?: e.javaClass.simpleName}",
                )
            }
            val artifact = when (outcome) {
                is MavenResolver.Outcome.Resolved -> outcome.artifact
                is MavenResolver.Outcome.Unresolved ->
                    return failure(5, rawRef, "artifact read error: ${outcome.message}")
            }
            val binarySpec = artifact.binaryJar.toString()
            val scope = try {
                ArtifactLoader.open(artifact.binaryJar, release = roots.release).use { root -> root.classEntryPaths().map(::entryToBinary).toSet() }
            } catch (e: ArtifactReadException) {
                return failure(5, rawRef, e.message ?: "artifact read error")
            } catch (e: Exception) {
                return caught(rawRef, e)
            }
            scopedRoots = roots.copy(jarSpecs = listOf(binarySpec) + roots.jarSpecs)
            candidateScope = scope
        }
        return try {
            executeCallGraph(memberRef, rawRef, scopedRoots, options, direction, candidateScope)
        } catch (e: ArtifactReadException) {
            failure(5, rawRef, e.message ?: "artifact read error")
        } catch (e: Exception) {
            caught(rawRef, e)
        }
    }

    /**
     * Serves `callers`/`calls`: resolves the target method from bytecode
     * (D-009), scans every class in every open root once for `METHOD_CALL`
     * edges, and walks the tree in memory to [CallOptions.depth]. Unreadable
     * classes warn once each ([WarningCode.CORRUPT_CLASS]) and are skipped —
     * one bad entry never aborts the scan (D-017).
     */
    private fun executeCallGraph(
        ref: MemberSymbolRef,
        rawRef: String,
        roots: RootsSpec,
        options: CallOptions,
        direction: CallDirection,
        candidateScope: Set<String>? = null,
    ): ServiceOutcome {
        val declaring = ref.declaringType as? TypeName.ClassType
            ?: return failure(3, rawRef, "usage error: ${direction.flag} takes a class member, got '$rawRef'")
        val opened = openRoots(roots)
        try {
            val binariesByRoot = opened.map { it.root.classEntryPaths().map(::entryToBinary).toSet() }
            val providers = mutableMapOf<String, MutableList<Int>>()
            binariesByRoot.forEachIndexed { index, binaries ->
                for (binary in binaries) providers.getOrPut(binary) { mutableListOf() }.add(index)
            }
            val allBinaries = providers.keys

            val candidates = matchCandidates(declaring, candidateScope ?: allBinaries)
            if (candidates.isEmpty()) {
                val suggestions = suggestSimilar(declaring.simpleName, allBinaries)
                return ServiceOutcome.Failure(ErrorResult.notFound(rawRef, suggestions, detail = gameJarHint(declaring.packageName, roots.extraWarnings)))
            }
            if (candidates.size > 1) {
                return ServiceOutcome.Failure(ErrorResult.ambiguous(rawRef, candidates))
            }
            val binary = candidates.single()
            val winner = providers.getValue(binary).first()

            val warnings = mutableListOf<Warning>()
            warnings.addAll(roots.extraWarnings)
            for (open in opened) warnings.addAll(open.root.warnings)
            val extraProviders = providers.getValue(binary).drop(1)
            if (extraProviders.isNotEmpty()) {
                val names = listOf(winner).plus(extraProviders).map { rootLabel(opened[it], binary) }
                warnings.add(
                    Warning(
                        code = WarningCode.DUPLICATE_FQN,
                        message = "$binary is provided by ${names.joinToString(", ")}; " +
                            "showing ${names.first()} (classpath order)",
                        subject = binary,
                    ),
                )
            }

            val workspace = Workspace(opened, providers, warnings)
            val target = workspace.load(binary)
            if (target == null) {
                return failure(
                    5,
                    rawRef,
                    "artifact read error: $binary in ${rootLabel(opened[winner], binary)} cannot be parsed",
                )
            }

            // The target method set is structural (D-009): a method proven
            // absent from bytecode reports did-you-mean instead of an empty
            // tree, and a field reports the usages redirect instead of one —
            // fields have no call hierarchy. `<clinit>` reaches here only via
            // `calls` (callers rejects it up front): it matches no
            // `matchBytecodeMembers` row by design, so it is read off the
            // class directly — static initialisers do call out.
            val bytecodeMethods = matchBytecodeMembers(target, ref, workspace = workspace).filterIsInstance<BytecodeMember.Method>()
            // Issue #212: a member the type only inherits (a superclass method,
            // an interface default) resolves through its declaring supertype,
            // the way `members` lists it — `Sub#m` is a real call-site owner.
            val inherited = if (bytecodeMethods.isEmpty() && matchBytecodeMembers(target, ref, workspace = workspace).isEmpty()) {
                findInheritedMember(target, ref, workspace)
            } else {
                null
            }
            val inheritedMethods = inherited?.second?.filterIsInstance<BytecodeMember.Method>().orEmpty()
            val rootMethods = if (bytecodeMethods.isNotEmpty()) {
                bytecodeMethods.map { it.info }
            } else if (inheritedMethods.isNotEmpty()) {
                inheritedMethods.map { it.info }
            } else if (ref.name == "<clinit>") {
                target.methods.filter { it.name == "<clinit>" }
            } else if (matchBytecodeMembers(target, ref, workspace = workspace).isEmpty() && inherited == null) {
                return ServiceOutcome.Failure(
                    ErrorResult.notFound(rawRef, suggestSimilarMember(target, ref.name)),
                )
            } else {
                return failure(
                    3,
                    rawRef,
                    "usage error: fields have no call hierarchy: '$rawRef' " +
                        "(find reads and writes: jdx usages '$rawRef')",
                )
            }
            if (rootMethods.isEmpty()) {
                return ServiceOutcome.Failure(
                    ErrorResult.notFound(rawRef, suggestSimilarMember(target, ref.name)),
                )
            }
            // Overload-blind at the root unless the ref carries parameters —
            // the usages rule (D-042 §5). Tree nodes below the root are always
            // descriptor-specific, so sibling overloads render as distinct rows.
            // An inherited root always carries its descriptors: the subtype
            // declares nothing to match the name against.
            val rootDescriptors = if (ref.parameterTypes != null || inheritedMethods.isNotEmpty()) {
                rootMethods.map { it.descriptor.descriptor }.toSet()
            } else {
                null
            }
            val canonicalTarget = SymbolRefPrinter.print(MemberSymbolRef(target.name, ref.name))
            // `calls` walks the body, which lives on the declaring supertype.
            val bodyOwner = if (inheritedMethods.isNotEmpty()) inherited!!.first.name.binaryName else binary

            val targetArtifact = rootLabel(opened[winner], binary)
            val callIndex = CallEdgeIndex(opened, providers, warnings)
            // Direct-parent index for override expansion (issue #6): one pass
            // over every loaded class, reused for every callers level.
            val childrenOf = if (direction == CallDirection.CALLERS && !options.exact) {
                buildDirectChildrenIndex(workspace, providers.keys)
            } else {
                emptyMap()
            }
            val relatedCache = mutableMapOf<Triple<String, String, String?>, Set<ExactMethod>>()
            val tree = if (direction == CallDirection.CALLERS) {
                val rootTargets = relatedCallTargets(
                    owner = binary,
                    name = ref.name,
                    descriptors = rootDescriptors,
                    workspace = workspace,
                    childrenOf = childrenOf,
                    exact = options.exact,
                    cache = relatedCache,
                )
                expandCallers(
                    targets = rootTargets,
                    callIndex = callIndex,
                    options = options,
                    targetArtifact = targetArtifact,
                    path = emptySet(),
                    remaining = options.depth,
                    workspace = workspace,
                    childrenOf = childrenOf,
                    relatedCache = relatedCache,
                )
            } else {
                expandCallees(
                    seeds = rootMethods.map { ExactMethod(bodyOwner, ref.name, it.descriptor.descriptor) },
                    callIndex = callIndex,
                    providers = providers,
                    opened = opened,
                    options = options,
                    targetArtifact = targetArtifact,
                    path = rootMethods.map {
                        CallNodeKey(bodyOwner, ref.name, it.descriptor.descriptor, targetArtifact)
                    }.toSet(),
                    remaining = options.depth,
                )
            }

            if (tree.isEmpty()) {
                val noun = if (direction == CallDirection.CALLERS) "callers" else "calls"
                val preposition = if (direction == CallDirection.CALLERS) "of" else "from"
                return ServiceOutcome.Failure(
                    ErrorResult.notFound(
                        rawRef,
                        emptyList(),
                        detail = "no $noun $preposition '$canonicalTarget' in the workspace",
                        targetResolved = true,
                    ),
                )
            }
            val provenance = listOf(
                Provenance(
                    artifact = targetArtifact,
                    origin = if (opened[winner].root.kind == ArtifactKind.JRT) Origin.JRT else Origin.BYTECODE,
                    release = classRelease(opened, winner, binary),
                ),
            )
            val listing = buildCallListing(
                query = rawRef,
                targetRef = canonicalTarget,
                direction = direction,
                roots = tree,
                limit = options.limit,
                warnings = warnings.sortedBy { it.code },
                provenance = provenance,
            )
            return ServiceOutcome.CallGraph(listing)
        } finally {
            opened.forEach { it.root.close() }
        }
    }

    /** One `METHOD_CALL` edge plus the artifact label of the class holding it. */
    private data class ScannedCall(val edge: ReferenceEdge, val label: String)

    /** An exact method: the tree's expansion unit below the (possibly blind) root. */
    private data class ExactMethod(val owner: String, val name: String, val descriptor: String)

    /**
     * Identity of one displayed tree row: the exact method plus the artifact
     * row it came from — one FQN provided by two roots renders as two rows
     * (mirroring `usages`), and cycle detection treats them as distinct.
     */
    private data class CallNodeKey(
        val owner: String,
        val name: String,
        val descriptor: String,
        val label: String?,
    )

    /**
     * Indexed call-edge lookup across [opened] for one `callers`/`calls` query
     * (issue #269). Cacheable roots keep their verified [EdgeCache.IndexedFile]
     * open so `callers` decodes only target buckets touched by the call tree and
     * `calls` reads only the classes actually expanded (found by class name, which
     * is not always the entry path); uncacheable roots (or
     * cache-off runs) index live `METHOD_CALL` edges by `toOwner`/`fromClass`.
     * Unreadable classes warn once each in root order and contribute nothing.
     */
    private class CallEdgeIndex(
        private val opened: List<OpenRoot>,
        private val providers: Map<String, List<Int>>,
        private val warnings: MutableList<Warning>,
    ) {
        private val edgeCache = activeEdgeCache()
        private val indexedByRoot = arrayOfNulls<EdgeCache.IndexedFile>(opened.size)
        private val unreadableByRoot = arrayOfNulls<Set<String>>(opened.size)
        private val misplacedByRoot = arrayOfNulls<Map<String, List<String>>>(opened.size)
        private val liveByToOwner = HashMap<String, MutableList<ScannedCall>>()
        private val liveByFromClass = HashMap<String, MutableList<ScannedCall>>()
        private val reported = HashSet<String>()
        private val callersCache = HashMap<String, List<ScannedCall>>()
        private val calleesCache = HashMap<String, List<ScannedCall>>()

        init {
            opened.forEachIndexed { rootIndex, open ->
                val key = edgeCache?.keyFor(open.root, open.release)
                val indexed = if (edgeCache != null && key != null) edgeCache.openOrBuild(open.root, key) else null
                val unreadable = indexed?.unreadableEntries()
                if (indexed != null && unreadable != null) {
                    indexedByRoot[rootIndex] = indexed
                    if (unreadable.isNotEmpty()) {
                        val badSet = HashSet<String>(unreadable.size * 2)
                        for (bad in unreadable) {
                            val fromBinary = entryToBinary(bad.entry)
                            badSet.add(fromBinary)
                            if (reported.add(fromBinary)) {
                                warnings.add(corruptClassWarning(fromBinary, open, bad.detail))
                            }
                        }
                        unreadableByRoot[rootIndex] = badSet
                    }
                } else {
                    scanRootLive(open, rewriteCache = indexed != null)
                }
            }
        }

        private fun scanRootLive(open: OpenRoot, rewriteCache: Boolean) {
            val cacheForRewrite = if (rewriteCache) edgeCache else null
            scanClassEdges(
                open,
                cache = cacheForRewrite,
                needEdges = true,
                needBytes = false,
                include = { true },
                unreadable = { fromBinary, detail ->
                    if (reported.add(fromBinary)) warnings.add(corruptClassWarning(fromBinary, open, detail))
                },
            ) { fromBinary, _, edges ->
                val label = rootLabel(open, fromBinary)
                for (edge in edges) {
                    if (edge.kind != ReferenceKind.METHOD_CALL) continue
                    val call = ScannedCall(edge, label)
                    liveByToOwner.getOrPut(edge.toOwner) { mutableListOf() }.add(call)
                    liveByFromClass.getOrPut(edge.fromClass) { mutableListOf() }.add(call)
                }
            }
        }

        private fun fallbackRootToLive(rootIndex: Int) {
            indexedByRoot[rootIndex] = null
            unreadableByRoot[rootIndex] = null
            callersCache.clear()
            calleesCache.clear()
            scanRootLive(opened[rootIndex], rewriteCache = true)
        }

        fun callersOf(targetOwners: Set<String>): List<ScannedCall> {
            if (targetOwners.isEmpty()) return emptyList()
            val result = mutableListOf<ScannedCall>()
            for (owner in targetOwners) {
                result.addAll(callersOfOwner(owner))
            }
            return result
        }

        private fun callersOfOwner(owner: String): List<ScannedCall> {
            callersCache[owner]?.let { return it }
            while (true) {
                val list = mutableListOf<ScannedCall>()
                liveByToOwner[owner]?.let { list.addAll(it) }
                var fellBack = false
                for (rootIndex in opened.indices) {
                    val indexed = indexedByRoot[rootIndex] ?: continue
                    val matched = indexed.edgesTo(owner)
                    if (matched == null) {
                        fallbackRootToLive(rootIndex)
                        fellBack = true
                        break
                    }
                    val open = opened[rootIndex]
                    for (item in matched) {
                        if (item.edge.kind != ReferenceKind.METHOD_CALL) continue
                        list.add(ScannedCall(item.edge, rootLabel(open, entryToBinary(item.entry))))
                    }
                }
                if (!fellBack) {
                    callersCache[owner] = list
                    return list
                }
            }
        }

        fun calleesOf(fromOwners: Set<String>): List<ScannedCall> {
            if (fromOwners.isEmpty()) return emptyList()
            val result = mutableListOf<ScannedCall>()
            for (owner in fromOwners) {
                result.addAll(calleesOfOwner(owner))
            }
            return result
        }

        private fun calleesOfOwner(owner: String): List<ScannedCall> {
            calleesCache[owner]?.let { return it }
            val ownEntry = entryForBinary(owner)
            while (true) {
                val list = mutableListOf<ScannedCall>()
                liveByFromClass[owner]?.let { list.addAll(it) }
                var fellBack = false
                for (rootIndex in opened.indices) {
                    val indexed = indexedByRoot[rootIndex] ?: continue
                    val misplaced = misplacedByRoot[rootIndex] ?: indexed.entriesNotNamedByPath()
                    if (misplaced == null) {
                        fallbackRootToLive(rootIndex)
                        fellBack = true
                        break
                    }
                    misplacedByRoot[rootIndex] = misplaced
                    val entries = misplaced[owner].orEmpty().toMutableList()
                    if (rootIndex in providers[owner].orEmpty() &&
                        unreadableByRoot[rootIndex]?.contains(owner) != true
                    ) {
                        entries.add(ownEntry)
                    }
                    for (entry in entries.sorted()) list.addAll(callsIn(opened[rootIndex], entry, owner))
                }
                if (!fellBack) {
                    calleesCache[owner] = list
                    return list
                }
            }
        }

        /** The calls class [owner] makes, read from [entry]; an unreadable entry has none. */
        private fun callsIn(open: OpenRoot, entry: String, owner: String): List<ScannedCall> {
            val bytes = try {
                open.root.openClass(entry).use { it.readBytes() }
            } catch (_: Exception) {
                return emptyList()
            }
            val label = rootLabel(open, entryToBinary(entry))
            return ReferenceExtractor.extract(bytes)
                .filter { it.kind == ReferenceKind.METHOD_CALL && it.fromClass == owner }
                .map { ScannedCall(it, label) }
        }
    }

    /**
     * Whether a tree row survives the display filters: artifact labels scope
     * by `--in`/`--exclude`, and `calls --external-only` prunes callees in the
     * query target's own artifact. Rows with no known provider (edges naming
     * classes outside the workspace) always show — there is nothing to match.
     */
    private fun keepCallNode(label: String?, options: CallOptions, targetArtifact: String): Boolean {
        if (label == null) return true
        if (options.externalOnly && label == targetArtifact) return false
        if (!matchesArtifactFilter(options.inArtifact, label)) return false
        if (options.exclude != null && matchesArtifactFilter(options.exclude, label)) return false
        return true
    }

    private fun callerLabel(providers: Map<String, List<Int>>, opened: List<OpenRoot>, binary: String): String? =
        providers[binary]?.firstOrNull()?.let { rootLabel(opened[it], binary) }

    /**
     * One `callers` level: distinct callers of any method in [targets]
     * (exact owner+name+descriptor set — already expanded for overrides when
     * not `--exact`), sorted by label then ref, pruned by the display filters,
     * cycle-marked against [path], expanded while [remaining] allows.
     */
    private fun expandCallers(
        targets: Set<ExactMethod>,
        callIndex: CallEdgeIndex,
        options: CallOptions,
        targetArtifact: String,
        path: Set<CallNodeKey>,
        remaining: Int,
        workspace: Workspace,
        childrenOf: Map<String, List<String>>,
        relatedCache: MutableMap<Triple<String, String, String?>, Set<ExactMethod>>,
    ): List<CallNode> {
        if (targets.isEmpty()) return emptyList()
        val seeds = callIndex.callersOf(targets.mapTo(HashSet()) { it.owner })
            .filter { call ->
                val member = call.edge.toMember ?: return@filter false
                val descriptor = call.edge.toDescriptor ?: return@filter false
                ExactMethod(call.edge.toOwner, member, descriptor) in targets
            }
            .map { call ->
                Triple(call.edge.fromClass, call.edge.fromMember, call.edge.fromDescriptor) to call.label
            }
            .distinct()
            .filter { (_, label) -> keepCallNode(label, options, targetArtifact) }
            .sortedWith(compareBy({ it.second }, { it.first.first }, { it.first.second }, { it.first.third }))
        return seeds.map { (from, label) ->
            val key = CallNodeKey(from.first, from.second, from.third, label)
            val ref = canonicalFromRef(from.first, from.second, from.third)
            if (key in path) {
                CallNode(ref = ref, artifact = label, cycle = true)
            } else {
                CallNode(
                    ref = ref,
                    artifact = label,
                    children = if (remaining > 1) {
                        val childTargets = relatedCallTargets(
                            owner = from.first,
                            name = from.second,
                            descriptors = setOf(from.third),
                            workspace = workspace,
                            childrenOf = childrenOf,
                            exact = options.exact,
                            cache = relatedCache,
                        )
                        expandCallers(
                            targets = childTargets,
                            callIndex = callIndex,
                            options = options,
                            targetArtifact = targetArtifact,
                            path = path + key,
                            remaining = remaining - 1,
                            workspace = workspace,
                            childrenOf = childrenOf,
                            relatedCache = relatedCache,
                        )
                    } else {
                        emptyList()
                    },
                )
            }
        }
    }

    /**
     * Direct-parent → children index over the workspace (issue #6). Built once
     * per `callers` query so override expansion does not re-walk every class
     * per tree node.
     */
    private fun buildDirectChildrenIndex(
        workspace: Workspace,
        binaries: Set<String>,
    ): Map<String, List<String>> {
        val children = mutableMapOf<String, MutableList<String>>()
        for (binary in binaries) {
            val info = workspace.load(binary) ?: continue
            for ((_, parent) in directSupertypeEdges(info)) {
                children.getOrPut(parent) { mutableListOf() }.add(binary)
            }
        }
        return children
    }

    /**
     * JVM method descriptor parameter key — everything up to and including
     * `)` — so covariant bridges (`()LBase;` vs `()LChild;`) share one override
     * identity (issue #6).
     */
    private fun methodParameterKey(descriptor: String): String {
        val close = descriptor.indexOf(')')
        return if (close >= 0) descriptor.substring(0, close + 1) else descriptor
    }

    /**
     * The JVM member-resolution order above [target] (issue #212): the whole
     * superclass chain first, then every superinterface breadth-first —
     * superclass methods win over interface defaults, as at link time.
     * Cycle-safe; types outside the workspace are skipped.
     */
    private fun resolutionOrder(target: ClassInfo, workspace: Workspace): List<ClassInfo> {
        val seen = mutableSetOf(target.name.binaryName)
        val classes = mutableListOf<ClassInfo>()
        var current: ClassInfo? = target
        while (current != null) {
            val superBinary = (current.superclass as? TypeName.ClassType)?.binaryName ?: break
            if (!seen.add(superBinary)) break
            current = workspace.load(superBinary)?.also { classes.add(it) }
        }
        val interfaces = mutableListOf<ClassInfo>()
        val queue = ArrayDeque<ClassInfo>()
        queue.add(target)
        queue.addAll(classes)
        while (queue.isNotEmpty()) {
            for (iface in queue.removeFirst().interfaces) {
                val binary = (iface as? TypeName.ClassType)?.binaryName ?: continue
                if (!seen.add(binary)) continue
                val info = workspace.load(binary) ?: continue
                interfaces.add(info)
                queue.add(info)
            }
        }
        return classes + interfaces
    }

    /**
     * Issue #212: the first supertype (in [resolutionOrder]) that declares a
     * member matching [ref] which [target] inherits but does not declare —
     * a superclass method or an interface default. Constructors, private
     * members and interface statics are never inherited. A match that fits
     * only by ignoring array dimensions counts when no supertype has a closer
     * one. Null when nothing up the chain matches.
     */
    private fun findInheritedMember(
        target: ClassInfo,
        ref: MemberSymbolRef,
        workspace: Workspace,
    ): Pair<ClassInfo, List<BytecodeMember>>? {
        if (ref.name == "<init>" || ref.name == "<clinit>") return null
        var loose: Pair<ClassInfo, List<BytecodeMember>>? = null
        for (superInfo in resolutionOrder(target, workspace)) {
            val isInterface = superInfo.kind == TypeKind.INTERFACE || superInfo.kind == TypeKind.ANNOTATION
            val matches = matchBytecodeMembers(superInfo, ref.copy(declaringType = superInfo.name)).filter { member ->
                when (member) {
                    is BytecodeMember.Method -> member.info.name != "<init>" &&
                        !member.info.access.has(AccessFlag.PRIVATE) &&
                        !(isInterface && member.info.access.has(AccessFlag.STATIC))
                    is BytecodeMember.Field -> !member.info.access.has(AccessFlag.PRIVATE)
                    is BytecodeMember.Property -> false
                }
            }
            if (matches.isEmpty()) continue
            val wanted = writtenParameters(ref)
            if (wanted == null || matches.any { it is BytecodeMember.Method && hasSameArrays(it.info, wanted) }) {
                return superInfo to matches
            }
            if (loose == null) loose = superInfo to matches
        }
        return loose
    }

    /**
     * Issue #212: the type whose declaration a member edge naming
     * `[owner].[name]` resolves to — [owner] itself when it declares the
     * member, else the first declaring type in [resolutionOrder]. A
     * descriptor starting with `(` names a method (matched exactly when
     * given); anything else names a field. Null when nothing in the
     * workspace declares it.
     */
    private fun declaringOwnerOf(
        owner: String,
        name: String,
        descriptor: String?,
        workspace: Workspace,
    ): String? {
        val info = workspace.load(owner) ?: return null
        val isMethod = descriptor == null || descriptor.startsWith("(")
        fun declares(type: ClassInfo, self: Boolean): Boolean = if (isMethod) {
            type.methods.any {
                it.name == name && (descriptor == null || it.descriptor.descriptor == descriptor) &&
                    (self || !it.access.has(AccessFlag.PRIVATE))
            }
        } else {
            type.fields.any { it.name == name && (self || !it.access.has(AccessFlag.PRIVATE)) }
        }
        if (declares(info, self = true)) return owner
        return resolutionOrder(info, workspace).firstOrNull { declares(it, self = false) }?.name?.binaryName
    }

    /**
     * Call-site targets for one `callers` expansion: the queried method(s) plus,
     * unless [exact], every override in subtypes and every same-shape declaration
     * in supertypes (polymorphic receivers). Constructors / static / private
     * stay exact — they have no virtual dispatch.
     */
    private fun relatedCallTargets(
        owner: String,
        name: String,
        descriptors: Set<String>?,
        workspace: Workspace,
        childrenOf: Map<String, List<String>>,
        exact: Boolean,
        cache: MutableMap<Triple<String, String, String?>, Set<ExactMethod>>,
    ): Set<ExactMethod> {
        val cacheKey = Triple(owner, name, descriptors?.sorted()?.joinToString("\u0000"))
        cache[cacheKey]?.let { return it }

        val info = workspace.load(owner)
        val declared = info?.methods?.filter { method ->
            method.name == name && (descriptors == null || method.descriptor.descriptor in descriptors)
        }.orEmpty()
        val exactTargets = when {
            declared.isNotEmpty() ->
                declared.map { ExactMethod(owner, name, it.descriptor.descriptor) }.toSet()
            descriptors != null ->
                descriptors.map { ExactMethod(owner, name, it) }.toSet()
            else -> emptySet()
        }
        if (exact || name == "<init>" || name == "<clinit>" || exactTargets.isEmpty()) {
            cache[cacheKey] = exactTargets
            return exactTargets
        }
        if (declared.isNotEmpty() && declared.all {
                it.access.has(AccessFlag.STATIC) || it.access.has(AccessFlag.PRIVATE)
            }
        ) {
            cache[cacheKey] = exactTargets
            return exactTargets
        }

        val paramKeys = exactTargets.map { methodParameterKey(it.descriptor) }.toSet()
        val related = exactTargets.toMutableSet()

        // Subtypes: call sites that name an override / bridge, and (issue #212)
        // call sites that name a subtype which only inherits the method —
        // `event.setCanceled(true)` compiles to `invokevirtual Sub.setCanceled`
        // even when the body is an interface default up the chain.
        val subtypeQueue = ArrayDeque<String>()
        subtypeQueue.add(owner)
        val seenSubtypes = mutableSetOf(owner)
        while (subtypeQueue.isNotEmpty()) {
            val current = subtypeQueue.removeFirst()
            for (child in childrenOf[current].orEmpty()) {
                if (!seenSubtypes.add(child)) continue
                subtypeQueue.add(child)
                for (target in exactTargets) related.add(ExactMethod(child, name, target.descriptor))
                val childInfo = workspace.load(child) ?: continue
                for (method in childInfo.methods) {
                    if (method.name != name) continue
                    if (method.access.has(AccessFlag.STATIC) || method.access.has(AccessFlag.PRIVATE)) continue
                    if (methodParameterKey(method.descriptor.descriptor) in paramKeys) {
                        related.add(ExactMethod(child, name, method.descriptor.descriptor))
                    }
                }
            }
        }

        // Supertypes: polymorphic call sites that name the declaring type.
        if (info != null) {
            val visited = mutableSetOf(owner)
            val queue = ArrayDeque(listOf(info))
            while (queue.isNotEmpty()) {
                val current = queue.removeFirst()
                for ((_, parent) in directSupertypeEdges(current)) {
                    if (!visited.add(parent)) continue
                    val parentInfo = workspace.load(parent) ?: continue
                    for (method in parentInfo.methods) {
                        if (method.name != name) continue
                        if (method.access.has(AccessFlag.STATIC) || method.access.has(AccessFlag.PRIVATE)) continue
                        if (methodParameterKey(method.descriptor.descriptor) in paramKeys) {
                            related.add(ExactMethod(parent, name, method.descriptor.descriptor))
                        }
                    }
                    queue.add(parentInfo)
                }
            }
        }

        cache[cacheKey] = related
        return related
    }

    /**
     * One `calls` level: the union of [seeds]' outgoing edges, grouped by
     * exact callee so two overloads called from one method render as distinct
     * rows. Same sorting, pruning, cycle and depth rules as [expandCallers].
     */
    private fun expandCallees(
        seeds: List<ExactMethod>,
        callIndex: CallEdgeIndex,
        providers: Map<String, List<Int>>,
        opened: List<OpenRoot>,
        options: CallOptions,
        targetArtifact: String,
        path: Set<CallNodeKey>,
        remaining: Int,
    ): List<CallNode> {
        val seedSet = seeds.toSet()
        val groups = callIndex.calleesOf(seedSet.mapTo(HashSet()) { it.owner })
            .filter { call ->
                ExactMethod(call.edge.fromClass, call.edge.fromMember, call.edge.fromDescriptor) in seedSet
            }
            .groupBy { call ->
                Triple(call.edge.toOwner, call.edge.toMember, call.edge.toDescriptor)
            }
        val ordered = groups.entries
            .mapNotNull { (to, calls) ->
                val member = to.second ?: return@mapNotNull null
                val descriptor = to.third ?: return@mapNotNull null
                val label = callerLabel(providers, opened, to.first)
                if (!keepCallNode(label, options, targetArtifact)) return@mapNotNull null
                Triple(ExactMethod(to.first, member, descriptor), label, edgeTargetRef(calls.first().edge))
            }
            .sortedWith(compareBy({ it.second ?: "" }, { it.third }))
        return ordered.map { (callee, label, ref) ->
            val key = CallNodeKey(callee.owner, callee.name, callee.descriptor, label)
            if (key in path) {
                CallNode(ref = ref, artifact = label, cycle = true)
            } else {
                CallNode(
                    ref = ref,
                    artifact = label,
                    children = if (remaining > 1) {
                        expandCallees(
                            seeds = listOf(callee),
                            callIndex = callIndex,
                            providers = providers,
                            opened = opened,
                            options = options,
                            targetArtifact = targetArtifact,
                            path = path + key,
                            remaining = remaining - 1,
                        )
                    } else {
                        emptyList()
                    },
                )
            }
        }
    }

    // -- samples (T-034) -----------------------------------------------------------

    /**
     * Options for `samples`: how many ranked examples to show and how much of
     * the workspace to cover. [limit] defaults to 3 (PROPOSAL.md §7.3);
     * [preferSources] ranks callers from sources-paired artifacts first;
     * [maxLines] caps each snippet's shown code lines (default
     * [MAX_SAMPLE_SNIPPET_LINES], issue #9).
     */
    public data class SampleOptions(
        public val limit: Int = DEFAULT_SAMPLES_LIMIT,
        public val inArtifact: String? = null,
        public val exclude: String? = null,
        public val preferSources: Boolean = false,
        public val maxLines: Int = MAX_SAMPLE_SNIPPET_LINES,
    )

    /**
     * Answers `samples <symbol>`: ranked usage examples with enclosing-method
     * source snippets when paired sources exist.
     *
     * Live-roots scan (D-043 precedent): every class's `METHOD_CALL` edges are
     * extracted once with the T-029 [ReferenceExtractor], ranked in memory by
     * exemplariness, and source-sliced through the T-021 seam — no persistent
     * index read yet (indexed acceleration lands with the daemon/`jdx index`
     * work). Structure is bytecode-authoritative (D-009): the target resolves
     * with the T-011 machinery before any scan, so a typo reports
     * did-you-mean instead of an empty answer. Matching is overload-blind at
     * the root unless the ref carries a parameter list (the usages rule,
     * D-042 §5).
     */
    public fun samples(
        rawRef: String,
        roots: RootsSpec,
        options: SampleOptions = SampleOptions(),
    ): ServiceOutcome {
        if (options.limit < 0) {
            return failure(3, rawRef, "usage error: --limit must be >= 0, got ${options.limit}")
        }
        if (options.maxLines < 0) {
            return failure(3, rawRef, "usage error: --max-lines must be >= 0, got ${options.maxLines}")
        }
        val parsed = SymbolRefParser.parse(rawRef)
        if (parsed is SymbolRefParseResult.Failure) {
            return failure(
                3,
                rawRef,
                "usage error: invalid reference '$rawRef': ${parsed.message} at column ${parsed.position}",
            )
        }
        val ref = (parsed as SymbolRefParseResult.Ok).ref
        if (ref is PackageSymbolRef || ref is ModuleSymbolRef) {
            return failure(3, rawRef, "usage error: samples takes a type or member reference, got '$rawRef'")
        }
        if (ref is MemberSymbolRef && ref.name == "<clinit>") {
            return failure(3, rawRef, "usage error: static initialisers are never invoked: '$rawRef'")
        }
        val coordinate = (ref as? MemberSymbolRef)?.coordinate ?: (ref as? TypeSymbolRef)?.coordinate
        if (roots.jarSpecs.isEmpty() && !roots.includeJdk && coordinate == null) {
            return failure(
                4,
                rawRef,
                "no workspace: no --jars given, no workspace selected (-w <name>, " +
                    "JDX_WORKSPACE, jdx ws use) and --no-jdk set " +
                    "(pass --jars <path>, select a workspace, or drop --no-jdk)",
            )
        }
        // A `g:a:v/` prefix scopes the query to one artifact (T-019): its jar
        // reads first (shadowing order), and candidates match inside it only —
        // while the edge scan still covers the full workspace behind it.
        var scopedRoots = roots
        var candidateScope: Set<String>? = null
        if (coordinate != null) {
            val coordText = "${coordinate.group}:${coordinate.artifact}:${coordinate.version}"
            val outcome = try {
                roots.mavenResolve(coordText, roots.allowFetch)
            } catch (e: Exception) {
                return failure(
                    6,
                    rawRef,
                    "internal error: coordinate resolution failed: ${e.message ?: e.javaClass.simpleName}",
                )
            }
            val artifact = when (outcome) {
                is MavenResolver.Outcome.Resolved -> outcome.artifact
                is MavenResolver.Outcome.Unresolved ->
                    return failure(5, rawRef, "artifact read error: ${outcome.message}")
            }
            val binarySpec = artifact.binaryJar.toString()
            val scope = try {
                ArtifactLoader.open(artifact.binaryJar, release = roots.release).use { root -> root.classEntryPaths().map(::entryToBinary).toSet() }
            } catch (e: ArtifactReadException) {
                return failure(5, rawRef, e.message ?: "artifact read error")
            } catch (e: Exception) {
                return caught(rawRef, e)
            }
            scopedRoots = roots.copy(jarSpecs = listOf(binarySpec) + roots.jarSpecs)
            candidateScope = scope
        }
        return try {
            executeSamples(ref, rawRef, scopedRoots, options, candidateScope)
        } catch (e: ArtifactReadException) {
            failure(5, rawRef, e.message ?: "artifact read error")
        } catch (e: Exception) {
            caught(rawRef, e)
        }
    }

    /**
     * Serves `samples`: resolves the target type or method from bytecode
     * (D-009), scans every class in every open root once for `METHOD_CALL`
     * edges to it, ranks the calling methods by exemplariness, and slices the
     * displayed callers' bodies through their own paired sources. Unreadable
     * classes warn once each ([WarningCode.CORRUPT_CLASS]) and are skipped —
     * one bad entry never aborts the scan (D-017). Callers without sources
     * render as snippet-less rows, never as failures.
     */
    private fun executeSamples(
        ref: SymbolRef,
        rawRef: String,
        roots: RootsSpec,
        options: SampleOptions,
        candidateScope: Set<String>? = null,
    ): ServiceOutcome {
        val declaring = when (ref) {
            is MemberSymbolRef -> ref.declaringType as? TypeName.ClassType
            is TypeSymbolRef -> ref.type as? TypeName.ClassType
            else -> null
        } ?: return failure(3, rawRef, "usage error: samples takes a type or member reference, got '$rawRef'")
        val opened = openRoots(roots)
        // Paired sources per root, opened lazily: presence is the cheap
        // `--prefer-sources` signal (no parsing), the bodies behind them slice
        // only the displayed rows. Every opened root closes here.
        val sourceCache = mutableMapOf<Int, dev.jdx.sources.SourceRoot?>()
        // One ambient Kotlin parser for the displayed snippets (T-039, best
        // effort): opened lazily-cheap, parsed only when a `.kt` caller
        // actually needs a slice. No options seam — snippet-less rows are
        // the honest degradation either way.
        val ktParser = openKotlinParserFor(null)
        try {
            val binariesByRoot = opened.map { it.root.classEntryPaths().map(::entryToBinary).toSet() }
            val providers = mutableMapOf<String, MutableList<Int>>()
            binariesByRoot.forEachIndexed { index, binaries ->
                for (binary in binaries) providers.getOrPut(binary) { mutableListOf() }.add(index)
            }
            val allBinaries = providers.keys

            val candidates = matchCandidates(declaring, candidateScope ?: allBinaries)
            if (candidates.isEmpty()) {
                val suggestions = suggestSimilar(declaring.simpleName, allBinaries)
                return ServiceOutcome.Failure(ErrorResult.notFound(rawRef, suggestions, detail = gameJarHint(declaring.packageName, roots.extraWarnings)))
            }
            if (candidates.size > 1) {
                return ServiceOutcome.Failure(ErrorResult.ambiguous(rawRef, candidates))
            }
            val binary = candidates.single()
            val winner = providers.getValue(binary).first()

            val warnings = mutableListOf<Warning>()
            warnings.addAll(roots.extraWarnings)
            for (open in opened) warnings.addAll(open.root.warnings)
            val extraProviders = providers.getValue(binary).drop(1)
            if (extraProviders.isNotEmpty()) {
                val names = listOf(winner).plus(extraProviders).map { rootLabel(opened[it], binary) }
                warnings.add(
                    Warning(
                        code = WarningCode.DUPLICATE_FQN,
                        message = "$binary is provided by ${names.joinToString(", ")}; " +
                            "showing ${names.first()} (classpath order)",
                        subject = binary,
                    ),
                )
            }

            val workspace = Workspace(opened, providers, warnings)
            val target = workspace.load(binary)
            if (target == null) {
                return failure(
                    5,
                    rawRef,
                    "artifact read error: $binary in ${rootLabel(opened[winner], binary)} cannot be parsed",
                )
            }

            // The target set is structural (D-009): a member proven absent
            // from bytecode reports did-you-mean, and a field reports the
            // usages redirect — fields have no call sites to exemplify.
            // Overload-blind unless the ref carries parameters (D-042 §5).
            val memberName: String?
            // Issue #212: the type that declares the queried member — the
            // queried type itself, or the supertype it inherits it from.
            var memberDeclaringOwner: String = binary
            val memberDescriptors: Set<String>?
            val canonicalTarget: String
            if (ref is MemberSymbolRef) {
                val methods = matchBytecodeMembers(target, ref, workspace = workspace).filterIsInstance<BytecodeMember.Method>()
                if (methods.isEmpty()) {
                    if (matchBytecodeMembers(target, ref, workspace = workspace).isEmpty()) {
                        return ServiceOutcome.Failure(
                            ErrorResult.notFound(rawRef, suggestSimilarMember(target, ref.name)),
                        )
                    }
                    return failure(
                        3,
                        rawRef,
                        "usage error: fields have no usage examples: '$rawRef' " +
                            "(find reads and writes: jdx usages '$rawRef')",
                    )
                }
                memberName = ref.name
                memberDescriptors = if (ref.parameterTypes != null) {
                    methods.map { it.info.descriptor.descriptor }.toSet()
                } else {
                    null
                }
                canonicalTarget = SymbolRefPrinter.print(MemberSymbolRef(target.name, ref.name))
            } else {
                memberName = null
                memberDescriptors = null
                canonicalTarget = binary
            }

            val targetArtifact = rootLabel(opened[winner], binary)
            val calls = scanSampleEdges(opened, warnings, options, targetOwner = binary)
            // One example per calling method and artifact label (a class
            // provided by two roots renders once per root, mirroring
            // `usages`): multiple edges from one caller to several overloads
            // collapse to the fullest overload touched.
            val grouped = calls
                .filter { call ->
                    if (call.edge.toOwner != binary) return@filter false
                    if (memberName != null) {
                        if (call.edge.toMember != memberName) return@filter false
                        if (memberDescriptors != null &&
                            (call.edge.toDescriptor == null || call.edge.toDescriptor !in memberDescriptors)
                        ) {
                            return@filter false
                        }
                    }
                    true
                }
                .groupBy { call ->
                    SampleCaller(
                        fromClass = call.edge.fromClass,
                        fromMember = call.edge.fromMember,
                        fromDescriptor = call.edge.fromDescriptor,
                        label = call.label,
                    )
                }
            if (grouped.isEmpty()) {
                return ServiceOutcome.Failure(
                    ErrorResult.notFound(
                        rawRef,
                        emptyList(),
                        detail = "no samples of '$canonicalTarget' in the workspace",
                        targetResolved = true,
                    ),
                )
            }
            val ranked = grouped.map { (caller, edges) ->
                val fullest = edges.maxBy { targetParamCount(it.edge.toDescriptor) }
                val rootIndex = providers[caller.fromClass]?.firstOrNull()
                val fromRef = canonicalFromRef(caller.fromClass, caller.fromMember, caller.fromDescriptor)
                RankedSample(
                    fromRef = fromRef,
                    label = caller.label,
                    targetRef = edgeTargetRef(fullest.edge),
                    paramCount = targetParamCount(fullest.edge.toDescriptor),
                    hasSources = hasSampleSources(opened, sourceCache, rootIndex),
                    rootIndex = rootIndex,
                    fromClass = caller.fromClass,
                    fromMember = caller.fromMember,
                )
            }.sortedWith(
                compareBy(
                    { sampleOrderKey(it.fromRef, it.paramCount, options.preferSources, it.hasSources) },
                    { it.label },
                    { it.targetRef },
                ),
            )
            // Snippets slice only the displayed prefix: parsing a Java file
            // per workspace-wide hit would turn a 3-row answer into a
            // whole-corpus parse. Rows past the limit never render, so their
            // absent snippets are invisible (D-007 holds over shown rows).
            val effectiveLimit = options.limit.coerceAtLeast(0)
            val hits = ranked.mapIndexed { index, sample ->
                SampleHit(
                    fromRef = sample.fromRef,
                    artifact = sample.label,
                    targetRef = sample.targetRef,
                    snippet = if (index < effectiveLimit) {
                        snippetForCaller(sample.fromClass, sample.fromMember, sample.rootIndex, opened, sourceCache, ktParser)
                    } else {
                        null
                    },
                )
            }
            val provenance = listOf(
                Provenance(
                    artifact = targetArtifact,
                    origin = if (opened[winner].root.kind == ArtifactKind.JRT) Origin.JRT else Origin.BYTECODE,
                    release = classRelease(opened, winner, binary),
                ),
            )
            return ServiceOutcome.SampleList(
                buildSampleListing(
                    query = rawRef,
                    targetRef = canonicalTarget,
                    hits = hits,
                    limit = options.limit,
                    warnings = (warnings + listOfNotNull(skippedKotlinWarning(ktParser, binary))).sortedBy { it.code },
                    provenance = provenance,
                    maxSnippetLines = options.maxLines,
                ),
            )
        } finally {
            sourceCache.values.forEach { runCatching { it?.close() } }
            runCatching { ktParser.close() }
            opened.forEach { it.root.close() }
        }
    }

    /** One calling method in one artifact: the grouping key for examples. */
    private data class SampleCaller(
        val fromClass: String,
        val fromMember: String,
        val fromDescriptor: String,
        val label: String,
    )

    /** One `METHOD_CALL` edge plus the artifact label of the class holding it. */
    private data class ScannedSample(val edge: ReferenceEdge, val label: String)

    /** One ranked example before snippet slicing. */
    private data class RankedSample(
        val fromRef: String,
        val label: String,
        val targetRef: String,
        val paramCount: Int,
        val hasSources: Boolean,
        val rootIndex: Int?,
        val fromClass: String,
        val fromMember: String,
    )

    /**
     * Extracts every `METHOD_CALL` edge in the workspace once, honouring the
     * display filters. Unreadable classes warn once each and contribute
     * nothing. Source dirs (`--src`) are not scanned: textual mentions have
     * no enclosing method to render (documented in D-047).
     */
    private fun scanSampleEdges(
        opened: List<OpenRoot>,
        warnings: MutableList<Warning>,
        options: SampleOptions,
        targetOwner: String,
    ): List<ScannedSample> {
        val scanned = mutableListOf<ScannedSample>()
        val reported = mutableSetOf<String>()
        val edgeCache = activeEdgeCache()
        val targetOwners = setOf(targetOwner)
        for (open in opened) {
            val includeEntry: (String) -> Boolean = { fromBinary ->
                val label = rootLabel(open, fromBinary)
                matchesArtifactFilter(options.inArtifact, label) &&
                    (options.exclude == null || !matchesArtifactFilter(options.exclude, label))
            }
            val key = edgeCache?.keyFor(open.root, open.release)
            if (edgeCache != null && key != null) {
                edgeCache.lookupTargets(
                    root = open.root,
                    key = key,
                    targetOwners = targetOwners,
                    visitUnreadable = { entry, detail ->
                        val fromBinary = entryToBinary(entry)
                        if (includeEntry(fromBinary) && reported.add(fromBinary)) {
                            warnings.add(corruptClassWarning(fromBinary, open, detail))
                        }
                    },
                    visitEdge = { entry, edge ->
                        if (edge.kind != ReferenceKind.METHOD_CALL) return@lookupTargets
                        val fromBinary = entryToBinary(entry)
                        if (includeEntry(fromBinary)) {
                            scanned.add(ScannedSample(edge, rootLabel(open, fromBinary)))
                        }
                    },
                )
            } else {
                scanClassEdges(
                    open,
                    cache = null,
                    needEdges = true,
                    needBytes = false,
                    include = includeEntry,
                    unreadable = { fromBinary, detail ->
                        if (reported.add(fromBinary)) warnings.add(corruptClassWarning(fromBinary, open, detail))
                    },
                ) { fromBinary, _, edges ->
                    val label = rootLabel(open, fromBinary)
                    for (edge in edges) {
                        if (edge.kind != ReferenceKind.METHOD_CALL) continue
                        scanned.add(ScannedSample(edge, label))
                    }
                }
            }
        }
        return scanned
    }

    /** Erased parameter count of a method descriptor; hostile bytes count zero, never throw. */
    private fun targetParamCount(descriptor: String?): Int {
        if (descriptor == null) return 0
        return runCatching {
            (JvmDescriptor.parse(descriptor) as? JvmDescriptor.Method)?.parameters?.size ?: 0
        }.getOrDefault(0)
    }

    // -- literals (issue #86) ------------------------------------------------------

    /**
     * Options for `literals`: how to match the text pattern and how much of the
     * workspace to cover. [regex] is `--regex` (full Java regex against the
     * constant / property key or value); otherwise a case-sensitive substring.
     * [ignoreCase] folds both sides for substring matches (ignored under
     * `--regex` — put `(?i)` in the pattern instead). [inArtifact]/[exclude]
     * filter by artifact label.
     */
    public data class LiteralOptions(
        public val regex: Boolean = false,
        public val ignoreCase: Boolean = false,
        public val inArtifact: String? = null,
        public val exclude: String? = null,
        public val limit: Int = DEFAULT_LITERALS_LIMIT,
    )

    /**
     * Answers `literals <text>`: every string constant across the workspace's
     * bytecode roots whose value matches [rawPattern], plus every
     * `.properties` key/value that matches (issue #86).
     *
     * Live-roots scan: each class's `LDC` string loads and `String` field
     * `ConstantValue`s are extracted with [LiteralExtractor]; each
     * `.properties` resource is parsed with [PropertiesLiteralExtractor]
     * (match on key **or** value) — no persistent index. Empty / blank
     * patterns are usage errors (exit 3); a valid miss is exit 1 with
     * `no literals matching`.
     */
    public fun literals(
        rawPattern: String,
        roots: RootsSpec,
        options: LiteralOptions = LiteralOptions(),
    ): ServiceOutcome {
        val pattern = rawPattern.trim()
        if (pattern.isEmpty()) {
            return failure(3, rawPattern, "usage error: literals needs a non-empty text pattern")
        }
        if (options.limit < 0) {
            return failure(3, pattern, "usage error: --limit must be >= 0, got ${options.limit}")
        }
        if (options.regex && !SymbolSearch.isValidRegex(pattern)) {
            return failure(3, pattern, "usage error: invalid --regex pattern '$pattern'")
        }
        if (roots.jarSpecs.isEmpty() && !roots.includeJdk) {
            return failure(
                4,
                pattern,
                "no workspace: no --jars given, no workspace selected (-w <name>, " +
                    "JDX_WORKSPACE, jdx ws use) and --no-jdk set " +
                    "(pass --jars <path>, select a workspace, or drop --no-jdk)",
            )
        }
        return try {
            executeLiterals(pattern, roots, options)
        } catch (e: ArtifactReadException) {
            failure(5, pattern, e.message ?: "artifact read error")
        } catch (e: Exception) {
            caught(pattern, e)
        }
    }

    /**
     * Serves `literals`: scans every class in every open root for string
     * constants matching [pattern], then every `.properties` resource for
     * matching keys/values. Unreadable classes warn once each
     * ([WarningCode.CORRUPT_CLASS]) and are skipped; binary / unreadable
     * properties files degrade silently (never dump bytes).
     */
    private fun executeLiterals(
        pattern: String,
        roots: RootsSpec,
        options: LiteralOptions,
    ): ServiceOutcome {
        val opened = openRoots(roots)
        val warnings = skippedNestedWarnings(opened).toMutableList()
        val reported = mutableSetOf<String>()
        val hits = mutableListOf<LiteralHit>()
        try {
            for (open in opened) {
                for (entry in open.root.classEntryPaths()) {
                    val fromBinary = entryToBinary(entry)
                    val label = rootLabel(open, fromBinary)
                    if (!matchesArtifactFilter(options.inArtifact, label) ||
                        (options.exclude != null && matchesArtifactFilter(options.exclude, label))
                    ) {
                        continue
                    }
                    val bytes = try {
                        open.root.openClass(entry).use { it.readBytes() }
                    } catch (e: Exception) {
                        if (reported.add(fromBinary)) {
                            warnings.add(
                                Warning(
                                    code = WarningCode.CORRUPT_CLASS,
                                    message = "cannot read $fromBinary from ${open.root.displayName}: " +
                                        "${e.message ?: e.javaClass.simpleName}",
                                    subject = fromBinary,
                                ),
                            )
                        }
                        continue
                    }
                    for (occurrence in LiteralExtractor.extract(bytes)) {
                        if (!matchesLiteralValue(pattern, occurrence.value, options)) continue
                        hits.add(
                            LiteralHit(
                                fromRef = canonicalFromRef(
                                    fromBinary,
                                    occurrence.fromMember,
                                    occurrence.fromDescriptor,
                                ),
                                artifact = label,
                                kind = occurrence.kind,
                                value = occurrence.value,
                                file = occurrence.sourceFile,
                                line = occurrence.line,
                            ),
                        )
                    }
                }
                // Properties slice (issue #86): resource keys/values that never
                // appear as class-file constants still answer a literals query.
                val rootLabel = open.root.displayName
                if (!matchesArtifactFilter(options.inArtifact, rootLabel) ||
                    (options.exclude != null && matchesArtifactFilter(options.exclude, rootLabel))
                ) {
                    // Artifact filter already decided for this root's classes;
                    // properties live under the same displayName label.
                    continue
                }
                for (path in open.root.resourceEntryPaths()) {
                    val isLang = LangJsonLiteralExtractor.isLangPath(path)
                    if (!isLang && !PropertiesLiteralExtractor.isPropertiesPath(path)) continue
                    val bytes = try {
                        open.root.openResource(path).use { it.readBytes() }
                    } catch (_: Exception) {
                        continue
                    }
                    if (isLang) {
                        // Minecraft lang files (issue #172): translation keys and
                        // the in-game text, reported as `lang path#key`.
                        for (occurrence in LangJsonLiteralExtractor.extract(path, bytes)) {
                            val keyMatches = matchesLiteralValue(pattern, occurrence.key, options)
                            val valueMatches = matchesLiteralValue(pattern, occurrence.value, options)
                            if (!keyMatches && !valueMatches) continue
                            hits.add(
                                LiteralHit(
                                    fromRef = "${occurrence.path}#${occurrence.key}",
                                    artifact = rootLabel,
                                    kind = "lang",
                                    value = occurrence.value,
                                    file = occurrence.path,
                                ),
                            )
                        }
                        continue
                    }
                    for (occurrence in PropertiesLiteralExtractor.extract(path, bytes)) {
                        val keyMatches = matchesLiteralValue(pattern, occurrence.key, options)
                        val valueMatches = matchesLiteralValue(pattern, occurrence.value, options)
                        if (!keyMatches && !valueMatches) continue
                        hits.add(
                            LiteralHit(
                                // path#key — copy-pasteable into `resources --cat`.
                                fromRef = "${occurrence.path}#${occurrence.key}",
                                artifact = rootLabel,
                                kind = "prop",
                                value = occurrence.value,
                                file = occurrence.path,
                            ),
                        )
                    }
                }
            }
        } finally {
            opened.forEach { it.root.close() }
        }
        warnings.sortWith(compareBy({ it.code.name }, { it.subject ?: "" }, { it.message }))
        if (hits.isEmpty()) {
            return ServiceOutcome.Failure(
                ErrorResult.notFound(
                    pattern,
                    detail = "no literals matching '$pattern'" + skippedNestedNote(opened),
                ),
            )
        }
        // Deterministic: artifact, from-ref, kind, value (D-007).
        hits.sortWith(
            compareBy(
                { it.artifact },
                { it.fromRef },
                { it.kind },
                { it.value },
            ),
        )
        return ServiceOutcome.LiteralList(
            buildLiteralListing(
                query = pattern,
                hits = hits,
                limit = options.limit,
                warnings = warnings,
            ),
        )
    }

    /**
     * Pattern match for one constant value. `--regex` uses [SymbolSearch];
     * otherwise a case-sensitive (or `--ignore-case`) substring. Never throws.
     */
    private fun matchesLiteralValue(
        pattern: String,
        value: String,
        options: LiteralOptions,
    ): Boolean {
        if (options.regex) return SymbolSearch.matchesRegex(pattern, value)
        return if (options.ignoreCase) {
            value.contains(pattern, ignoreCase = true)
        } else {
            value.contains(pattern)
        }
    }

    // -- services (issue #25) ------------------------------------------------------

    /**
     * Options for `services`: how to match the optional pattern and how much of
     * the workspace to cover. An empty pattern lists every registration.
     * [regex] is `--regex` (full Java regex against the service or provider
     * FQN); otherwise a case-sensitive substring. [ignoreCase] folds substring
     * matches (ignored under `--regex` — put `(?i)` in the pattern instead).
     */
    public data class ServiceOptions(
        public val regex: Boolean = false,
        public val ignoreCase: Boolean = false,
        public val inArtifact: String? = null,
        public val exclude: String? = null,
        public val limit: Int = DEFAULT_SERVICES_LIMIT,
    )

    /**
     * Answers `services [pattern]`: every `META-INF/services/<iface>`
     * registration across the workspace's binary roots (issue #25).
     *
     * Live-roots scan of ServiceLoader files — no persistent index, no class
     * load. An empty / blank [rawPattern] lists every registration; a non-empty
     * pattern matches the service interface FQN **or** a provider class FQN
     * (substring by default). A valid miss is exit 1.
     */
    public fun services(
        rawPattern: String?,
        roots: RootsSpec,
        options: ServiceOptions = ServiceOptions(),
    ): ServiceOutcome {
        val pattern = rawPattern?.trim().orEmpty()
        if (options.limit < 0) {
            return failure(3, pattern, "usage error: --limit must be >= 0, got ${options.limit}")
        }
        if (options.regex) {
            if (pattern.isEmpty()) {
                return failure(3, pattern, "usage error: --regex needs a non-empty pattern")
            }
            if (!SymbolSearch.isValidRegex(pattern)) {
                return failure(3, pattern, "usage error: invalid --regex pattern '$pattern'")
            }
        }
        if (roots.jarSpecs.isEmpty() && !roots.includeJdk) {
            return failure(
                4,
                pattern,
                "no workspace: no --jars given, no workspace selected (-w <name>, " +
                    "JDX_WORKSPACE, jdx ws use) and --no-jdk set " +
                    "(pass --jars <path>, select a workspace, or drop --no-jdk)",
            )
        }
        return try {
            executeServices(pattern, roots, options)
        } catch (e: ArtifactReadException) {
            failure(5, pattern, e.message ?: "artifact read error")
        } catch (e: Exception) {
            caught(pattern, e)
        }
    }

    /**
     * Serves `services`: walks every open root's [ArtifactRoot.serviceEntryPaths],
     * parses provider lines, and filters by [pattern]. Unreadable service files
     * are skipped (degrade, don't fail — no dedicated warning code yet for
     * resource reads; a vanished entry is rarer than a corrupt class).
     */
    private fun executeServices(
        pattern: String,
        roots: RootsSpec,
        options: ServiceOptions,
    ): ServiceOutcome {
        val opened = openRoots(roots)
        val hits = mutableListOf<ServiceHit>()
        try {
            for (open in opened) {
                val label = open.root.displayName
                if (!matchesArtifactFilter(options.inArtifact, label) ||
                    (options.exclude != null && matchesArtifactFilter(options.exclude, label))
                ) {
                    continue
                }
                for (entry in open.root.serviceEntryPaths()) {
                    val service = ServiceEntries.serviceName(entry) ?: continue
                    val bytes = try {
                        open.root.openResource(entry).use { it.readBytes() }
                    } catch (_: Exception) {
                        continue
                    }
                    for (provider in ServiceEntries.parseProviders(bytes)) {
                        if (pattern.isNotEmpty() &&
                            !matchesServicePattern(pattern, service, provider, options)
                        ) {
                            continue
                        }
                        hits.add(
                            ServiceHit(
                                service = service,
                                provider = provider,
                                artifact = label,
                            ),
                        )
                    }
                }
            }
        } finally {
            opened.forEach { it.root.close() }
        }
        if (hits.isEmpty()) {
            val detail = if (pattern.isEmpty()) {
                "no services found"
            } else {
                "no services matching '$pattern'"
            }
            return ServiceOutcome.Failure(
                ErrorResult.notFound(pattern, detail = detail + skippedNestedNote(opened)),
            )
        }
        // Deterministic: artifact, service, provider (D-007).
        hits.sortWith(
            compareBy(
                { it.artifact },
                { it.service },
                { it.provider },
            ),
        )
        return ServiceOutcome.ServiceList(
            buildServiceListing(
                query = pattern,
                hits = hits,
                limit = options.limit,
                warnings = skippedNestedWarnings(opened),
            ),
        )
    }

    /**
     * Pattern match for one service registration: hits when [pattern] matches
     * the service interface FQN **or** the provider class FQN. Never throws.
     */
    private fun matchesServicePattern(
        pattern: String,
        service: String,
        provider: String,
        options: ServiceOptions,
    ): Boolean =
        matchesServiceName(pattern, service, options) ||
            matchesServiceName(pattern, provider, options)

    private fun matchesServiceName(
        pattern: String,
        name: String,
        options: ServiceOptions,
    ): Boolean {
        if (options.regex) return SymbolSearch.matchesRegex(pattern, name)
        return if (options.ignoreCase) {
            name.contains(pattern, ignoreCase = true)
        } else {
            name.contains(pattern)
        }
    }

    // -- modules (issue #25 module-info slice) -------------------------------------

    /**
     * Options for `modules`: how to match the optional pattern and how much of
     * the workspace to cover. An empty pattern lists every module descriptor.
     */
    public data class ModuleOptions(
        public val regex: Boolean = false,
        public val ignoreCase: Boolean = false,
        public val inArtifact: String? = null,
        public val exclude: String? = null,
        public val limit: Int = DEFAULT_MODULES_LIMIT,
    )

    /**
     * Answers `modules [pattern]`: every `module-info.class` across the
     * workspace's binary roots (issue #25 module-info slice).
     *
     * Live-roots scan — no persistent index, no class load. An empty / blank
     * [rawPattern] lists every descriptor; a non-empty pattern matches the
     * module name, an exported/opened package, a `uses`/`provides` service,
     * or a provider class (substring by default). A valid miss is exit 1.
     */
    public fun modules(
        rawPattern: String?,
        roots: RootsSpec,
        options: ModuleOptions = ModuleOptions(),
    ): ServiceOutcome {
        val pattern = rawPattern?.trim().orEmpty()
        if (options.limit < 0) {
            return failure(3, pattern, "usage error: --limit must be >= 0, got ${options.limit}")
        }
        if (options.regex) {
            if (pattern.isEmpty()) {
                return failure(3, pattern, "usage error: --regex needs a non-empty pattern")
            }
            if (!SymbolSearch.isValidRegex(pattern)) {
                return failure(3, pattern, "usage error: invalid --regex pattern '$pattern'")
            }
        }
        if (roots.jarSpecs.isEmpty() && !roots.includeJdk) {
            return failure(
                4,
                pattern,
                "no workspace: no --jars given, no workspace selected (-w <name>, " +
                    "JDX_WORKSPACE, jdx ws use) and --no-jdk set " +
                    "(pass --jars <path>, select a workspace, or drop --no-jdk)",
            )
        }
        return try {
            executeModules(pattern, roots, options)
        } catch (e: ArtifactReadException) {
            failure(5, pattern, e.message ?: "artifact read error")
        } catch (e: Exception) {
            caught(pattern, e)
        }
    }

    /**
     * Serves `modules`: walks every open root's [ArtifactRoot.moduleInfoPaths],
     * parses each descriptor, and filters by [pattern]. Unreadable /
     * non-module bytes are skipped (degrade, don't fail).
     */
    private fun executeModules(
        pattern: String,
        roots: RootsSpec,
        options: ModuleOptions,
    ): ServiceOutcome {
        val opened = openRoots(roots)
        val hits = mutableListOf<ModuleHit>()
        try {
            for (open in opened) {
                val label = open.root.displayName
                if (!matchesArtifactFilter(options.inArtifact, label) ||
                    (options.exclude != null && matchesArtifactFilter(options.exclude, label))
                ) {
                    continue
                }
                for (entry in open.root.moduleInfoPaths()) {
                    val bytes = try {
                        open.root.openModuleInfo(entry).use { it.readBytes() }
                    } catch (_: Exception) {
                        continue
                    }
                    val parsed = ModuleInfoReader.read(bytes) ?: continue
                    val hit = toModuleHit(parsed, label)
                    if (pattern.isNotEmpty() && !matchesModulePattern(pattern, hit, options)) {
                        continue
                    }
                    hits.add(hit)
                }
            }
        } finally {
            opened.forEach { it.root.close() }
        }
        if (hits.isEmpty()) {
            val detail = if (pattern.isEmpty()) {
                "no modules found"
            } else {
                "no modules matching '$pattern'"
            }
            return ServiceOutcome.Failure(
                ErrorResult.notFound(pattern, detail = detail + skippedNestedNote(opened)),
            )
        }
        // Deterministic: artifact, name (D-007).
        hits.sortWith(compareBy({ it.artifact }, { it.name }))
        return ServiceOutcome.ModuleList(
            buildModuleListing(
                query = pattern,
                hits = hits,
                limit = options.limit,
                warnings = skippedNestedWarnings(opened),
            ),
        )
    }

    private fun toModuleHit(parsed: ModuleInfoReader.ParsedModule, artifact: String): ModuleHit =
        ModuleHit(
            name = parsed.name,
            artifact = artifact,
            open = parsed.open,
            version = parsed.version,
            requires = parsed.requires.map { ModuleRequire(it.module, it.flags) },
            exports = parsed.exports.map { ModulePackageTarget(it.packageName, it.to) },
            opens = parsed.opens.map { ModulePackageTarget(it.packageName, it.to) },
            uses = parsed.uses,
            provides = parsed.provides.map { ModuleProvide(it.service, it.providers) },
        )

    /**
     * Pattern match for one module: hits when [pattern] matches the module
     * name, an export/open package, a uses/provides service, or a provider.
     */
    private fun matchesModulePattern(
        pattern: String,
        hit: ModuleHit,
        options: ModuleOptions,
    ): Boolean {
        if (matchesModuleName(pattern, hit.name, options)) return true
        for (exp in hit.exports) {
            if (matchesModuleName(pattern, exp.packageName, options)) return true
        }
        for (opn in hit.opens) {
            if (matchesModuleName(pattern, opn.packageName, options)) return true
        }
        for (use in hit.uses) {
            if (matchesModuleName(pattern, use, options)) return true
        }
        for (prov in hit.provides) {
            if (matchesModuleName(pattern, prov.service, options)) return true
            for (provider in prov.providers) {
                if (matchesModuleName(pattern, provider, options)) return true
            }
        }
        return false
    }

    private fun matchesModuleName(
        pattern: String,
        name: String,
        options: ModuleOptions,
    ): Boolean {
        if (options.regex) return SymbolSearch.matchesRegex(pattern, name)
        return if (options.ignoreCase) {
            name.contains(pattern, ignoreCase = true)
        } else {
            name.contains(pattern)
        }
    }

    // -- manifest (issue #25 manifest slice) ---------------------------------------

    /**
     * Options for `manifest`: how to match the optional pattern and how much of
     * the workspace to cover. An empty pattern lists every attribute in the
     * selected section (main by default; per-entry with [entries]).
     */
    public data class ManifestOptions(
        public val regex: Boolean = false,
        public val ignoreCase: Boolean = false,
        public val inArtifact: String? = null,
        public val exclude: String? = null,
        public val limit: Int = DEFAULT_MANIFEST_LIMIT,
        /** When true, list per-entry (JarEntry) attributes instead of main. */
        public val entries: Boolean = false,
    )

    /**
     * Answers `manifest [pattern]`: every base `META-INF/MANIFEST.MF`
     * attribute across the workspace's binary roots (issue #25).
     *
     * Live-roots scan — no persistent index, no class load. Default lists
     * **main** attributes; `--entries` switches to per-entry (JarEntry)
     * sections (`Name: path` + digests / Content-Type / …). An empty / blank
     * [rawPattern] lists every attribute in that section; a non-empty pattern
     * matches the attribute name **or** value (and, with `--entries`, the
     * entry path) — substring by default. A valid miss is exit 1. Arbitrary
     * resource content extraction remains a later slice.
     */
    public fun manifest(
        rawPattern: String?,
        roots: RootsSpec,
        options: ManifestOptions = ManifestOptions(),
    ): ServiceOutcome {
        val pattern = rawPattern?.trim().orEmpty()
        if (options.limit < 0) {
            return failure(3, pattern, "usage error: --limit must be >= 0, got ${options.limit}")
        }
        if (options.regex) {
            if (pattern.isEmpty()) {
                return failure(3, pattern, "usage error: --regex needs a non-empty pattern")
            }
            if (!SymbolSearch.isValidRegex(pattern)) {
                return failure(3, pattern, "usage error: invalid --regex pattern '$pattern'")
            }
        }
        if (roots.jarSpecs.isEmpty() && !roots.includeJdk) {
            return failure(
                4,
                pattern,
                "no workspace: no --jars given, no workspace selected (-w <name>, " +
                    "JDX_WORKSPACE, jdx ws use) and --no-jdk set " +
                    "(pass --jars <path>, select a workspace, or drop --no-jdk)",
            )
        }
        return try {
            executeManifest(pattern, roots, options)
        } catch (e: ArtifactReadException) {
            failure(5, pattern, e.message ?: "artifact read error")
        } catch (e: Exception) {
            caught(pattern, e)
        }
    }

    /**
     * Serves `manifest`: walks every open root's [ArtifactRoot.manifestPaths],
     * parses main or per-entry attributes, and filters by [pattern].
     * Unreadable / corrupt manifests are skipped (degrade, don't fail).
     */
    private fun executeManifest(
        pattern: String,
        roots: RootsSpec,
        options: ManifestOptions,
    ): ServiceOutcome {
        val opened = openRoots(roots)
        val hits = mutableListOf<ManifestHit>()
        try {
            for (open in opened) {
                val label = open.root.displayName
                if (!matchesArtifactFilter(options.inArtifact, label) ||
                    (options.exclude != null && matchesArtifactFilter(options.exclude, label))
                ) {
                    continue
                }
                for (manifestPath in open.root.manifestPaths()) {
                    val bytes = try {
                        open.root.openManifest(manifestPath).use { it.readBytes() }
                    } catch (_: Exception) {
                        continue
                    }
                    if (options.entries) {
                        for (row in ManifestEntries.parseEntryAttributes(bytes)) {
                            if (pattern.isNotEmpty() &&
                                !matchesManifestPattern(
                                    pattern,
                                    row.name,
                                    row.value,
                                    options,
                                    entry = row.entry,
                                )
                            ) {
                                continue
                            }
                            hits.add(
                                ManifestHit(
                                    name = row.name,
                                    value = row.value,
                                    artifact = label,
                                    entry = row.entry,
                                ),
                            )
                        }
                    } else {
                        for ((name, value) in ManifestEntries.parseMainAttributes(bytes)) {
                            if (pattern.isNotEmpty() &&
                                !matchesManifestPattern(pattern, name, value, options)
                            ) {
                                continue
                            }
                            hits.add(
                                ManifestHit(
                                    name = name,
                                    value = value,
                                    artifact = label,
                                ),
                            )
                        }
                    }
                }
            }
        } finally {
            opened.forEach { it.root.close() }
        }
        if (hits.isEmpty()) {
            val detail = if (pattern.isEmpty()) {
                "no manifests found"
            } else {
                "no manifest attributes matching '$pattern'"
            }
            return ServiceOutcome.Failure(
                ErrorResult.notFound(pattern, detail = detail + skippedNestedNote(opened)),
            )
        }
        // Deterministic: artifact, entry (nulls first), name (D-007).
        hits.sortWith(compareBy({ it.artifact }, { it.entry ?: "" }, { it.name }))
        return ServiceOutcome.ManifestList(
            buildManifestListing(
                query = pattern,
                hits = hits,
                limit = options.limit,
                warnings = skippedNestedWarnings(opened),
            ),
        )
    }

    /**
     * Pattern match for one attribute: hits when [pattern] matches the
     * attribute name **or** value (and optionally the [entry] path). Never
     * throws.
     */
    private fun matchesManifestPattern(
        pattern: String,
        name: String,
        value: String,
        options: ManifestOptions,
        entry: String? = null,
    ): Boolean =
        matchesManifestText(pattern, name, options) ||
            matchesManifestText(pattern, value, options) ||
            (entry != null && matchesManifestText(pattern, entry, options))

    private fun matchesManifestText(
        pattern: String,
        text: String,
        options: ManifestOptions,
    ): Boolean {
        if (options.regex) return SymbolSearch.matchesRegex(pattern, text)
        return if (options.ignoreCase) {
            text.contains(pattern, ignoreCase = true)
        } else {
            text.contains(pattern)
        }
    }

    // -- resources (issue #25 resource-listing slice) ------------------------------

    /**
     * Options for `resources`: how to match the optional pattern and how much
     * of the workspace to cover. An empty pattern lists every non-class path.
     * [cat] switches to content extraction for a unique match; [maxLines]
     * caps shown text lines under `--cat` (ignored in listing mode).
     * [check] (issue #179) validates the matching well-known metadata files
     * instead of listing or printing them; it never combines with [cat].
     */
    public data class ResourceOptions(
        public val regex: Boolean = false,
        public val ignoreCase: Boolean = false,
        public val inArtifact: String? = null,
        public val exclude: String? = null,
        public val limit: Int = DEFAULT_RESOURCES_LIMIT,
        public val cat: Boolean = false,
        public val maxLines: Int = DEFAULT_RESOURCE_MAX_LINES,
        public val check: Boolean = false,
    )

    /**
     * Answers `resources [pattern]`: every non-class resource path across the
     * workspace's binary roots (issue #25), or with `--cat` the text contents
     * of the unique matching path.
     *
     * Live-roots scan — no persistent index, no class load. An empty / blank
     * [rawPattern] lists every resource (listing mode only); a non-empty
     * pattern matches the entry path (substring by default). A valid miss is
     * exit 1. Under `--cat`, zero matches → exit 1, two or more → exit 2 with
     * `path --in artifact` candidates (never guess), binary payloads refuse
     * to dump bytes. Versioned paths under `META-INF/versions/` are listed /
     * opened as stored.
     */
    public fun resources(
        rawPattern: String?,
        roots: RootsSpec,
        options: ResourceOptions = ResourceOptions(),
    ): ServiceOutcome {
        val pattern = rawPattern?.trim().orEmpty()
        if (options.limit < 0) {
            return failure(3, pattern, "usage error: --limit must be >= 0, got ${options.limit}")
        }
        if (options.maxLines < 0) {
            return failure(3, pattern, "usage error: --max-lines must be >= 0, got ${options.maxLines}")
        }
        if (options.check && options.cat) {
            return failure(3, pattern, "usage error: --check and --cat cannot be combined (--cat prints a file raw)")
        }
        if (options.cat && pattern.isEmpty()) {
            return failure(3, pattern, "usage error: --cat needs a non-empty pattern")
        }
        if (options.regex) {
            if (pattern.isEmpty()) {
                return failure(3, pattern, "usage error: --regex needs a non-empty pattern")
            }
            if (!SymbolSearch.isValidRegex(pattern)) {
                return failure(3, pattern, "usage error: invalid --regex pattern '$pattern'")
            }
        }
        if (roots.jarSpecs.isEmpty() && !roots.includeJdk) {
            return failure(
                4,
                pattern,
                "no workspace: no --jars given, no workspace selected (-w <name>, " +
                    "JDX_WORKSPACE, jdx ws use) and --no-jdk set " +
                    "(pass --jars <path>, select a workspace, or drop --no-jdk)",
            )
        }
        return try {
            executeResources(pattern, roots, options)
        } catch (e: ArtifactReadException) {
            failure(5, pattern, e.message ?: "artifact read error")
        } catch (e: Exception) {
            caught(pattern, e)
        }
    }

    /**
     * Serves `resources`: walks every open root's [ArtifactRoot.resourceEntryPaths]
     * and filters by [pattern]. Listing mode never opens entry bytes; `--cat`
     * opens exactly one match (or exits 2 when ambiguous).
     */
    private fun executeResources(
        pattern: String,
        roots: RootsSpec,
        options: ResourceOptions,
    ): ServiceOutcome {
        val opened = openRoots(roots)
        // Pair each hit with the open-root index so --cat does not re-resolve
        // by displayName (labels can collide across roots).
        val hits = mutableListOf<Pair<ResourceHit, Int>>()
        try {
            for ((rootIndex, open) in opened.withIndex()) {
                val label = open.root.displayName
                if (!matchesArtifactFilter(options.inArtifact, label) ||
                    (options.exclude != null && matchesArtifactFilter(options.exclude, label))
                ) {
                    continue
                }
                for (path in open.root.resourceEntryPaths()) {
                    if (pattern.isNotEmpty() && !matchesResourcePattern(pattern, path, options)) {
                        continue
                    }
                    hits.add(ResourceHit(path = path, artifact = label) to rootIndex)
                }
            }
            if (options.check) return executeResourceCheck(pattern, opened, options)
            if (hits.isEmpty()) {
                val detail = if (pattern.isEmpty()) {
                    "no resources found"
                } else {
                    "no resources matching '$pattern'"
                }
                return ServiceOutcome.Failure(
                    ErrorResult.notFound(pattern, detail = detail + skippedNestedNote(opened)),
                )
            }
            // Deterministic: artifact, path (D-007).
            hits.sortWith(compareBy({ it.first.artifact }, { it.first.path }))
            if (!options.cat) {
                return ServiceOutcome.ResourceList(
                    buildResourceListing(
                        query = pattern,
                        hits = hits.map { it.first },
                        limit = options.limit,
                        warnings = skippedNestedWarnings(opened),
                    ),
                )
            }
            // Under --cat, an exact path match (respecting --ignore-case) wins
            // over broader substring hits so typing the full path is not exit 2
            // when a versioned copy also contains that substring. Regex mode
            // keeps every match — never silently drop a regex hit.
            val catHits = if (!options.regex && hits.size > 1) {
                val exact = hits.filter { (hit, _) ->
                    if (options.ignoreCase) hit.path.equals(pattern, ignoreCase = true)
                    else hit.path == pattern
                }
                if (exact.isNotEmpty()) exact else hits
            } else {
                hits
            }
            if (catHits.size > 1) {
                return ServiceOutcome.Failure(
                    ErrorResult.ambiguous(pattern, catHits.map { it.first.catCandidate() }),
                )
            }
            val (hit, rootIndex) = catHits.single()
            val open = opened[rootIndex]
            val bytes = try {
                open.root.openResource(hit.path).use { it.readBytes() }
            } catch (e: ArtifactReadException) {
                throw e
            } catch (e: Exception) {
                throw ArtifactReadException(
                    "cannot read resource '${hit.path}' from ${hit.artifact}: " +
                        (e.message ?: e.javaClass.simpleName),
                    e,
                )
            }
            val provenance = listOf(
                Provenance(
                    artifact = hit.artifact,
                    origin = Origin.BYTECODE,
                    file = hit.path,
                ),
            )
            val text = ResourceEntries.decodeText(bytes)
            return if (text == null) {
                ServiceOutcome.ResourceCat(
                    buildBinaryResourceContent(
                        query = pattern,
                        path = hit.path,
                        artifact = hit.artifact,
                        sizeBytes = bytes.size.toLong(),
                        provenance = provenance,
                    ),
                )
            } else {
                ServiceOutcome.ResourceCat(
                    buildResourceContent(
                        query = pattern,
                        path = hit.path,
                        artifact = hit.artifact,
                        sizeBytes = bytes.size.toLong(),
                        fileLines = splitResourceLines(text),
                        maxLines = options.maxLines,
                        provenance = provenance,
                    ),
                )
            }
        } finally {
            opened.forEach { it.root.close() }
        }
    }

    /**
     * Serves `resources --check` (issue #179): validates every well-known
     * metadata file ([MetadataChecker.kindOf]) in the artifacts that pass
     * `--in` / `--exclude` and match the optional pattern, plus the mixin
     * configs those files name. Class and dependency presence is judged
     * against every opened root, including nested jars the index already
     * opens (issue #201), so `--jars` supplies the context; so are the
     * versions that satisfy a declared range (issue #199). Findings
     * are reported, never thrown: exit 0 whenever at least one metadata file
     * was checked, exit 1 when none matched. Nothing is downloaded or loaded.
     */
    private fun executeResourceCheck(
        pattern: String,
        opened: List<OpenRoot>,
        options: ResourceOptions,
    ): ServiceOutcome {
        val classes = HashSet<String>()
        val resourcesByRoot = opened.map { it.root.resourceEntryPaths().toHashSet() }
        for (open in opened) {
            for (entry in open.root.classEntryPaths()) {
                if (entry.endsWith(".class")) classes.add(entry.removeSuffix(".class").replace('/', '.'))
            }
        }
        // Mod ids every opened jar declares, including nested jars the index
        // already opens (issue #201: META-INF/jars, META-INF/jarjar,
        // BOOT-INF/lib, WEB-INF/lib). --in / --exclude filter which files are
        // reported, not which ids satisfy a dependency.
        // Versions per id feed the version-range check (issue #199); a Forge
        // ${file.jarVersion} reads the jar's Implementation-Version.
        val modIds = HashSet<String>()
        val modVersions = HashMap<String, MutableSet<String>>()
        for ((index, open) in opened.withIndex()) {
            var jarVersion: String? = null
            var jarVersionRead = false
            for (path in resourcesByRoot[index]) {
                val kind = MetadataChecker.kindOf(path)
                    ?.takeIf { it != MetadataChecker.Kind.MIXIN_CONFIG } ?: continue
                val bytes = readResourceBytes(open, path) ?: continue
                modIds.addAll(MetadataChecker.declaredIds(kind, bytes))
                if (!jarVersionRead && (kind == MetadataChecker.Kind.FORGE || kind == MetadataChecker.Kind.NEOFORGE)) {
                    jarVersionRead = true
                    jarVersion = readResourceBytes(open, "META-INF/MANIFEST.MF")?.let { manifestBytes ->
                        runCatching {
                            java.util.jar.Manifest(manifestBytes.inputStream()).mainAttributes.getValue("Implementation-Version")
                        }.getOrNull()
                    }
                }
                for ((id, version) in MetadataChecker.declaredVersions(kind, bytes, jarVersion)) {
                    modVersions.getOrPut(id) { sortedSetOf() }.add(version)
                }
            }
        }
        val checked = mutableListOf<CheckedMetadata>()
        val provenance = mutableListOf<Provenance>()
        for ((index, open) in opened.withIndex()) {
            val label = open.root.displayName
            if (!matchesArtifactFilter(options.inArtifact, label) ||
                (options.exclude != null && matchesArtifactFilter(options.exclude, label))
            ) {
                continue
            }
            val present = resourcesByRoot[index]
            val ctx = MetadataChecker.Context(
                classExists = { it in classes },
                resourceExists = { it in present },
                modIds = modIds,
                modVersions = modVersions,
            )
            val targets = LinkedHashMap<String, MetadataChecker.Kind>()
            for (path in present.sorted()) {
                val kind = MetadataChecker.kindOf(path) ?: continue
                if (pattern.isNotEmpty() && !matchesResourcePattern(pattern, path, options)) continue
                targets[path] = kind
            }
            // A mixin config a matched mod file names is checked with it.
            for ((path, kind) in targets.entries.toList()) {
                if (kind == MetadataChecker.Kind.MIXIN_CONFIG) continue
                val bytes = readResourceBytes(open, path) ?: continue
                for (config in MetadataChecker.referencedMixinConfigs(kind, bytes)) {
                    if (config in present) targets.putIfAbsent(config, MetadataChecker.Kind.MIXIN_CONFIG)
                }
            }
            for ((path, kind) in targets) {
                val bytes = readResourceBytes(open, path)
                val findings = if (bytes == null) {
                    listOf(MetadataChecker.Finding.error("could not be read from the artifact"))
                } else {
                    MetadataChecker.check(kind, bytes, ctx)
                }
                checked.add(
                    CheckedMetadata(
                        path = path,
                        artifact = label,
                        kind = kind.label,
                        findings = findings.map { MetadataFinding(it.severity, it.message) },
                    ),
                )
                provenance.add(Provenance(artifact = label, origin = Origin.BYTECODE, file = path))
            }
        }
        if (checked.isEmpty()) {
            val detail = if (pattern.isEmpty()) {
                "no mod metadata found (fabric.mod.json, quilt.mod.json, mods.toml, neoforge.mods.toml, mixin configs)"
            } else {
                "no mod metadata matching '$pattern'"
            }
            return ServiceOutcome.Failure(
                ErrorResult.notFound(pattern, detail = detail + skippedNestedNote(opened)),
            )
        }
        checked.sortWith(compareBy({ it.artifact }, { it.path }))
        return ServiceOutcome.ResourceCheck(
            buildResourceCheckReport(
                query = pattern,
                files = checked,
                limit = options.limit,
                warnings = skippedNestedWarnings(opened),
                provenance = provenance.take(options.limit.coerceAtLeast(0)),
            ),
        )
    }

    /** One resource's bytes, or `null` when it cannot be read (the caller reports that as a finding). */
    private fun readResourceBytes(open: OpenRoot, path: String): ByteArray? =
        try {
            open.root.openResource(path).use { it.readBytes() }
        } catch (_: Exception) {
            null
        }

    /**
     * A `resources` pattern with `*` or `?` is a glob, not a substring
     * (issue #166): `'*.mixins.json'` used to match nothing because no path
     * contains a literal `*`. Never under `--regex`.
     */
    internal fun isResourceGlob(pattern: String): Boolean =
        pattern.any { it == '*' || it == '?' }

    /**
     * Glob match for one resource path: `*` and `?` stay inside one path
     * segment, `**` crosses `/`. A glob without `/` matches the file name as
     * well as the whole path, so `'*.mixins.json'` finds a mixin config at
     * any depth. Every other character is literal. Pure, never throws.
     */
    internal fun matchesResourceGlob(glob: String, path: String, ignoreCase: Boolean): Boolean {
        val regex = buildString {
            var i = 0
            while (i < glob.length) {
                val c = glob[i]
                when {
                    c == '*' && i + 1 < glob.length && glob[i + 1] == '*' -> {
                        append(".*")
                        i++
                    }
                    c == '*' -> append("[^/]*")
                    c == '?' -> append("[^/]")
                    else -> append(Regex.escape(c.toString()))
                }
                i++
            }
        }
        val compiled = if (ignoreCase) Regex(regex, RegexOption.IGNORE_CASE) else Regex(regex)
        if (compiled.matches(path)) return true
        return '/' !in glob && compiled.matches(path.substringAfterLast('/'))
    }

    /** Pattern match for one resource path. Never throws. */
    private fun matchesResourcePattern(
        pattern: String,
        path: String,
        options: ResourceOptions,
    ): Boolean {
        if (options.regex) return SymbolSearch.matchesRegex(pattern, path)
        if (isResourceGlob(pattern)) return matchesResourceGlob(pattern, path, options.ignoreCase)
        return if (options.ignoreCase) {
            path.contains(pattern, ignoreCase = true)
        } else {
            path.contains(pattern)
        }
    }

    /**
     * Whether the caller's root pairs sources: the cheap `--prefer-sources`
     * signal (root presence, no parsing). Roots are opened once into
     * [sourceCache] and closed by the caller. Never throws: an unreadable
     * sources root reads as absent, and the row degrades to snippet-less.
     */
    private fun hasSampleSources(
        opened: List<OpenRoot>,
        sourceCache: MutableMap<Int, dev.jdx.sources.SourceRoot?>,
        rootIndex: Int?,
    ): Boolean {
        if (rootIndex == null) return false
        return runCatching {
            sourceCache.getOrPut(rootIndex) { openSourcesFor(opened[rootIndex]) } != null
        }.getOrDefault(false)
    }

    /**
     * One usages row plus the provenance needed to attach a `--context`
     * snippet after `--limit` truncation (issue #10).
     */
    /**
     * `usages --kind throw --sites` rows for one class (issue #313): one row
     * per `athrow` whose traced producer is statically typed [binary]. A
     * call-result producer is attributed by its declared return type and the
     * row says so; `unknown` producers are never attributed (no guessing —
     * `jdx flow <method>` shows them).
     */
    private fun throwSiteHits(bytes: ByteArray, owner: String, label: String, binary: String): List<UsageHit> {
        val hits = mutableListOf<UsageHit>()
        for (method in dev.jdx.index.flow.FlowAnalyzer.throwSites(bytes)) {
            for (exit in method.throws) {
                val matched = exit.values.filter { it.type == binary && it.kind != "unknown" }
                if (matched.isEmpty()) continue
                val via = matched.joinToString(" | ") { value ->
                    if (value.kind == "call") "${value.text()} (declared return type)" else value.text()
                }
                hits.add(
                    UsageHit(
                        fromRef = canonicalFromRef(owner, method.name, method.descriptor),
                        artifact = label,
                        kind = "throw",
                        targetRef = binary,
                        file = method.file,
                        line = exit.line,
                        via = via,
                    ),
                )
            }
        }
        return hits
    }

    /**
     * Issue #326: when `--exclude` left `usages` empty, re-scan only the
     * excluded artifacts ([excludedRows]) and, if they hold rows, say so
     * instead of "no usages ... in the workspace". Null when `--exclude` is
     * unset or the excluded artifacts hold nothing either.
     */
    private fun excludedUsagesDetail(
        target: String,
        options: UsageOptions,
        excludedRows: () -> List<PendingUsage>,
    ): String? {
        val glob = options.exclude ?: return null
        val rows = excludedRows()
        if (rows.isEmpty()) return null
        val artifacts = rows.map { it.hit.artifact }.distinct().sorted()
        val noun = if (rows.size == 1) "row" else "rows"
        val shown = artifacts.take(3).joinToString(", ") +
            if (artifacts.size > 3) ", +${artifacts.size - 3} more" else ""
        val hint = if (options.kind == UsageKindFilter.THROW && !options.sites) {
            "; --kind throw --sites lists athrow sites instead"
        } else {
            ""
        }
        return "no usages of '$target' outside excluded artifacts: ${rows.size} $noun in " +
            "--exclude '$glob' ($shown) (drop --exclude to list them$hint)"
    }

    private data class PendingUsage(
        val hit: UsageHit,
        val fromClass: String? = null,
        val rootIndex: Int? = null,
        val srcDir: java.nio.file.Path? = null,
    )

    /**
     * Inline `--context N` window for one usages row (issue #10): around the
     * bytecode [UsageHit.line] via paired sources, or around a `--src`
     * `path:line` mention from that directory. Any miss yields `null` and the
     * row stays location-only (degrade, don't fail). Never throws. Cap is
     * applied at render time ([MAX_SAMPLE_SNIPPET_LINES]).
     */
    private fun usageContextSnippet(
        hit: UsageHit,
        fromClass: String?,
        rootIndex: Int?,
        srcDir: java.nio.file.Path?,
        contextLines: Int,
        opened: List<OpenRoot>,
        sourceCache: MutableMap<Int, dev.jdx.sources.SourceRoot?>,
    ): SampleSnippet? {
        if (contextLines <= 0) return null
        return runCatching {
            when {
                fromClass != null && rootIndex != null -> {
                    val line = hit.line ?: return@runCatching null
                    val sources = sourceCache.getOrPut(rootIndex) { openSourcesFor(opened[rootIndex]) }
                        ?: return@runCatching null
                    val path = dev.jdx.sources.findJavaSourcePath(sources, fromClass)
                        ?: return@runCatching null
                    val fileLines = readSourceLines(sources, path) ?: return@runCatching null
                    sliceUsageContext(path, fileLines, line, contextLines)
                }
                srcDir != null -> {
                    val (relPath, line) = parseSourceMentionRef(hit.fromRef) ?: return@runCatching null
                    val file = srcDir.resolve(relPath)
                    if (!java.nio.file.Files.isRegularFile(file)) return@runCatching null
                    val text = java.nio.file.Files.readString(file)
                    val fileLines = splitTextLines(text)
                    sliceUsageContext(relPath, fileLines, line, contextLines)
                }
                else -> null
            }
        }.getOrNull()
    }

    /** `rel/path.java:42` → path + 1-based line; hostile shapes yield `null`. */
    private fun parseSourceMentionRef(fromRef: String): Pair<String, Int>? {
        val colon = fromRef.lastIndexOf(':')
        if (colon <= 0 || colon == fromRef.lastIndex) return null
        val line = fromRef.substring(colon + 1).toIntOrNull() ?: return null
        if (line < 1) return null
        val path = fromRef.substring(0, colon)
        if (path.isEmpty()) return null
        return path to line
    }

    /**
     * Pure window around [line] over [fileLines]: expands by [contextLines]
     * each side (clamped to the file). Empty / out-of-range lines yield null.
     */
    private fun sliceUsageContext(
        file: String,
        fileLines: List<String>,
        line: Int,
        contextLines: Int,
    ): SampleSnippet? {
        if (fileLines.isEmpty() || line < 1 || line > fileLines.size) return null
        val (displayStart, shown, _) = sliceSourceLines(
            fileLines,
            line,
            line,
            contextLines,
            maxLines = Int.MAX_VALUE,
        )
        if (shown.isEmpty()) return null
        val windowEnd = (line + contextLines.coerceAtLeast(0)).coerceAtMost(fileLines.size)
        return SampleSnippet(
            file = file,
            startLine = displayStart,
            endLine = windowEnd.coerceAtLeast(displayStart),
            lines = shown,
            truncated = false,
        )
    }

    /**
     * Slices the caller's enclosing method through its own paired sources
     * (best effort): any miss — no sources root, no file for the class,
     * unparseable member — yields `null` and the row renders snippet-less.
     * `.kt` callers slice through the shared [ktParser] (T-039); an
     * unavailable parser reads snippet-less too. Never throws.
     */
    private fun snippetForCaller(
        fromClass: String,
        fromMember: String,
        rootIndex: Int?,
        opened: List<OpenRoot>,
        sourceCache: MutableMap<Int, dev.jdx.sources.SourceRoot?>,
        ktParser: dev.jdx.sources.KotlinSourceParser? = null,
    ): SampleSnippet? {
        if (fromMember == "<clinit>") return null
        if (rootIndex == null) return null
        return runCatching {
            val sources = sourceCache.getOrPut(rootIndex) { openSourcesFor(opened[rootIndex]) }
                ?: return@runCatching null
            val declaring = (
                runCatching { typeNameFromBinaryName(fromClass) }.getOrNull() as? TypeName.ClassType
                ) ?: return@runCatching null
            val lookup = MemberSymbolRef(declaringType = declaring, name = fromMember)
            val found = when (
                val java = dev.jdx.sources.findJavaBodies(sources, lookup)
            ) {
                is dev.jdx.sources.JavaBodyResult.NoSource,
                is dev.jdx.sources.JavaBodyResult.NotJava,
                -> if (ktParser != null) {
                    dev.jdx.sources.findKotlinBodies(sources, lookup, ktParser)
                } else {
                    java
                }
                else -> java
            }
            when (found) {
                is dev.jdx.sources.JavaBodyResult.Found -> {
                    val body = found.bodies.firstOrNull() ?: return@runCatching null
                    SampleSnippet(
                        file = body.file,
                        startLine = body.startLine,
                        endLine = body.endLine,
                        lines = body.text.split("\n"),
                        truncated = false,
                    )
                }
                else -> null
            }
        }.getOrNull()
    }

    // -- signature execution (T-024) -----------------------------------------------

    /**
     * Serves `signature <member>`: resolves the declaring type from bytecode
     * (D-009) with the T-011 machinery, matches members with the shared
     * bytecode matcher, and renders one [SignatureLines] line per overload in
     * declaration order.
     */
    private fun executeSignature(
        memberRef: MemberSymbolRef,
        rawRef: String,
        roots: RootsSpec,
        options: SignatureOptions,
        candidateScope: Set<String>? = null,
    ): ServiceOutcome {
        val declaring = memberRef.declaringType as? TypeName.ClassType
            ?: return failure(3, rawRef, "usage error: signature takes a class member, got '$rawRef'")
        val opened = openRoots(roots)
        try {
            val binariesByRoot = opened.map { it.root.classEntryPaths().map(::entryToBinary).toSet() }
            val providers = mutableMapOf<String, MutableList<Int>>()
            binariesByRoot.forEachIndexed { index, binaries ->
                for (binary in binaries) providers.getOrPut(binary) { mutableListOf() }.add(index)
            }
            val allBinaries = providers.keys

            val candidates = matchCandidates(declaring, candidateScope ?: allBinaries)
            if (candidates.isEmpty()) {
                val suggestions = suggestSimilar(declaring.simpleName, allBinaries)
                return ServiceOutcome.Failure(ErrorResult.notFound(rawRef, suggestions, detail = gameJarHint(declaring.packageName, roots.extraWarnings)))
            }
            if (candidates.size > 1) {
                return ServiceOutcome.Failure(ErrorResult.ambiguous(rawRef, candidates))
            }
            val binary = candidates.single()
            val winner = providers.getValue(binary).first()

            val warnings = mutableListOf<Warning>()
            warnings.addAll(roots.extraWarnings)
            for (open in opened) warnings.addAll(open.root.warnings)
            val extraProviders = providers.getValue(binary).drop(1)
            if (extraProviders.isNotEmpty()) {
                val names = listOf(winner).plus(extraProviders).map { rootLabel(opened[it], binary) }
                warnings.add(
                    Warning(
                        code = WarningCode.DUPLICATE_FQN,
                        message = "$binary is provided by ${names.joinToString(", ")}; " +
                            "showing ${names.first()} (classpath order)",
                        subject = binary,
                    ),
                )
            }

            val workspace = Workspace(opened, providers, warnings, languageViews = true)
            val loaded = workspace.load(binary)
            if (loaded == null) {
                return failure(
                    5,
                    rawRef,
                    "artifact read error: $binary in ${rootLabel(opened[winner], binary)} cannot be parsed",
                )
            }
            val target = if (options.view == MemberView.JVM) loaded else withMixedInMembers(loaded, opened, providers)

            val bytecodeMatches = matchBytecodeMembers(
                target,
                memberRef,
                jvmView = options.view == MemberView.JVM,
                foldAccessors = true,
                workspace = workspace,
            )
                .filter { match -> options.includeSynthetic || !isSyntheticMember(match) }
            if (bytecodeMatches.isEmpty()) {
                if (memberRef.name == "<clinit>") {
                    return failure(3, rawRef, "usage error: static initialisers have no signature to show: '$rawRef'")
                }
                return ServiceOutcome.Failure(
                    ErrorResult.notFound(rawRef, suggestSimilarMember(target, memberRef.name, jvmView = options.view == MemberView.JVM)),
                )
            }

            val matchRefs = canonicalMemberRefs(target, bytecodeMatches, jvmView = options.view == MemberView.JVM)
            // Pair in declaration order first: `canonicalMemberRefs` sorts, and
            // zipping a sorted list against declaration-ordered matches swaps
            // refs whenever the orders differ (bridge/field siblings).
            val entries = bytecodeMatches.zip(orderedMemberRefs(target, bytecodeMatches, jvmView = options.view == MemberView.JVM)).map { (match, ref) ->
                when (match) {
                    is BytecodeMember.Method -> SignatureEntry(
                        canonicalRef = ref,
                        kind = if (match.info.name == "<init>") MemberKind.CONSTRUCTOR else MemberKind.METHOD,
                        signature = SignatureLines.methodLine(
                            member = match.info,
                            declaringSimpleName = target.name.simpleName,
                            kotlinView = kotlinViewOf(target, match.info, jvmView = options.view == MemberView.JVM),
                        ),
                        declaringType = binary,
                    )
                    is BytecodeMember.Field -> SignatureEntry(
                        canonicalRef = ref,
                        kind = MemberKind.FIELD,
                        signature = SignatureLines.fieldLine(match.info),
                        declaringType = binary,
                    )
                    // T-078 folded property: `property public final val T name`.
                    is BytecodeMember.Property -> SignatureEntry(
                        canonicalRef = ref,
                        kind = MemberKind.PROPERTY,
                        signature = SignatureLines.propertyLine(match.view),
                        declaringType = binary,
                    )
                }
            }
            val header = SymbolRefPrinter.print(MemberSymbolRef(target.name, memberRef.name))
            return ServiceOutcome.SignatureList(
                buildSignatureBlock(
                    query = header,
                    declaringType = binary,
                    entries = entries,
                    provenance = listOf(
                        Provenance(
                            artifact = rootLabel(opened[winner], binary),
                            origin = if (opened[winner].root.kind == ArtifactKind.JRT) Origin.JRT else Origin.BYTECODE,
                            release = classRelease(opened, winner, binary),
                        ),
                    ),
                    warnings = relevantTo(options.view, warnings).sortedBy { it.code },
                    maxSignatures = options.maxSignatures,
                ),
            )
        } finally {
            opened.forEach { it.root.close() }
        }
    }

    private fun executeFlow(
        memberRef: MemberSymbolRef,
        rawRef: String,
        roots: RootsSpec,
        options: FlowOptions,
        candidateScope: Set<String>?,
    ): ServiceOutcome {
        val declaring = memberRef.declaringType as? TypeName.ClassType
            ?: return failure(3, rawRef, "usage error: flow takes a class method, got '$rawRef'")
        if (memberRef.name == "<clinit>") {
            return failure(3, rawRef, "usage error: flow does not read static initialisers yet: '$rawRef'")
        }
        val opened = openRoots(roots)
        try {
            val providers = mutableMapOf<String, MutableList<Int>>()
            opened.forEachIndexed { index, open ->
                for (binary in open.root.classEntryPaths().map(::entryToBinary)) providers.getOrPut(binary) { mutableListOf() }.add(index)
            }
            val candidates = matchCandidates(declaring, candidateScope ?: providers.keys)
            if (candidates.isEmpty()) {
                val suggestions = suggestSimilar(declaring.simpleName, providers.keys)
                return ServiceOutcome.Failure(ErrorResult.notFound(rawRef, suggestions, detail = gameJarHint(declaring.packageName, roots.extraWarnings)))
            }
            if (candidates.size > 1) return ServiceOutcome.Failure(ErrorResult.ambiguous(rawRef, candidates))
            val binary = candidates.single()
            val winner = providers.getValue(binary).first()
            val warnings = mutableListOf<Warning>()
            warnings.addAll(roots.extraWarnings)
            for (open in opened) warnings.addAll(open.root.warnings)
            val extraProviders = providers.getValue(binary).drop(1)
            if (extraProviders.isNotEmpty()) {
                val names = listOf(winner).plus(extraProviders).map { rootLabel(opened[it], binary) }
                warnings.add(
                    Warning(
                        code = WarningCode.DUPLICATE_FQN,
                        message = "$binary is provided by ${names.joinToString(", ")}; showing ${names.first()} (classpath order)",
                        subject = binary,
                    ),
                )
            }
            val workspace = Workspace(opened, providers, warnings)
            val target = workspace.load(binary)
                ?: return failure(5, rawRef, "artifact read error: $binary in ${rootLabel(opened[winner], binary)} cannot be parsed")
            // JVM-exact matching: flow reads one JVM method, so Kotlin property
            // folding must not turn a getter query into a property.
            val all = matchBytecodeMembers(target, memberRef, jvmView = false, workspace = workspace)
            if (all.isNotEmpty() && all.none { it is BytecodeMember.Method }) {
                return failure(
                    3,
                    rawRef,
                    "usage error: flow takes a method, got a field or property '$rawRef' (jdx signature shows it)",
                )
            }
            val methods = all.filterIsInstance<BytecodeMember.Method>()
            val visible = methods.filter { !isSyntheticMember(it) }.ifEmpty { methods }
            if (visible.isEmpty()) {
                return ServiceOutcome.Failure(ErrorResult.notFound(rawRef, suggestSimilarMember(target, memberRef.name, jvmView = false)))
            }
            if (visible.size > 1) {
                return ServiceOutcome.Failure(ErrorResult.ambiguous(rawRef, canonicalMemberRefs(target, visible)))
            }
            val match = visible.single()
            val canonical = orderedMemberRefs(target, listOf(match)).single()
            val bytes = opened[winner].root.openClass(entryForBinary(binary)).use { it.readBytes() }
            val facts = FlowAnalyzer.analyze(bytes, match.info.name, match.info.descriptor.descriptor)
                ?: return failure(5, rawRef, "artifact read error: ${match.info.name} not found in the bytes of $binary")
            facts.failure?.let { warnings.add(Warning(WarningCode.CORRUPT_CLASS, it, binary)) }
            return ServiceOutcome.Flow(
                buildFlowReport(
                    query = canonical,
                    declaringType = binary,
                    file = facts.file,
                    hasCode = facts.hasCode,
                    declaredThrows = facts.declaredThrows,
                    exits = facts.exits,
                    handlers = facts.handlers,
                    provenance = listOf(
                        Provenance(
                            artifact = rootLabel(opened[winner], binary),
                            origin = if (opened[winner].root.kind == ArtifactKind.JRT) Origin.JRT else Origin.BYTECODE,
                            release = classRelease(opened, winner, binary),
                        ),
                    ),
                    warnings = warnings.sortedBy { it.code },
                    limit = options.limit,
                ),
            )
        } finally {
            opened.forEach { it.root.close() }
        }
    }

    /**
     * Bridge/synthetic members are compiler output, not source API (T-009):
     * hidden from `signature` unless `--include-synthetic`. The bridge bit
     * shares its mask with `VOLATILE`, so it is only meaningful on methods —
     * fields check `SYNTHETIC` alone (mirrors `MemberResolver`).
     */
    private fun isSyntheticMember(match: BytecodeMember): Boolean = when (match) {
        is BytecodeMember.Method ->
            match.info.access.has(AccessFlag.SYNTHETIC) || match.info.access.has(AccessFlag.BRIDGE)
        is BytecodeMember.Field ->
            match.info.access.has(AccessFlag.SYNTHETIC)
        // T-078 properties are source API, never synthetic.
        is BytecodeMember.Property -> false
    }

    // -- doc execution (T-025) -------------------------------------------------------

    /**
     * Serves `doc <symbol>`: resolves the declaring type from bytecode (D-009),
     * then renders the winning root's paired-sources javadoc — a member's own
     * comment, else the nearest documenting supertype's (methods only, D-037).
     */
    private fun executeDoc(
        ref: SymbolRef,
        rawRef: String,
        roots: RootsSpec,
        options: DocOptions,
        candidateScope: Set<String>? = null,
    ): ServiceOutcome {
        val declaring = when (ref) {
            is MemberSymbolRef -> ref.declaringType as? TypeName.ClassType
            is TypeSymbolRef -> ref.type as? TypeName.ClassType
            else -> null
        } ?: return failure(3, rawRef, "usage error: doc takes a class member or type, got '$rawRef'")
        val opened = openRoots(roots)
        // One Kotlin parser per command (T-039): cheap to open, and the
        // ~1 s PSI init happens at most once, on the first `.kt` parse.
        val ktParser = openKotlinParserFor(
            options.kotlinUserHome,
            options.kotlinSidecarOs,
            options.kotlinSidecarEnv,
        )
        try {
            val binariesByRoot = opened.map { it.root.classEntryPaths().map(::entryToBinary).toSet() }
            val providers = mutableMapOf<String, MutableList<Int>>()
            binariesByRoot.forEachIndexed { index, binaries ->
                for (binary in binaries) providers.getOrPut(binary) { mutableListOf() }.add(index)
            }
            val allBinaries = providers.keys

            val candidates = matchCandidates(declaring, candidateScope ?: allBinaries)
            if (candidates.isEmpty()) {
                val suggestions = suggestSimilar(declaring.simpleName, allBinaries)
                return ServiceOutcome.Failure(ErrorResult.notFound(rawRef, suggestions, detail = gameJarHint(declaring.packageName, roots.extraWarnings)))
            }
            if (candidates.size > 1) {
                return ServiceOutcome.Failure(ErrorResult.ambiguous(rawRef, candidates))
            }
            val binary = candidates.single()
            val winner = providers.getValue(binary).first()

            val warnings = mutableListOf<Warning>()
            warnings.addAll(roots.extraWarnings)
            for (open in opened) warnings.addAll(open.root.warnings)
            val extraProviders = providers.getValue(binary).drop(1)
            if (extraProviders.isNotEmpty()) {
                val names = listOf(winner).plus(extraProviders).map { rootLabel(opened[it], binary) }
                warnings.add(
                    Warning(
                        code = WarningCode.DUPLICATE_FQN,
                        message = "$binary is provided by ${names.joinToString(", ")}; " +
                            "showing ${names.first()} (classpath order)",
                        subject = binary,
                    ),
                )
            }

            val workspace = Workspace(opened, providers, warnings)
            val target = workspace.load(binary)
            if (target == null) {
                return failure(
                    5,
                    rawRef,
                    "artifact read error: $binary in ${rootLabel(opened[winner], binary)} cannot be parsed",
                )
            }

            if (target.isScala) {
                val winner = providers.getValue(binary).first()
                return scalaDocOutcome(
                    ref as? MemberSymbolRef, rawRef, target, workspace, opened[winner], warnings, options,
                    classRelease(opened, winner, binary),
                )
            }
            return if (ref is MemberSymbolRef) {
                memberDocOutcome(ref, rawRef, binary, target, workspace, opened, providers, warnings, options, ktParser)
            } else {
                typeDocOutcome(binary, rawRef, target, opened, providers, warnings, options, ktParser)
            }
        } finally {
            opened.forEach { it.root.close() }
            runCatching { ktParser.close() }
        }
    }

    /**
     * Serves a member's doc: the member's own comment, else the nearest
     * documenting supertype's (methods only — fields hide and constructors
     * are never inherited, D-037). Overload ambiguity is structural (D-009):
     * decided from bytecode before any source is read.
     */
    private fun memberDocOutcome(
        memberRef: MemberSymbolRef,
        rawRef: String,
        binary: String,
        target: ClassInfo,
        workspace: Workspace,
        opened: List<OpenRoot>,
        providers: Map<String, List<Int>>,
        warnings: List<Warning>,
        options: DocOptions,
        // Shared Kotlin parser (T-039), opened once per `doc` command.
        ktParser: dev.jdx.sources.KotlinSourceParser,
    ): ServiceOutcome {
        val bytecodeMatches = matchBytecodeMembers(target, memberRef, workspace = workspace)
        if (bytecodeMatches.isEmpty()) {
            if (memberRef.name == "<clinit>") {
                return failure(3, rawRef, "usage error: static initialisers have no documentation to show: '$rawRef'")
            }
            return ServiceOutcome.Failure(
                ErrorResult.notFound(rawRef, suggestSimilarMember(target, memberRef.name)),
            )
        }
        val specified = memberRef.parameterTypes != null
        val matchRefs = canonicalMemberRefs(target, bytecodeMatches)
        if (!specified && bytecodeMatches.size > 1) {
            return ServiceOutcome.Failure(ErrorResult.ambiguous(rawRef, matchRefs))
        }
        if (specified && bytecodeMatches.size > 1 && memberRef.returnType == null) {
            return ServiceOutcome.Failure(ErrorResult.ambiguous(rawRef, matchRefs))
        }
        // Properties read their KDoc off the `KtProperty` declaration (T-039):
        // the flow below serves them — a JVM-spelled accessor query lands on
        // the property through the alias mapping, never the synthetic getter.
        // Only real methods inherit docs (D-037): the first non-synthetic one
        // (bridge pairs share one source declaration — either spelling walks).
        val primaryMethod = bytecodeMatches.filterIsInstance<BytecodeMember.Method>()
            .firstOrNull { it.info.name != "<init>" && !isSyntheticMember(it) }
            ?: bytecodeMatches.filterIsInstance<BytecodeMember.Method>().firstOrNull { it.info.name != "<init>" }

        val effectiveRef = memberRef.copy(declaringType = target.name)
        // Source lookup spellings: the query as written, plus — for generic
        // members queried in erased form — the generic signature's own
        // spellings, which is what the source text actually says (D-009).
        val lookupRefs = sourceLookupRefs(target, effectiveRef, bytecodeMatches)
        val canonicalRef = matchRefs.singleOrNull() ?: SymbolRefPrinter.print(
            MemberSymbolRef(
                declaringType = target.name,
                name = memberRef.name,
                parameterTypes = memberRef.parameterTypes,
            ),
        )
        val winner = providers.getValue(binary).first()
        val label = rootLabel(opened[winner], binary)
        val sources = openSourcesFor(opened[winner])
            ?: return ServiceOutcome.Failure(
                ErrorResult.notFound(
                    rawRef,
                    detail = "no sources for $binary in " +
                        "${rootLabel(opened[winner], binary)} " +
                        "(decompilation not yet implemented, T-026)",
                ),
            )
        try {
            var directDoc: dev.jdx.sources.SourceDoc? = null
            var memberNotFound = false
            val ktAliases = kotlinSourceAliases(target, bytecodeMatches.singleOrNull())
            for (lookupRef in lookupRefs) {
                // `.kt` flesh (T-039): same NoSource/NotJava → Kotlin mapping
                // as the body path.
                val found = when (
                    val java = dev.jdx.sources.findMemberDocs(sources, lookupRef)
                ) {
                    is dev.jdx.sources.JavaDocResult.NoSource,
                    is dev.jdx.sources.JavaDocResult.NotJava,
                    -> dev.jdx.sources.findKotlinMemberDocs(sources, lookupRef, ktParser, ktAliases)
                    else -> java
                }
                when (found) {
                    is dev.jdx.sources.JavaDocResult.Found -> {
                        if (!specified && found.docs.size > 1) {
                            return ServiceOutcome.Failure(ErrorResult.ambiguous(rawRef, matchRefs))
                        }
                        directDoc = found.docs.singleOrNull()
                            ?: return ServiceOutcome.Failure(ErrorResult.ambiguous(rawRef, matchRefs))
                        break
                    }
                    is dev.jdx.sources.JavaDocResult.MemberNotFound -> {
                        memberNotFound = true
                    }
                    is dev.jdx.sources.JavaDocResult.TypeNotFound,
                    is dev.jdx.sources.JavaDocResult.TypeUndocumented -> {
                        // Unreachable: member lookup reports unknown nested
                        // types as MemberNotFound — kept for exhaustiveness.
                        memberNotFound = true
                    }
                    is dev.jdx.sources.JavaDocResult.NoSource ->
                        return ServiceOutcome.Failure(
                            ErrorResult.notFound(
                                rawRef,
                                detail = "no sources for $binary in $label " +
                                    "(decompilation not yet implemented, T-026)",
                            ),
                        )
                    is dev.jdx.sources.JavaDocResult.NotJava ->
                        // Unreachable: the mapping above sends every `NotJava`
                        // through the Kotlin seam, which never emits it —
                        // kept for exhaustiveness.
                        return ServiceOutcome.Failure(
                            ErrorResult.notFound(
                                rawRef,
                                detail = "no sources for $binary in $label " +
                                    "(decompilation not yet implemented, T-026)",
                            ),
                        )
                    is dev.jdx.sources.JavaDocResult.ParserUnavailable ->
                        // No usable PSI (T-039): `doc` has no decompiled path
                        // (decompiled text carries no KDoc), so the install
                        // hint is the honest answer — `~`-relative and
                        // deterministic, never an absolute home path.
                        return ServiceOutcome.Failure(
                            ErrorResult.notFound(
                                rawRef,
                                detail = "$binary only ships Kotlin sources here " +
                                    "(${dev.jdx.sources.kotlinMissingHint()})",
                            ),
                        )
                    is dev.jdx.sources.JavaDocResult.ParseError ->
                        return failure(5, rawRef, found.message)
                }
            }
            // One supertype walk serves both fallbacks: the `{@inheritDoc}`
            // replacement inside the direct doc, and the inherited doc when
            // the direct comment is absent or renders to nothing.
            val inherited = if (options.inherit && primaryMethod != null) {
                findInheritedMemberDoc(target, memberRef, opened, providers, workspace, options.raw, ktParser)
            } else {
                null
            }
            if (directDoc != null) {
                val replacement = if (directDoc.rawComment.contains("{@inheritDoc")) inherited?.paragraph else null
                val lines = docLines(directDoc, options.raw, replacement)
                if (lines.isNotEmpty()) {
                    val allWarnings = warnings + listOfNotNull(
                        mismatchWarning(
                            target, sources, binary, ktParser,
                            outer = companionOuterOf(target, workspace),
                        ),
                        skippedKotlinWarning(ktParser, binary),
                    )
                    return docOutcome(
                        directDoc, sources.displayName, binary, canonicalRef,
                        docSubjectOf(directDoc.kind), allWarnings, options, lines, inheritedFrom = null,
                        release = classRelease(opened, winner, binary),
                    )
                }
            }
            if (inherited != null) {
                val allWarnings = warnings + listOfNotNull(
                    mismatchWarning(
                        target, sources, binary, ktParser,
                        outer = companionOuterOf(target, workspace),
                    ),
                    skippedKotlinWarning(ktParser, binary),
                )
                return docOutcome(
                    inherited.doc, inherited.displayName, binary, canonicalRef,
                    docSubjectOf(inherited.doc.kind), allWarnings, options, inherited.lines,
                    inheritedFrom = inherited.superBinary,
                    release = classRelease(opened, winner, binary),
                )
            }
            check(memberNotFound || directDoc != null) { "lookup spellings exhausted without a terminal result" }
            val detail = if (directDoc != null || sourceDeclaresMember(sources, binary, memberRef.name, ktParser)) {
                "no javadoc comment for '$rawRef' in $label nor any documenting supertype"
            } else {
                "'$rawRef' has no source counterpart in $label " +
                    "(SOURCES_VERSION_MISMATCH)"
            }
            val limit = if (ktParser.skippedKotlinSource) " (${dev.jdx.sources.NATIVE_KOTLIN_LIMIT})" else ""
            return ServiceOutcome.Failure(ErrorResult.notFound(rawRef, detail = detail + limit))
        } finally {
            runCatching { sources.close() }
        }
    }

    /**
     * Serves a type's own doc. Types never inherit docs (D-037): a
     * superclass's class comment describes the superclass, and serving it
     * under the subclass's name would mislead.
     */
    private fun typeDocOutcome(
        binary: String,
        rawRef: String,
        target: ClassInfo,
        opened: List<OpenRoot>,
        providers: Map<String, List<Int>>,
        warnings: List<Warning>,
        options: DocOptions,
        // Shared Kotlin parser (T-039), opened once per `doc` command.
        ktParser: dev.jdx.sources.KotlinSourceParser,
    ): ServiceOutcome {
        val winner = providers.getValue(binary).first()
        val label = rootLabel(opened[winner], binary)
        val sources = openSourcesFor(opened[winner])
            ?: return ServiceOutcome.Failure(
                ErrorResult.notFound(
                    rawRef,
                    detail = "no sources for $binary in " +
                        "${rootLabel(opened[winner], binary)} " +
                        "(decompilation not yet implemented, T-026)",
                ),
            )
        try {
            // `.kt` flesh (T-039): same NoSource/NotJava → Kotlin mapping as
            // members — a Kotlin class in a shared file reports NoSource.
            val found = when (
                val java = dev.jdx.sources.findTypeDoc(sources, binary)
            ) {
                is dev.jdx.sources.JavaDocResult.NoSource,
                is dev.jdx.sources.JavaDocResult.NotJava,
                -> dev.jdx.sources.findKotlinTypeDoc(sources, binary, ktParser)
                else -> java
            }
            return when (found) {
                is dev.jdx.sources.JavaDocResult.Found -> {
                    val doc = found.docs.single()
                    val lines = docLines(doc, options.raw, inheritDocReplacement = null)
                    if (lines.isEmpty()) {
                        ServiceOutcome.Failure(
                            ErrorResult.notFound(
                                rawRef,
                                detail = "no javadoc comment for '$rawRef' in $label",
                            ),
                        )
                    } else {
                        val allWarnings = warnings + listOfNotNull(
                            mismatchWarning(
                                target, sources, binary, ktParser,
                                outer = companionOuterOf(
                                    target,
                                    Workspace(opened, providers, mutableListOf()),
                                ),
                            ),
                        )
                        docOutcome(
                            doc, sources.displayName, binary, binary,
                            docSubjectOf(doc.kind), allWarnings, options, lines, inheritedFrom = null,
                            release = classRelease(opened, winner, binary),
                        )
                    }
                }
                is dev.jdx.sources.JavaDocResult.TypeNotFound,
                is dev.jdx.sources.JavaDocResult.MemberNotFound ->
                    ServiceOutcome.Failure(
                        ErrorResult.notFound(
                            rawRef,
                            detail = "$binary has no source counterpart in $label " +
                                "(SOURCES_VERSION_MISMATCH)",
                        ),
                    )
                is dev.jdx.sources.JavaDocResult.TypeUndocumented ->
                    ServiceOutcome.Failure(
                        ErrorResult.notFound(
                            rawRef,
                            detail = "no javadoc comment for '$rawRef' in $label",
                        ),
                    )
                is dev.jdx.sources.JavaDocResult.NoSource ->
                    ServiceOutcome.Failure(
                        ErrorResult.notFound(
                            rawRef,
                            detail = "no sources for $binary in $label " +
                                "(decompilation not yet implemented, T-026)",
                        ),
                    )
                is dev.jdx.sources.JavaDocResult.NotJava ->
                    // Unreachable: the mapping above sends every `NotJava`
                    // through the Kotlin seam, which never emits it — kept
                    // for exhaustiveness.
                    ServiceOutcome.Failure(
                        ErrorResult.notFound(
                            rawRef,
                            detail = "no sources for $binary in $label " +
                                "(decompilation not yet implemented, T-026)",
                        ),
                    )
                is dev.jdx.sources.JavaDocResult.ParserUnavailable ->
                    ServiceOutcome.Failure(
                        ErrorResult.notFound(
                            rawRef,
                            detail = "$binary only ships Kotlin sources here " +
                                "(${dev.jdx.sources.kotlinMissingHint()})",
                        ),
                    )
                is dev.jdx.sources.JavaDocResult.ParseError ->
                    failure(5, rawRef, found.message)
            }
        } finally {
            runCatching { sources.close() }
        }
    }

    /** One inherited method doc: the comment, its provider, and its rendered lines. */
    private data class InheritedDoc(
        val doc: dev.jdx.sources.SourceDoc,
        val superBinary: String,
        val displayName: String,
        val lines: List<String>,
    ) {
        /** The `{@inheritDoc}` replacement: the first paragraph as one line. */
        val paragraph: String
            get() = lines.takeWhile { it.isNotBlank() }.joinToString(" ").ifEmpty { lines.joinToString(" ") }
    }

    /**
     * Walks the supertype chain breadth-first (superclass then interfaces,
     * first-visit-wins — the [MemberResolver] linearisation order) for the
     * first supertype whose sources document the same erased member. Each
     * supertype is read from the root that provides *it* (not the query's
     * winning root), so cross-artifact hierarchies resolve honestly. A
     * supertype without readable or documenting sources is skipped, never
     * fatal — inheritance is a best-effort fallback.
     */
    private fun findInheritedMemberDoc(
        target: ClassInfo,
        memberRef: MemberSymbolRef,
        opened: List<OpenRoot>,
        providers: Map<String, List<Int>>,
        workspace: Workspace,
        raw: Boolean,
        // Shared Kotlin parser (T-039), or null to stay Java-only.
        ktParser: dev.jdx.sources.KotlinSourceParser? = null,
    ): InheritedDoc? {
        for (superInfo in supertypeChain(target, workspace::loadByName)) {
            val superBinary = superInfo.name.binaryName
            val superMatches = matchBytecodeMembers(superInfo, memberRef.copy(declaringType = superInfo.name))
            val superMethod = superMatches.filterIsInstance<BytecodeMember.Method>()
                .firstOrNull { it.info.name != "<init>" } ?: continue
            val rootIndex = providers[superBinary]?.firstOrNull() ?: continue
            val superSources = openSourcesFor(opened[rootIndex]) ?: continue
            try {
                val superRef = memberRef.copy(declaringType = superInfo.name)
                val refs = sourceLookupRefs(superInfo, superRef, listOf(superMethod))
                for (lookupRef in refs) {
                    val java = dev.jdx.sources.findMemberDocs(superSources, lookupRef)
                    val found = if (
                        (java is dev.jdx.sources.JavaDocResult.NoSource ||
                            java is dev.jdx.sources.JavaDocResult.NotJava) &&
                        ktParser != null
                    ) {
                        val superAliases = kotlinSourceAliases(
                            superInfo,
                            superMatches.singleOrNull(),
                        )
                        dev.jdx.sources.findKotlinMemberDocs(superSources, lookupRef, ktParser, superAliases)
                    } else {
                        java
                    }
                    when (found) {
                        is dev.jdx.sources.JavaDocResult.Found -> {
                            val doc = found.docs.firstOrNull() ?: break
                            val lines = docLines(doc, raw, inheritDocReplacement = null)
                            if (lines.isEmpty()) break
                            return InheritedDoc(doc, superBinary, superSources.displayName, lines)
                        }
                        else -> {
                            // MemberNotFound tries the next spelling; NoSource,
                            // NotJava, ParserUnavailable and ParseError move
                            // to the next supertype.
                            if (found !is dev.jdx.sources.JavaDocResult.MemberNotFound) break
                        }
                    }
                }
            } finally {
                runCatching { superSources.close() }
            }
        }
        return null
    }

    /**
     * The supertype chain in linearisation order (superclass then interfaces,
     * first-visit-wins, unresolvable edges skipped). Mirrors
     * [MemberResolver]'s traversal without pulling the full resolution along.
     */
    private fun supertypeChain(target: ClassInfo, load: (TypeName) -> ClassInfo?): List<ClassInfo> {
        val seen = mutableSetOf(target.name.binaryName)
        val order = mutableListOf<ClassInfo>()
        val queue = ArrayDeque<ClassInfo>()
        queue.add(target)
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            val supers = listOfNotNull(current.superclass) + current.interfaces
            for (superName in supers) {
                val binary = (superName as? TypeName.ClassType)?.binaryName ?: continue
                if (!seen.add(binary)) continue
                val info = load(superName) ?: continue
                order.add(info)
                queue.add(info)
            }
        }
        return order
    }

    /** Whether the winning root's sources declare a member of this name at all (T-028 pairing). */
    private fun sourceDeclaresMember(
        sources: dev.jdx.sources.SourceRoot,
        binary: String,
        memberName: String,
        // Shared Kotlin parser (T-039), or null to stay Java-only.
        ktParser: dev.jdx.sources.KotlinSourceParser? = null,
    ): Boolean {
        when (val listed = dev.jdx.sources.listJavaMembers(sources, binary)) {
            is dev.jdx.sources.JavaMemberList.Listed ->
                return listed.members.any { it.name == memberName }
            is dev.jdx.sources.JavaMemberList.NotJava,
            is dev.jdx.sources.JavaMemberList.NoSource,
            -> {
                // `.kt` flesh (T-039): a Kotlin class in a shared file
                // reports NoSource, an exact-name `.kt` hit NotJava — both
                // pair against the Kotlin declarations, accepting JVM
                // accessor spellings of properties.
            }
            else -> return false
        }
        if (ktParser == null) return false
        val kotlinListed = dev.jdx.sources.listKotlinMembers(sources, binary, ktParser)
        val members = (kotlinListed as? dev.jdx.sources.JavaMemberList.Listed)?.members ?: return false
        return members.any {
            it.name == memberName || memberName in dev.jdx.sources.accessorNames(it.name)
        }
    }

    /**
     * The `SOURCES_VERSION_MISMATCH` warning for one sources-backed answer
     * (T-028): compares the winning root's source declarations against the
     * bytecode the query resolved from. `null` when they agree or when the
     * sources cannot be listed (missing file, unparseable) — those
     * degradations already have their own labels. Kotlin pairs over
     * declaration names through the shared [ktParser] (T-081); without a
     * usable parser Kotlin stays silent, like before. Never throws: a
     * warning must not break an answer.
     */
    private fun mismatchWarning(
        target: ClassInfo,
        sources: dev.jdx.sources.SourceRoot,
        binary: String,
        // Shared Kotlin parser (T-039), or null to open a throwaway one from
        // [kotlinHome] (the `kotlinUserHome` test seam) for the Kotlin attempt.
        ktParser: dev.jdx.sources.KotlinSourceParser? = null,
        kotlinHome: Path? = null,
        kotlinOs: JdxOs? = null,
        kotlinEnv: Map<String, String>? = null,
        // Outer ClassInfo for companion `const` pairing (issue #14); null
        // keeps the detector's copy-pasteable "query Outer instead" hint.
        outer: ClassInfo? = null,
    ): Warning? {
        when (val listed = dev.jdx.sources.listJavaMembers(sources, binary)) {
            is dev.jdx.sources.JavaMemberList.Listed ->
                return dev.jdx.sources.detectSourcesMismatch(target, listed.members, sources.displayName)
            else -> Unit
        }
        if (!target.isKotlin) return null
        return runCatching {
            if (ktParser != null) {
                kotlinMismatchWarning(target, sources, binary, ktParser, outer)
            } else {
                openKotlinParserFor(kotlinHome, kotlinOs, kotlinEnv)
                    .use { kotlinMismatchWarning(target, sources, binary, it, outer) }
            }
        }.getOrNull()
    }

    /** The `.kt` side of [mismatchWarning]: `null` unless listed-and-mismatched. */
    private fun kotlinMismatchWarning(
        target: ClassInfo,
        sources: dev.jdx.sources.SourceRoot,
        binary: String,
        ktParser: dev.jdx.sources.KotlinSourceParser,
        outer: ClassInfo? = null,
    ): Warning? {
        val listed = dev.jdx.sources.listKotlinMembers(sources, binary, ktParser)
        val members = (listed as? dev.jdx.sources.JavaMemberList.Listed)?.members ?: return null
        return dev.jdx.sources.detectKotlinSourcesMismatch(target, members, sources.displayName, outer = outer)
    }

    /** Outer ClassInfo for a companion target (issue #14), or null when unknown. */
    private fun companionOuterOf(target: ClassInfo, workspace: Workspace): ClassInfo? {
        val outerName = target.outerClass?.binaryName ?: return null
        if (target.kind != TypeKind.COMPANION && !target.name.binaryName.endsWith("\$Companion")) {
            return null
        }
        return workspace.load(outerName)
    }

    /** Rendered (`--raw` verbatim) lines of one doc, before `--max-lines` truncation. */
    private fun docLines(
        doc: dev.jdx.sources.SourceDoc,
        raw: Boolean,
        inheritDocReplacement: String?,
    ): List<String> =
        if (raw) {
            doc.rawComment.lines().map { it.removeSuffix("\r") }
                .dropWhile { it.isBlank() }.dropLastWhile { it.isBlank() }
        } else {
            renderJavadoc(doc.rawComment, inheritDocReplacement)
        }

    /** Renders one sliced [dev.jdx.sources.SourceDoc] as a [ServiceOutcome.Doc]. */
    private fun docOutcome(
        doc: dev.jdx.sources.SourceDoc,
        displayName: String,
        binary: String,
        canonicalRef: String,
        subject: DocSubject,
        warnings: List<Warning>,
        options: DocOptions,
        lines: List<String>,
        inheritedFrom: String?,
        release: Int? = null,
        origin: Origin = Origin.SOURCES,
    ): ServiceOutcome {
        return ServiceOutcome.Doc(
            buildDocBlock(
                canonicalRef = canonicalRef,
                declaringType = binary,
                subject = subject,
                file = doc.file,
                startLine = doc.startLine,
                endLine = doc.endLine,
                rendered = lines,
                provenance = listOf(
                    Provenance(
                        artifact = displayName,
                        origin = origin,
                        file = doc.file,
                        lineRange = doc.startLine..doc.endLine,
                        release = release,
                    ),
                ),
                warnings = warnings.sortedBy { it.code },
                raw = options.raw,
                inheritedFrom = inheritedFrom,
                maxLines = options.maxLines,
            ),
        )
    }

    private fun docSubjectOf(kind: dev.jdx.sources.SourceDocKind): DocSubject = when (kind) {
        dev.jdx.sources.SourceDocKind.TYPE -> DocSubject.TYPE
        dev.jdx.sources.SourceDocKind.METHOD -> DocSubject.METHOD
        dev.jdx.sources.SourceDocKind.CONSTRUCTOR -> DocSubject.CONSTRUCTOR
        dev.jdx.sources.SourceDocKind.FIELD -> DocSubject.FIELD
        dev.jdx.sources.SourceDocKind.ENUM_ENTRY -> DocSubject.ENUM_ENTRY
    }

    /**
     * Rendered member doc lines for `--with-doc` (T-072): the member's own
     * comment, else the nearest documenting supertype's (methods only, like
     * `doc` — D-037). `lookupRefs` are the bytecode-authoritative spellings
     * (query plus generic-signature retry); `primaryForInherit` gates the
     * inherited walk to real methods. Returns `null` when undocumented or
     * without sources — enrichment is best-effort, never a failure. Never
     * throws on agent-reachable input.
     */
    private fun withDocLines(
        target: ClassInfo,
        effectiveRef: MemberSymbolRef,
        lookupRefs: List<MemberSymbolRef>,
        bytecodeMatches: List<BytecodeMember>,
        opened: List<OpenRoot>,
        providers: Map<String, List<Int>>,
        workspace: Workspace,
        sourceCache: MutableMap<Int, dev.jdx.sources.SourceRoot?>,
        // Shared Kotlin parser (T-039), or null to stay Java-only. Opened
        // once per command by the caller — enrichment never opens its own.
        ktParser: dev.jdx.sources.KotlinSourceParser? = null,
    ): List<String>? {
        return try {
            val binary = target.name.binaryName
            val rootIndex = providers[binary]?.firstOrNull() ?: return null
            val sources = sourceCache.getOrPut(rootIndex) { openSourcesFor(opened[rootIndex]) }
                ?: return null
            val ktAliases = kotlinSourceAliases(target, bytecodeMatches.singleOrNull())
            var directDoc: dev.jdx.sources.SourceDoc? = null
            for (lookupRef in lookupRefs) {
                val java = dev.jdx.sources.findMemberDocs(sources, lookupRef)
                // `.kt` flesh (T-039): same NoSource/NotJava → Kotlin mapping
                // as the body path; without a parser the Java answer stands.
                val found = if (
                    (java is dev.jdx.sources.JavaDocResult.NoSource ||
                        java is dev.jdx.sources.JavaDocResult.NotJava) &&
                    ktParser != null
                ) {
                    dev.jdx.sources.findKotlinMemberDocs(sources, lookupRef, ktParser, ktAliases)
                } else {
                    java
                }
                when (found) {
                    is dev.jdx.sources.JavaDocResult.Found -> {
                        directDoc = found.docs.firstOrNull() ?: return null
                        break
                    }
                    else -> {
                        // MemberNotFound tries the next spelling; NoSource,
                        // NotJava, ParserUnavailable and ParseError fall
                        // through to the inherited walk (which skips
                        // unreadable supertypes anyway).
                        if (found !is dev.jdx.sources.JavaDocResult.MemberNotFound) break
                    }
                }
            }
            val primaryMethod = bytecodeMatches.filterIsInstance<BytecodeMember.Method>()
                .firstOrNull { it.info.name != "<init>" && !isSyntheticMember(it) }
                ?: bytecodeMatches.filterIsInstance<BytecodeMember.Method>().firstOrNull { it.info.name != "<init>" }
            val inherited = if (primaryMethod != null) {
                try {
                    findInheritedMemberDoc(target, effectiveRef, opened, providers, workspace, raw = false, ktParser)
                } catch (e: Exception) {
                    null
                }
            } else {
                null
            }
            if (directDoc != null) {
                val replacement = if (directDoc.rawComment.contains("{@inheritDoc")) inherited?.paragraph else null
                val lines = docLines(directDoc, raw = false, inheritDocReplacement = replacement)
                if (lines.isNotEmpty()) return lines
            }
            inherited?.lines
        } catch (e: Exception) {
            null
        }
    }

    /**
     * First javadoc sentence for one shown listing row (T-072): parses the
     * row's canonical ref and reuses [withDocLines], then cuts to the first
     * sentence. Returns `null` when undocumented — the row renders unchanged.
     * Never throws: an unparseable ref simply has no doc.
     */
    private fun withDocSentence(
        canonicalRef: String,
        opened: List<OpenRoot>,
        providers: Map<String, List<Int>>,
        workspace: Workspace,
        sourceCache: MutableMap<Int, dev.jdx.sources.SourceRoot?>,
        // Shared Kotlin parser (T-039), or null to stay Java-only.
        ktParser: dev.jdx.sources.KotlinSourceParser? = null,
    ): String? {
        return try {
            val parsed = SymbolRefParser.parse(canonicalRef)
            val ref = (parsed as? SymbolRefParseResult.Ok)?.ref as? MemberSymbolRef ?: return null
            val declaring = ref.declaringType as? TypeName.ClassType ?: return null
            val declaringInfo = workspace.load(declaring.binaryName) ?: return null
            // The `:return` suffix (bridge disambiguation) still parses as a
            // return-qualified ref, which `matchBytecodeMembers` narrows —
            // so bridges resolve to their shared source declaration.
            val matches = matchBytecodeMembers(declaringInfo, ref)
            if (matches.isEmpty()) return null
            val effectiveRef = ref.copy(declaringType = declaringInfo.name)
            val lookupRefs = sourceLookupRefs(declaringInfo, effectiveRef, matches)
            val lines = withDocLines(
                declaringInfo, effectiveRef, lookupRefs, matches,
                opened, providers, workspace, sourceCache, ktParser,
            ) ?: return null
            dev.jdx.core.render.firstDocSentence(lines)
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Copies [listing] with each shown row's first javadoc sentence filled in
     * (T-072). Docs come from each row's declaring type's paired sources, so
     * cross-artifact hierarchies resolve honestly; rows without docs keep a
     * `null` suffix and render byte-identically to the flag-off path. Cached
     * sources close before returning; enrichment never throws — a failure
     * here returns the unenriched listing rather than failing the query.
     */
    private fun enrichListingWithDocs(
        listing: MemberListing,
        opened: List<OpenRoot>,
        providers: Map<String, List<Int>>,
        workspace: Workspace,
    ): MemberListing {
        val sourceCache = mutableMapOf<Int, dev.jdx.sources.SourceRoot?>()
        // One ambient Kotlin parser for the whole enrichment (T-039): opened
        // lazily-cheap, parsed only when a `.kt` row actually needs docs.
        val ktParser = openKotlinParserFor(null)
        try {
            val groups = listing.groups.map { group ->
                group.copy(
                    rows = group.rows.map { row ->
                        if (row.doc != null) {
                            row
                        } else {
                            val sentence = try {
                                withDocSentence(row.canonicalRef, opened, providers, workspace, sourceCache, ktParser)
                            } catch (e: Exception) {
                                null
                            }
                            if (sentence == null) row else row.copy(doc = sentence)
                        }
                    },
                )
            }
            val skipped = listOfNotNull(skippedKotlinWarning(ktParser, listing.query.binaryName))
            return listing.copy(groups = groups, warnings = (listing.warnings + skipped).sortedBy { it.code })
        } catch (e: Exception) {
            return listing
        } finally {
            sourceCache.values.forEach { runCatching { it?.close() } }
            runCatching { ktParser.close() }
        }
    }

    /** Shared ct.sym reader for `members --since` (issue #27); its type histories are cached. */
    private val listingSince: dev.jdx.index.since.JdkSince by lazy { dev.jdx.index.since.JdkSince() }

    /**
     * `--since` (issue #27): each row whose member is a public JDK API gains its
     * release label from the running JDK's ct.sym. Rows that are not JDK APIs
     * (library types, non-public members) are unchanged; a ct.sym that cannot be
     * read leaves the whole listing unchanged.
     */
    private fun withSinceLabels(listing: MemberListing): MemberListing = try {
        listing.copy(
            groups = listing.groups.map { group ->
                group.copy(rows = group.rows.map { row -> listingSince.label(row.canonicalRef)?.let { row.copy(since = it) } ?: row })
            },
        )
    } catch (e: Exception) {
        listing
    }

    // -- body execution (T-022) ----------------------------------------------------

    private fun executeBody(
        memberRef: MemberSymbolRef,
        rawRef: String,
        roots: RootsSpec,
        options: BodyOptions,
        candidateScope: Set<String>? = null,
    ): ServiceOutcome {
        val declaring = memberRef.declaringType as? TypeName.ClassType
            ?: return failure(3, rawRef, "usage error: body takes a class member, got '$rawRef'")
        val opened = openRoots(roots)
        // One Kotlin parser per command (T-039): cheap to open, and the
        // ~1 s PSI init happens at most once, on the first `.kt` parse.
        // `--kotlin-mode lexer` never opens the sidecar.
        val ktParser = openKotlinParserFor(
            options.kotlinUserHome,
            options.kotlinSidecarOs,
            options.kotlinSidecarEnv,
            options.kotlinMode,
        )
        try {
            val binariesByRoot = opened.map { it.root.classEntryPaths().map(::entryToBinary).toSet() }
            val providers = mutableMapOf<String, MutableList<Int>>()
            binariesByRoot.forEachIndexed { index, binaries ->
                for (binary in binaries) providers.getOrPut(binary) { mutableListOf() }.add(index)
            }
            val allBinaries = providers.keys

            val candidates = matchCandidates(declaring, candidateScope ?: allBinaries)
            if (candidates.isEmpty()) {
                val suggestions = suggestSimilar(declaring.simpleName, allBinaries)
                return ServiceOutcome.Failure(ErrorResult.notFound(rawRef, suggestions, detail = gameJarHint(declaring.packageName, roots.extraWarnings)))
            }
            if (candidates.size > 1) {
                return ServiceOutcome.Failure(ErrorResult.ambiguous(rawRef, candidates))
            }
            val binary = candidates.single()
            val winner = providers.getValue(binary).first()

            val warnings = mutableListOf<Warning>()
            warnings.addAll(roots.extraWarnings)
            for (open in opened) warnings.addAll(open.root.warnings)
            val extraProviders = providers.getValue(binary).drop(1)
            if (extraProviders.isNotEmpty()) {
                val names = listOf(winner).plus(extraProviders).map { rootLabel(opened[it], binary) }
                warnings.add(
                    Warning(
                        code = WarningCode.DUPLICATE_FQN,
                        message = "$binary is provided by ${names.joinToString(", ")}; " +
                            "showing ${names.first()} (classpath order)",
                        subject = binary,
                    ),
                )
            }

            val workspace = Workspace(opened, providers, warnings, languageViews = true)
            val loaded = workspace.load(binary)
            if (loaded == null) {
                return failure(
                    5,
                    rawRef,
                    "artifact read error: $binary in ${rootLabel(opened[winner], binary)} cannot be parsed",
                )
            }
            val target = if (!options.withSignature) loaded else withMixedInMembers(loaded, opened, providers)

            // Overload ambiguity is structural (D-009): decided from bytecode
            // before any source is read, so a stale sources jar cannot mislead.
            val bytecodeMatches = matchBytecodeMembers(target, memberRef, workspace = workspace)
            if (bytecodeMatches.isEmpty()) {
                if (memberRef.name == "<clinit>") {
                    return failure(3, rawRef, "usage error: static initialisers have no body to show: '$rawRef'")
                }
                return ServiceOutcome.Failure(
                    ErrorResult.notFound(rawRef, suggestSimilarMember(target, memberRef.name)),
                )
            }
            val specified = memberRef.parameterTypes != null
            val matchRefs = canonicalMemberRefs(target, bytecodeMatches)
            if (!specified && bytecodeMatches.size > 1) {
                return ServiceOutcome.Failure(ErrorResult.ambiguous(rawRef, matchRefs))
            }
            if (specified && bytecodeMatches.size > 1 && memberRef.returnType == null) {
                return ServiceOutcome.Failure(ErrorResult.ambiguous(rawRef, matchRefs))
            }
            // `--with-signature` (T-024): the header comes from the same
            // bytecode match the body is sliced for — the single match in the
            // usual case; the first in declaration order for return-qualified
            // bridge pairs that still resolve one source body.
            val signatureLine = if (options.withSignature) {
                val match = bytecodeMatches.singleOrNull() ?: bytecodeMatches.first()
                when (match) {
                    is BytecodeMember.Method -> SignatureLines.methodLine(
                        member = match.info,
                        declaringSimpleName = target.name.simpleName,
                        kotlinView = kotlinViewOf(target, match.info),
                    )
                    is BytecodeMember.Field -> SignatureLines.fieldLine(match.info)
                    // Properties have no JVM body of their own: the header
                    // still spells the folded property (the T-039 slice
                    // serves the `KtProperty` declaration).
                    is BytecodeMember.Property -> SignatureLines.propertyLine(match.view)
                }
            } else {
                null
            }

            // Scala (issue #30): the reconstruction spells the JVM member, and an accessor
            // shares its name with its field, so look up the matched method exactly.
            val scalaMethod = if (target.isScala) (bytecodeMatches.singleOrNull() as? BytecodeMember.Method)?.info else null
            val effectiveRef = memberRef.copy(
                declaringType = target.name,
                name = scalaMethod?.name ?: memberRef.name,
                parameterTypes = scalaMethod?.descriptor?.parameters ?: memberRef.parameterTypes,
            )
            // Source lookup spellings: the query as written, plus — for generic
            // members queried in erased form (`identity(java.lang.Object)` for
            // `U identity(U)`) — the generic signature's own spellings (`U`),
            // which is what the source text actually says. Bytecode stays the
            // authority (the match above already proved the member); these are
            // just the keys the T-021 narrowing understands.
            val singleMatch = bytecodeMatches.singleOrNull()
            val lookupRefs = sourceLookupRefs(target, effectiveRef, bytecodeMatches)
            // Kotlin source spellings for the `.kt` attempt below (T-039):
            // the `@JvmName` display name, the unmangled `internal` name, or
            // the folded property name — the JVM spelling alone cannot match
            // sources.
            val ktAliases = kotlinSourceAliases(target, singleMatch)
            val label = rootLabel(opened[winner], binary)
            // `--with-doc` (T-072): docs come from the paired sources even
            // when the body itself is reconstructed — the doc block is
            // ground truth while the slice may be a reconstruction.
            val scalaPlace = if (target.isScala && scalaMethod != null) workspace.locateScala(target, scalaMethod) else null
            val scalaSpan = (scalaPlace as? ScalaSourceResult.Located)?.span
            val bodyDoc: List<String>? = if (options.withDoc && target.isScala) {
                scalaSpan?.doc?.toSourceDoc(scalaSpan, "", dev.jdx.sources.SourceDocKind.METHOD)
                    ?.let { docLines(it, raw = false, inheritDocReplacement = null) }?.takeIf { it.isNotEmpty() }
            } else if (options.withDoc) {
                val docCache = mutableMapOf<Int, dev.jdx.sources.SourceRoot?>()
                try {
                    withDocLines(
                        target, effectiveRef, lookupRefs, bytecodeMatches,
                        opened, providers, workspace, docCache, ktParser,
                    )
                } catch (e: Exception) {
                    null
                } finally {
                    docCache.values.forEach { runCatching { it?.close() } }
                }
            } else {
                null
            }
            // `--engine vineflower` skips the paired sources entirely (T-026):
            // the class is always reconstructed, even when sources are paired.
            if (options.engine == DecompilerId.VINEFLOWER) {
                return decompiledBodyOutcome(
                    memberRef = memberRef,
                    rawRef = rawRef,
                    binary = binary,
                    target = target,
                    bytecodeMatches = bytecodeMatches,
                    lookupRefs = lookupRefs,
                    matchRefs = matchRefs,
                    specified = specified,
                    signatureLine = signatureLine,
                    doc = bodyDoc,
                    opened = opened,
                    winner = winner,
                    label = label,
                    warnings = warnings,
                    options = options,
                )
            }
            // `--engine javap` skips the paired sources entirely (T-027): the
            // class is always disassembled, even when sources are paired.
            if (options.engine == DecompilerId.JAVAP) {
                return javapBodyOutcome(
                    memberRef = memberRef,
                    rawRef = rawRef,
                    binary = binary,
                    target = target,
                    bytecodeMatches = bytecodeMatches,
                    matchRefs = matchRefs,
                    signatureLine = signatureLine,
                    doc = bodyDoc,
                    opened = opened,
                    winner = winner,
                    label = label,
                    warnings = warnings,
                    options = options,
                )
            }
            val scalaLines = scalaSpan?.lines
            val scalaBody = { file: ScalaFile, slice: IntRange, origin: Origin, doc: List<String>? ->
                bodyOutcome(
                    body = dev.jdx.sources.SourceBody(
                        kind = if (scalaMethod?.name == "<init>") dev.jdx.sources.SourceBodyKind.CONSTRUCTOR else dev.jdx.sources.SourceBodyKind.METHOD,
                        name = effectiveRef.name,
                        parameterTypes = emptyList(),
                        returnType = null,
                        file = file.path,
                        startLine = slice.first,
                        endLine = slice.last,
                        text = file.lines.subList(slice.first - 1, slice.last).joinToString("\n"),
                        origin = origin,
                    ),
                    sources = file.root,
                    label = file.root.displayName,
                    binary = binary,
                    canonicalRef = matchRefs.single(),
                    warnings = warnings,
                    options = options,
                    rawRef = rawRef,
                    signature = signatureLine,
                    doc = doc,
                    release = classRelease(opened, winner, binary),
                )
            }
            if (scalaSpan != null && scalaLines != null) {
                withScalaFile(opened[winner], scalaSpan, binary, warnings) { file ->
                    scalaBody(file, scalaLines, Origin.SOURCES, bodyDoc)
                }?.let { return it }
            }
            if (scalaPlace is ScalaSourceResult.NotRecorded) {
                withScannedScala(opened[winner], target, scalaPlace.target, warnings) { file, declaration ->
                    val doc = declaration.doc?.takeIf { options.withDoc }
                        ?.let { renderJavadoc(it, null) }?.takeIf { it.isNotEmpty() }
                    scalaBody(file, declaration.startLine..declaration.endLine, Origin.LEXER, doc)
                }?.let { return it }
            }
            val sources = sliceableSourcesFor(opened[winner], target)
                // No sources root is routine (most jars ship without one): the
                // ladder degrades to reconstruction (T-026), then to raw
                // disassembly when reconstruction itself fails (T-073) —
                // not a dead end.
                ?: return defaultBodyOutcome(
                    memberRef = memberRef,
                    rawRef = rawRef,
                    binary = binary,
                    target = target,
                    bytecodeMatches = bytecodeMatches,
                    lookupRefs = lookupRefs,
                    matchRefs = matchRefs,
                    specified = specified,
                    signatureLine = signatureLine,
                    doc = bodyDoc,
                    opened = opened,
                    winner = winner,
                    label = label,
                    warnings = warnings,
                    options = options,
                )
            try {
                var memberNotFound = false
                for (lookupRef in lookupRefs) {
                    // `.kt` flesh (T-039): both `NoSource` (a Kotlin class in
                    // a shared file resolves to no `.java`) and `NotJava` (an
                    // exact-name `.kt` hit) mean "try Kotlin" — the seam
                    // re-resolves with PSI confirmation, so a miss here stays
                    // a miss and never a wrong file.
                    val found = when (
                        val java = dev.jdx.sources.findJavaBodies(sources, lookupRef)
                    ) {
                        is dev.jdx.sources.JavaBodyResult.NoSource,
                        is dev.jdx.sources.JavaBodyResult.NotJava,
                        -> dev.jdx.sources.findKotlinBodies(sources, lookupRef, ktParser, ktAliases)
                        else -> java
                    }
                    when (found) {
                    is dev.jdx.sources.JavaBodyResult.Found -> {
                        if (!specified && found.bodies.size > 1) {
                            return ServiceOutcome.Failure(ErrorResult.ambiguous(rawRef, matchRefs))
                        }
                        val body = found.bodies.singleOrNull()
                            ?: return ServiceOutcome.Failure(ErrorResult.ambiguous(rawRef, matchRefs))
                        mismatchWarning(
                            target, sources, binary, ktParser,
                            outer = companionOuterOf(target, workspace),
                        )?.let(warnings::add)
                        return bodyOutcome(
                            body = body,
                            sources = sources,
                            // Provenance names the file the lines were sliced from
                            // (PROPOSAL.md §3.5): the sources jar, not the binary —
                            // shadowing stays in the warnings.
                            label = sources.displayName,
                            binary = binary,
                            canonicalRef = matchRefs.singleOrNull() ?: SymbolRefPrinter.print(
                                MemberSymbolRef(
                                    declaringType = target.name,
                                    name = body.name,
                                    parameterTypes = memberRef.parameterTypes,
                                ),
                            ),
                            warnings = warnings,
                            options = options,
                            rawRef = rawRef,
                            signature = signatureLine,
                            doc = bodyDoc,
                            release = classRelease(opened, winner, binary),
                        )
                    }
                    is dev.jdx.sources.JavaBodyResult.MemberNotFound -> {
                        memberNotFound = true
                    }
                    is dev.jdx.sources.JavaBodyResult.NoSource ->
                        // The sources root exists but holds no file for this
                        // class: a stale or mismatched sources jar (T-028),
                        // not a missing one — reconstruction is only the
                        // fallback when no sources root exists at all.
                        return ServiceOutcome.Failure(
                            ErrorResult.notFound(
                                rawRef,
                                detail = "$binary has no source counterpart in $label " +
                                    "(SOURCES_VERSION_MISMATCH)",
                            ),
                        )
                    is dev.jdx.sources.JavaBodyResult.NotJava ->
                        // Unreachable: the mapping above sends every `NotJava`
                        // through the Kotlin seam, which never emits it —
                        // kept for exhaustiveness.
                        return ServiceOutcome.Failure(
                            ErrorResult.notFound(
                                rawRef,
                                detail = "$binary has no source counterpart in $label " +
                                    "(SOURCES_VERSION_MISMATCH)",
                            ),
                        )
                    is dev.jdx.sources.JavaBodyResult.ParserUnavailable -> {
                        // No usable PSI (T-039): the `.kt` file might as well
                        // be absent — degrade down the reconstruction ladder.
                        // Under lexer/auto the degrade says why (issue #180), so a
                        // reconstruction is never mistaken for the real source.
                        if (options.kotlinMode != dev.jdx.sources.KotlinMode.PSI) {
                            warnings.add(
                                Warning(
                                    WarningCode.KOTLIN_LEXER_DEGRADED,
                                    "${found.detail.removeSuffix("; degrading to decompile")}; showing the reconstruction instead " +
                                        if (NativeImage.isNative()) {
                                            "(the JVM jdx reads it exactly)"
                                        } else {
                                            "(jdx kotlin install, then --kotlin-mode psi, reads it exactly)"
                                        },
                                ),
                            )
                        } else {
                            skippedKotlinWarning(ktParser, binary)?.let { warnings.add(it) }
                        }
                        return defaultBodyOutcome(
                            memberRef = memberRef,
                            rawRef = rawRef,
                            binary = binary,
                            target = target,
                            bytecodeMatches = bytecodeMatches,
                            lookupRefs = lookupRefs,
                            matchRefs = matchRefs,
                            specified = specified,
                            signatureLine = signatureLine,
                            doc = bodyDoc,
                            opened = opened,
                            winner = winner,
                            label = label,
                            warnings = warnings,
                            options = options,
                        )
                    }
                    is dev.jdx.sources.JavaBodyResult.ParseError ->
                        return failure(5, rawRef, found.message)
                    }
                }
                check(memberNotFound) { "lookup spellings exhausted without a terminal result" }
                return ServiceOutcome.Failure(
                    ErrorResult.notFound(
                        rawRef,
                        detail = "$rawRef has no source counterpart in $label " +
                            "(SOURCES_VERSION_MISMATCH)",
                    ),
                )
            } finally {
                runCatching { sources.close() }
            }
        } finally {
            opened.forEach { it.root.close() }
            runCatching { ktParser.close() }
        }
    }

    // -- scala sources (issue #351) -------------------------------------------------

    /** A `.scala` file proven to be the one [ScalaSourceSpan] was recorded from. */
    private class ScalaFile(val root: dev.jdx.sources.SourceRoot, val path: String, val lines: List<String>)

    /**
     * Opens the `.scala` file behind [span] and hands it to [use], or returns `null` when
     * the paired sources do not hold it. A same-named file with other contents is a
     * version mismatch: it warns, and the caller falls back to the reconstruction.
     */
    private fun <T> withScalaFile(
        open: OpenRoot,
        span: ScalaSourceSpan,
        binary: String,
        warnings: MutableList<Warning>,
        use: (ScalaFile) -> T,
    ): T? = openSourcesFor(open)?.let { sources ->
        try {
            val candidates = sources.sourcePaths().filter { it.endsWith(".scala") && it.substringAfterLast('/') == span.fileName }
                .sortedWith(compareByDescending<String> { it.commonSuffixWith(span.sourceFile).length }.thenBy { it })
            for (path in candidates) {
                val text = runCatching { sources.openSource(path).use { it.readBytes().toString(Charsets.UTF_8) } }.getOrNull() ?: continue
                if (span.matches(text)) return@let use(ScalaFile(sources, path, splitTextLines(text)))
            }
            if (candidates.isNotEmpty()) {
                warnings.add(
                    Warning(
                        WarningCode.SOURCES_VERSION_MISMATCH,
                        "${span.fileName} in ${sources.displayName} is not the file $binary was compiled from; showing the reconstruction",
                        binary,
                    ),
                )
            }
            null
        } finally {
            runCatching { sources.close() }
        }
    }

    /**
     * Finds [wanted] in the paired `.scala` files with the lexer, for Scala 2 (issue #351),
     * and hands it to [use]. `null` without a sources jar; also `null`, with a warning that
     * says why, unless exactly one declaration fits.
     */
    private fun <T> withScannedScala(
        open: OpenRoot,
        target: ClassInfo,
        wanted: ScalaTarget,
        warnings: MutableList<Warning>,
        use: (ScalaFile, dev.jdx.sources.ScalaDecl) -> T,
    ): T? = openSourcesFor(open)?.let { sources ->
        val binary = target.name.binaryName
        val fileName = target.sourceFileName ?: return@let null
        fun degrade(reason: String): T? {
            warnings.add(
                Warning(
                    WarningCode.SCALA_LEXER_DEGRADED,
                    "scala lexer could not slice ${wanted.method ?: binary} from $fileName in ${sources.displayName}: $reason; showing the reconstruction",
                    binary,
                ),
            )
            return null
        }
        try {
            val scans = sources.sourcePaths().filter { it.endsWith(".scala") && it.substringAfterLast('/') == fileName }.mapNotNull { path ->
                runCatching { sources.openSource(path).use { it.readBytes().toString(Charsets.UTF_8) } }.getOrNull()
                    ?.let { Triple(path, it, dev.jdx.sources.scanScala(it)) }
            }
            if (scans.isEmpty()) return@let degrade("the sources hold no such file")
            // Same-named files are routine; the one that declares the class is the one meant.
            val owner = wanted.copy(method = null, recordedLine = null)
            val declaring = scans.filter { (_, _, scan) ->
                scan is dev.jdx.sources.ScalaScan.Scanned && scan.declarations.any { owner.owner in it.names }
            }
            val (path, text, scan) = when (declaring.size) {
                0 -> return@let degrade(
                    scans.firstNotNullOfOrNull { (_, _, scan) -> (scan as? dev.jdx.sources.ScalaScan.Refused)?.reason }
                        ?: "it does not declare ${owner.owner.substringAfterLast('/')}",
                )
                1 -> declaring.single()
                else -> return@let degrade("ambiguous: ${declaring.size} files declare ${owner.owner.substringAfterLast('/')}")
            }
            val declarations = (scan as dev.jdx.sources.ScalaScan.Scanned).declarations
            // The enclosing class must itself be certain, or its members' path is a guess.
            for (step in listOf(owner, wanted).distinct()) {
                when (val match = ScalaScanLookup.find(declarations, step)) {
                    is ScalaScanMatch.Failed -> return@let degrade(match.reason)
                    is ScalaScanMatch.Found -> if (step == wanted) return@let use(ScalaFile(sources, path, splitTextLines(text)), match.declaration)
                }
            }
            null
        } finally {
            runCatching { sources.close() }
        }
    }

    private fun ScalaDoc.toSourceDoc(span: ScalaSourceSpan, name: String, kind: dev.jdx.sources.SourceDocKind) =
        dev.jdx.sources.SourceDoc(kind, name, span.sourceFile, lines.first, lines.last, text)

    /**
     * Serves `doc` for a Scala class. The comment comes out of the `.tasty` file, so it
     * needs no sources jar. A Scala 2 class file keeps none, and the answer says so.
     */
    private fun scalaDocOutcome(
        ref: MemberSymbolRef?,
        rawRef: String,
        target: ClassInfo,
        workspace: Workspace,
        open: OpenRoot,
        warnings: List<Warning>,
        options: DocOptions,
        release: Int?,
    ): ServiceOutcome {
        val binary = target.name.binaryName
        val label = rootLabel(open, binary)
        var method: MethodInfo? = null
        if (ref != null) {
            val matches = matchBytecodeMembers(target, ref).filter { it !is BytecodeMember.Method || !isSyntheticMember(it) }
            if (matches.isEmpty()) return ServiceOutcome.Failure(ErrorResult.notFound(rawRef, suggestSimilarMember(target, ref.name)))
            val methods = matches.filterIsInstance<BytecodeMember.Method>()
            if (methods.size > 1) return ServiceOutcome.Failure(ErrorResult.ambiguous(rawRef, canonicalMemberRefs(target, methods)))
            method = methods.singleOrNull()?.info
        }
        val missing = { detail: String -> ServiceOutcome.Failure(ErrorResult.notFound(rawRef, detail = detail)) }
        val span = when (val located = workspace.locateScala(target, method)) {
            is ScalaSourceResult.Located -> located.span
            is ScalaSourceResult.NotRecorded ->
                return scannedDocOutcome(located.target, rawRef, target, method, open, warnings, options, release)
                    ?: missing("no scaladoc comment for '$rawRef' in the sources of $label (Scala 2 class files do not keep it)")
            is ScalaSourceResult.Unknown -> return missing("no scaladoc comment for '$rawRef' in $label")
        }
        val doc = span.doc ?: return missing("no scaladoc comment for '$rawRef' in $label")
        val kind = scalaDocKind(method)
        val sourceDoc = doc.toSourceDoc(span, method?.name ?: target.name.simpleName, kind)
        val lines = docLines(sourceDoc, options.raw, inheritDocReplacement = null)
        if (lines.isEmpty()) return missing("no scaladoc comment for '$rawRef' in $label")
        val canonicalRef = method?.let { canonicalMemberRefs(target, listOf(BytecodeMember.Method(it))).single() } ?: binary
        return docOutcome(sourceDoc, label, binary, canonicalRef, docSubjectOf(kind), warnings, options, lines, inheritedFrom = null, release = release)
    }

    private fun scalaDocKind(method: MethodInfo?): dev.jdx.sources.SourceDocKind = when {
        method == null -> dev.jdx.sources.SourceDocKind.TYPE
        method.name == "<init>" -> dev.jdx.sources.SourceDocKind.CONSTRUCTOR
        else -> dev.jdx.sources.SourceDocKind.METHOD
    }

    /** Scala 2 `doc`: the comment above the declaration the lexer found, or `null`. */
    private fun scannedDocOutcome(
        wanted: ScalaTarget,
        rawRef: String,
        target: ClassInfo,
        method: MethodInfo?,
        open: OpenRoot,
        warnings: List<Warning>,
        options: DocOptions,
        release: Int?,
    ): ServiceOutcome? {
        // A failed scan answers "not found" below; its warning would only repeat that.
        return withScannedScala(open, target, wanted, mutableListOf()) { file, declaration ->
            val text = declaration.doc
            val at = declaration.docLines
            if (text == null || at == null) return@withScannedScala null
            val kind = scalaDocKind(method)
            val doc = dev.jdx.sources.SourceDoc(kind, declaration.names.first(), file.path, at.first, at.last, text)
            val lines = docLines(doc, options.raw, inheritDocReplacement = null).ifEmpty { return@withScannedScala null }
            val binary = target.name.binaryName
            val canonicalRef = method?.let { canonicalMemberRefs(target, listOf(BytecodeMember.Method(it))).single() } ?: binary
            docOutcome(
                doc, file.root.displayName, binary, canonicalRef, docSubjectOf(kind), warnings, options, lines,
                inheritedFrom = null, release = release, origin = Origin.LEXER,
            )
        }
    }

    /**
     * The sources `body` and `source` can slice for [target]. A Scala or Groovy class
     * has none (no parser for either, issue #30): it goes down the reconstruction ladder instead of
     * failing on a sources jar whose files are there but unreadable.
     */
    private fun sliceableSourcesFor(open: OpenRoot, target: ClassInfo): dev.jdx.sources.SourceRoot? =
        if (target.isScala || target.isGroovy) null else openSourcesFor(open)

    private fun openSourcesFor(open: OpenRoot): dev.jdx.sources.SourceRoot? = when (val root = open.root) {
        is dev.jdx.index.artifact.JarArtifact -> root.openSources()
        is dev.jdx.index.artifact.JrtArtifact -> root.openSources()
        else -> null
    }

    /**
     * Opens the Kotlin source parser for one command (T-039): [userHome]
     * overrides the ambient home (the `kotlinUserHome` test seam), [os]/[env]
     * pin the per-OS resolution (null selects ambient). Never throws —
     * absence reads as an unavailable value the callers degrade. Cheap until
     * the first parse (the ~1 s PSI init is lazy per parser), so one parser
     * is opened per command and shared across its lookups.
     */
    private fun openKotlinParserFor(
        userHome: Path?,
        os: JdxOs? = null,
        env: Map<String, String>? = null,
        mode: dev.jdx.sources.KotlinMode = dev.jdx.sources.KotlinMode.PSI,
    ): dev.jdx.sources.KotlinSourceParser {
        val home = userHome
            ?: runCatching { Path.of(System.getProperty("user.home")) }.getOrNull()
            ?: Path.of(".")
        return if (os == null && env == null) {
            dev.jdx.sources.openKotlinParser(home, mode = mode)
        } else {
            dev.jdx.sources.openKotlinParser(
                home,
                os ?: dev.jdx.index.kotlin.ambientSidecarOs(),
                env ?: System.getenv(),
                mode,
            )
        }
    }

    /**
     * The warning the native binary (issue #31) adds when [parser] met a `.kt` source it
     * could not read, so the answer lacks what the JVM build shows; null otherwise.
     */
    private fun skippedKotlinWarning(parser: dev.jdx.sources.KotlinSourceParser, subject: String): Warning? =
        skippedKotlinWarning(parser.skippedKotlinSource, subject)

    private fun skippedKotlinWarning(skipped: Boolean, subject: String): Warning? =
        if (!skipped) {
            null
        } else {
            Warning(
                WarningCode.KOTLIN_COMPILER_UNAVAILABLE,
                "Kotlin sources were found and not parsed: ${dev.jdx.sources.NATIVE_KOTLIN_LIMIT}",
                subject = subject,
            )
        }

    /** Kotlin source spellings of one bytecode match for `.kt` lookup (T-039). */
    private fun kotlinSourceAliases(target: ClassInfo, match: BytecodeMember?): Set<String> = when (match) {
        is BytecodeMember.Method ->
            kotlinViewOf(target, match.info)?.let { setOf(it.displayName) } ?: emptySet()
        is BytecodeMember.Property -> setOf(match.view.propertyName)
        is BytecodeMember.Field, null -> emptySet()
    }

    // -- decompilation fallback (T-026) --------------------------------------------

    /**
     * One decompiled class behind the ladder: `Ready` carries the
     * reconstructed text, `Failed` the exit-1 answer. Unreadable class bytes
     * throw [ArtifactReadException] instead (exit 5 at the `body`/`source`
     * entry points) — an unreadable artifact is not an engine failure.
     */
    private sealed interface DecompiledText {
        data class Ready(val text: String) : DecompiledText
        data class Failed(val outcome: ServiceOutcome.Failure) : DecompiledText
    }

    /**
     * Runs [decompiler] over the winning root's class bytes with the other
     * workspace roots as library context (PROPOSAL.md §11.2). Never throws:
     * Vineflower failures become exit 1 naming the `--engine javap` escape
     * hatch; `javap` itself is the last rung of the ladder, so its failures
     * name only their cause. The default ladder (T-073) retries through
     * `javap` one level up ([defaultBodyOutcome]/[defaultSourceOutcome])
     * before this failure surfaces; forced `--engine vineflower` surfaces it
     * directly (strict, no silent swap).
     */
    private fun decompileClassText(
        opened: List<OpenRoot>,
        winner: Int,
        binary: String,
        rawRef: String,
        decompiler: DecompilerEngine,
        kotlinAsJava: Boolean = false,
    ): DecompiledText {
        val bytes = opened[winner].root.openClass(entryForBinary(binary)).use { it.readBytes() }
        val libraries = opened.mapNotNull { it.root.libraryPath }
        val decompiled = if (kotlinAsJava) {
            decompiler.decompileClassAsJava(bytes, binary, libraries)
        } else {
            decompiler.decompileClass(bytes, binary, libraries)
        }
        return when (val result = decompiled) {
            is DecompileResult.Decompiled -> DecompiledText.Ready(result.text)
            is DecompileResult.Failed -> DecompiledText.Failed(
                ServiceOutcome.Failure(
                    if (decompiler.id == DecompilerId.JAVAP) {
                        ErrorResult.notFound(
                            rawRef,
                            detail = "could not disassemble $binary with javap: ${result.message}",
                        )
                    } else {
                        ErrorResult.notFound(
                            rawRef,
                            detail = "could not decompile $binary with ${decompiler.id.displayName}: " +
                                "${result.message} (raw bytecode: --engine javap)",
                        )
                    },
                ),
            )
        }
    }

    /**
     * The default-ladder `body` reconstruction (T-073): Vineflower first, then
     * the T-027 `javap` engine when Vineflower fails. Only an exit-1
     * Vineflower failure retries (timeout, crash, unparseable text, a `$VF:`
     * stub body — issue #86 — or a member missing from the reconstruction):
     * ambiguity (exit 2) is structural (D-009) and identical through either
     * engine, so it returns as-is. A `javap` failure too exits 1 naming both
     * causes; a `javap` success exits 0 with `DECOMPILED_JAVAP` provenance.
     * Forced `--engine vineflower` never reaches here — it stays strict
     * (no silent swap).
     */
    private fun defaultBodyOutcome(
        memberRef: MemberSymbolRef,
        rawRef: String,
        binary: String,
        target: ClassInfo,
        bytecodeMatches: List<BytecodeMember>,
        lookupRefs: List<MemberSymbolRef>,
        matchRefs: List<String>,
        specified: Boolean,
        signatureLine: String?,
        doc: List<String>? = null,
        opened: List<OpenRoot>,
        winner: Int,
        label: String,
        warnings: List<Warning>,
        options: BodyOptions,
    ): ServiceOutcome {
        val first = decompiledBodyOutcome(
            memberRef, rawRef, binary, target, bytecodeMatches, lookupRefs, matchRefs, specified,
            signatureLine, doc, opened, winner, label, warnings, options,
        )
        val firstFailure = first as? ServiceOutcome.Failure ?: return first
        if (firstFailure.exitCode != 1) return first
        val second = javapBodyOutcome(
            memberRef, rawRef, binary, target, bytecodeMatches, matchRefs,
            signatureLine, doc, opened, winner, label,
            warnings + decompilerFallbackWarning(binary, firstFailure), options,
        )
        val secondFailure = second as? ServiceOutcome.Failure ?: return second
        if (secondFailure.exitCode != 1) return second
        return ServiceOutcome.Failure(
            ErrorResult.notFound(rawRef, detail = combinedEngineDetail(firstFailure, secondFailure)),
        )
    }

    /**
     * The default-ladder `source` reconstruction (T-073): the `source`
     * counterpart of [defaultBodyOutcome] — same retry rule, same
     * double-failure shape. Whole files, `--lines` windows and `--around`
     * slices all retry through `javap` identically, because the retry wraps
     * the whole decompiled outcome.
     */
    private fun defaultSourceOutcome(
        rawRef: String,
        binary: String,
        label: String,
        target: ClassInfo,
        opened: List<OpenRoot>,
        winner: Int,
        options: SourceOptions,
        warnings: List<Warning>,
    ): ServiceOutcome {
        val first = decompiledSourceOutcome(rawRef, binary, label, target, opened, winner, options, warnings)
        val firstFailure = first as? ServiceOutcome.Failure ?: return first
        if (firstFailure.exitCode != 1) return first
        val second = javapSourceOutcome(
            rawRef, binary, label, target, opened, winner, options,
            warnings + decompilerFallbackWarning(binary, firstFailure),
        )
        val secondFailure = second as? ServiceOutcome.Failure ?: return second
        if (secondFailure.exitCode != 1) return second
        return ServiceOutcome.Failure(
            ErrorResult.notFound(rawRef, detail = combinedEngineDetail(firstFailure, secondFailure)),
        )
    }

    /**
     * The `DECOMPILER_FALLBACK` warning a default-ladder `javap` answer carries
     * (issue #335): the Vineflower failure that sent it there, minus the
     * now-stale `--engine javap` hatch. Only reaches the output when `javap`
     * succeeds; a double failure reports both causes via [combinedEngineDetail].
     */
    private fun decompilerFallbackWarning(binary: String, failure: ServiceOutcome.Failure): Warning =
        Warning(
            WarningCode.DECOMPILER_FALLBACK,
            "${detailOf(failure).removeSuffix(" (raw bytecode: --engine javap)")}; showing javap bytecode instead",
            subject = binary,
        )

    /**
     * One double-failure line naming both ladder causes (T-073): the
     * Vineflower detail (minus its now-stale `--engine javap` hatch pointer —
     * the retry already happened) plus the `javap` detail. Both renderers
     * carry it via [ErrorResult.notFound] (D-007); the join is a fixed
     * string, so bytes stay deterministic.
     */
    private fun combinedEngineDetail(
        first: ServiceOutcome.Failure,
        second: ServiceOutcome.Failure,
    ): String = "${detailOf(first).removeSuffix(" (raw bytecode: --engine javap)")}; ${detailOf(second)}"

    /** The prose behind one exit-1 engine failure, for [combinedEngineDetail]. */
    private fun detailOf(failure: ServiceOutcome.Failure): String = when (val error = failure.error) {
        is ErrorResult.NotFound -> error.detail ?: "not found: ${error.query}"
        is ErrorResult.Generic -> error.message
        is ErrorResult.Ambiguous -> "ambiguous: ${error.candidates.size} candidates for ${error.query}"
    }

    /**
     * The text to look for one member in, or the member already found (issue #358). Vineflower
     * writes a Kotlin class as Kotlin, which the Java parser cannot read:
     *
     * 1. Kotlin text, when the brace-matching lexer finds exactly the member asked for.
     * 2. Otherwise the class decompiled once more as Java, for the Java parser. Only then is
     *    the second decompilation run.
     *
     * A Java class has one text and no [reconstruction].
     */
    private class MemberText(
        val text: String,
        val reconstruction: Reconstruction? = null,
        val body: dev.jdx.sources.SourceBody? = null,
    )

    private sealed interface MemberTextResult {
        data class Ready(val value: MemberText) : MemberTextResult
        data class Failed(val outcome: ServiceOutcome.Failure) : MemberTextResult
    }

    private fun decompiledMemberText(
        target: ClassInfo,
        matches: List<BytecodeMember>,
        opened: List<OpenRoot>,
        winner: Int,
        rawRef: String,
        decompiler: DecompilerEngine,
    ): MemberTextResult {
        val binary = target.name.binaryName
        fun decompile(asJava: Boolean) = decompileClassText(opened, winner, binary, rawRef, decompiler, asJava)
        val first = when (val result = decompile(asJava = false)) {
            is DecompiledText.Failed -> return MemberTextResult.Failed(result.outcome)
            is DecompiledText.Ready -> result.text
        }
        // By the text: `isKotlin` is false for lambdas and `DefaultImpls`, written as Kotlin too.
        if (!dev.jdx.sources.isDecompiledKotlin(first)) return MemberTextResult.Ready(MemberText(first))
        val body = matches.singleOrNull()?.let { decompiledKotlinMember(target, it) }
            ?.let { dev.jdx.sources.findDecompiledKotlin(first, kotlinPathFor(binary), binary, it) }
            ?.takeUnless { VineflowerStubs.isFailureStub(it.text) }
        if (body != null) return MemberTextResult.Ready(MemberText(first, Reconstruction.KOTLIN_BRACE_MATCHED, body))
        return when (val result = decompile(asJava = true)) {
            is DecompiledText.Failed -> MemberTextResult.Failed(result.outcome)
            is DecompiledText.Ready -> MemberTextResult.Ready(MemberText(result.text, Reconstruction.JAVA))
        }
    }

    /**
     * How [match] is declared in Kotlin, or `null` when Kotlin text cannot name it alone. A
     * constructor is one: its statements sit in `init` blocks away from its header. So is a
     * method another one shares Kotlin name and simple parameter types with (`Int` and `Int?`).
     */
    private fun decompiledKotlinMember(target: ClassInfo, match: BytecodeMember): dev.jdx.sources.DecompiledMember? {
        fun nameOf(method: MethodInfo) = kotlinViewOf(target, method)?.displayName ?: method.name
        // Kotlin's one `Int` is both `int` and `Integer`, so boxes share their primitive's key.
        fun keyOf(method: MethodInfo) = nameOf(method) to method.descriptor.parameters.map { type ->
            val key = bodyTypeKey(type).lowercase().let { if (it == "integer") "int" else if (it == "character") "char" else it }
            key to arrayDims(type)
        }
        fun isGenerated(method: MethodInfo) = method.access.has(AccessFlag.SYNTHETIC) || method.access.has(AccessFlag.BRIDGE)
        return when (match) {
            is BytecodeMember.Field -> dev.jdx.sources.DecompiledMember.Property(match.info.name)
            is BytecodeMember.Property -> dev.jdx.sources.DecompiledMember.Property(match.view.propertyName)
            is BytecodeMember.Method -> {
                val method = match.info
                if (method.name == "<init>" || isGenerated(method)) return null
                if (target.methods.count { !isGenerated(it) && keyOf(it) == keyOf(method) } != 1) return null
                dev.jdx.sources.DecompiledMember.Function(
                    name = nameOf(method),
                    spellings = listOfNotNull(
                        method.descriptor.parameters,
                        genericSpelledRef(target, match)?.parameterTypes,
                    ).distinct(),
                    overloads = target.methods.count {
                        !isGenerated(it) && nameOf(it) == nameOf(method) &&
                            it.descriptor.parameters.size == method.descriptor.parameters.size
                    },
                    getter = method.name.takeIf { method.descriptor.parameters.isEmpty() },
                )
            }
        }
    }

    /**
     * [lookupRefs], plus the name Vineflower gives a method Java cannot spell: `next-pVg5ArA`
     * is written `next_pVg5ArA`. Not when another method of the class would get that name too.
     */
    private fun decompiledRefs(
        target: ClassInfo,
        matches: List<BytecodeMember>,
        lookupRefs: List<MemberSymbolRef>,
    ): List<MemberSymbolRef> {
        fun javaName(name: String) =
            name.map { if (Character.isJavaIdentifierPart(it)) it else '_' }.joinToString("")
        val name = (matches.singleOrNull() as? BytecodeMember.Method)?.info?.name ?: return lookupRefs
        val written = javaName(name)
        if (name == "<init>" || written == name) return lookupRefs
        if (target.methods.any { it.name != name && javaName(it.name) == written }) return lookupRefs
        return lookupRefs + lookupRefs.map { it.copy(name = written) }
    }

    /** The path decompiled Kotlin text is labelled with. */
    private fun kotlinPathFor(binary: String): String = javaPathFor(binary).removeSuffix(".java") + ".kt"

    /** The `.java` path decompiled text is keyed under: the outer class file. */
    private fun javaPathFor(binary: String): String =
        binary.substringBefore('$').replace('.', '/') + ".java"

    /**
     * Serves `body <member>` from reconstructed text (T-026): decompiles the
     * winning class, feeds the text through [dev.jdx.sources.MemorySourceRoot]
     * into the T-021 seam, and slices exactly like the sources path — so the
     * answer differs only in provenance. Mirrors the sources loop above; the
     * two degrade differently (a root with sources answers from ground truth,
     * a root without answers here), which is why they are two loops and not
     * one parametrised one. The decompiled slice is lenient: a single
     * Vineflower token JavaParser rejects no longer hides the member.
     */
    private fun decompiledBodyOutcome(
        memberRef: MemberSymbolRef,
        rawRef: String,
        binary: String,
        target: ClassInfo,
        bytecodeMatches: List<BytecodeMember>,
        lookupRefs: List<MemberSymbolRef>,
        matchRefs: List<String>,
        specified: Boolean,
        signatureLine: String?,
        doc: List<String>? = null,
        opened: List<OpenRoot>,
        winner: Int,
        label: String,
        warnings: List<Warning>,
        options: BodyOptions,
    ): ServiceOutcome {
        val decompiled = when (
            val result = decompiledMemberText(target, bytecodeMatches, opened, winner, rawRef, options.decompiler)
        ) {
            is MemberTextResult.Failed -> return result.outcome
            is MemberTextResult.Ready -> result.value
        }
        val text = decompiled.text
        fun answer(body: dev.jdx.sources.SourceBody): ServiceOutcome {
            val fileLines = text.split('\n').map { it.removeSuffix("\r") }
            return ServiceOutcome.Body(
                buildBodyBlock(
                    canonicalRef = matchRefs.singleOrNull() ?: SymbolRefPrinter.print(
                        MemberSymbolRef(
                            declaringType = target.name,
                            name = body.name,
                            parameterTypes = memberRef.parameterTypes,
                        ),
                    ),
                    declaringType = binary,
                    file = body.file,
                    fileLines = fileLines,
                    startLine = body.startLine,
                    endLine = body.endLine,
                    provenance = listOf(
                        Provenance(
                            artifact = label,
                            origin = Origin.DECOMPILED_VINEFLOWER,
                            file = body.file,
                            lineRange = body.startLine..body.endLine,
                            release = classRelease(opened, winner, binary),
                            reconstruction = decompiled.reconstruction,
                        ),
                    ),
                    warnings = warnings.sortedBy { it.code },
                    contextLines = options.contextLines,
                    lineNumbers = options.lineNumbers,
                    maxLines = options.maxLines,
                    signature = signatureLine,
                    doc = doc,
                ),
            )
        }
        decompiled.body?.let { return answer(it) }
        val decompiledRoot = dev.jdx.sources.MemorySourceRoot(mapOf(javaPathFor(binary) to text))
        var memberNotFound = false
        for (lookupRef in decompiledRefs(target, bytecodeMatches, lookupRefs)) {
            when (val found = dev.jdx.sources.findJavaBodiesLenient(decompiledRoot, lookupRef)) {
                is dev.jdx.sources.JavaBodyResult.Found -> {
                    if (!specified && found.bodies.size > 1) {
                        return ServiceOutcome.Failure(ErrorResult.ambiguous(rawRef, matchRefs))
                    }
                    val body = found.bodies.singleOrNull() ?: return ServiceOutcome.Failure(
                        if (matchRefs.size > 1) {
                            ErrorResult.ambiguous(rawRef, matchRefs)
                        } else {
                            // One method in the bytecode, several in the text that fit it (`T[]`
                            // twice): not the caller's ambiguity, so the next engine answers.
                            ErrorResult.notFound(
                                rawRef,
                                detail = "several declarations in the decompiled text of $binary fit $rawRef " +
                                    "(raw bytecode: --engine javap)",
                            )
                        },
                    )
                    // Vineflower "success" that is only a `$VF: Could not
                    // decompile` stub (issue #86) is an engine failure: the
                    // default ladder falls through to javap; forced
                    // `--engine vineflower` exits 1 naming the hatch.
                    if (VineflowerStubs.isFailureStub(body.text)) {
                        return ServiceOutcome.Failure(
                            ErrorResult.notFound(
                                rawRef,
                                detail = "could not decompile $rawRef with vineflower: " +
                                    "${VineflowerStubs.failureReason(body.text)} " +
                                    "(raw bytecode: --engine javap)",
                            ),
                        )
                    }
                    return answer(body)
                }
                is dev.jdx.sources.JavaBodyResult.MemberNotFound -> {
                    memberNotFound = true
                }
                is dev.jdx.sources.JavaBodyResult.NoSource,
                is dev.jdx.sources.JavaBodyResult.NotJava,
                -> {
                    // Unreachable: the root holds exactly the decompiled file —
                    // kept for exhaustiveness (L-073).
                    memberNotFound = true
                }
                is dev.jdx.sources.JavaBodyResult.ParserUnavailable -> {
                    // Unreachable: the Java seam never emits this (no parser
                    // involved) — kept for exhaustiveness.
                    memberNotFound = true
                }
                is dev.jdx.sources.JavaBodyResult.ParseError ->
                    return ServiceOutcome.Failure(
                        ErrorResult.notFound(
                            rawRef,
                            detail = "could not parse decompiled text for $binary: ${found.message} " +
                                "(member exists in bytecode; file view still works: " +
                                "jdx source '$binary' --engine vineflower) " +
                                "(raw bytecode: --engine javap)",
                        ),
                    )
            }
        }
        check(memberNotFound) { "lookup spellings exhausted without a terminal result" }
        return ServiceOutcome.Failure(
            ErrorResult.notFound(
                rawRef,
                detail = "$rawRef has no decompiled counterpart in $label " +
                    "(SOURCES_VERSION_MISMATCH)",
            ),
        )
    }

    /**
     * Serves `source <type>` from reconstructed text (T-026): whole file,
     * `--lines` window, or `--around` member slice. The windowing math is
     * shared with the sources path ([fileSourceOutcome]); only the text
     * origin differs.
     */
    private fun decompiledSourceOutcome(
        rawRef: String,
        binary: String,
        label: String,
        target: ClassInfo,
        opened: List<OpenRoot>,
        winner: Int,
        options: SourceOptions,
        warnings: List<Warning>,
    ): ServiceOutcome {
        val aroundRaw = options.aroundRef
        if (aroundRaw != null) {
            val matched = matchAroundMember(target, aroundRaw, rawRef)
            if (matched is AroundMatch.Failed) return matched.outcome
            matched as AroundMatch.Ready
            val decompiled = when (
                val result = decompiledMemberText(target, matched.matches, opened, winner, rawRef, options.decompiler)
            ) {
                is MemberTextResult.Failed -> return result.outcome
                is MemberTextResult.Ready -> result.value
            }
            return decompiledAroundOutcome(
                binary = binary,
                rawRef = rawRef,
                aroundRaw = aroundRaw,
                label = label,
                target = target,
                effectiveRef = matched.effectiveRef,
                lookupRefs = decompiledRefs(target, matched.matches, matched.lookupRefs),
                matchRefs = matched.matchRefs,
                specified = matched.specified,
                decompiled = decompiled,
                options = options,
                warnings = warnings,
                release = classRelease(opened, winner, binary),
            )
        }
        val text = when (
            val decompiled = decompileClassText(opened, winner, binary, rawRef, options.decompiler)
        ) {
            is DecompiledText.Failed -> return decompiled.outcome
            is DecompiledText.Ready -> decompiled.text
        }
        val isKotlin = dev.jdx.sources.isDecompiledKotlin(text)
        return fileSourceOutcome(
            binary = binary,
            rawRef = rawRef,
            artifact = label,
            file = if (isKotlin) kotlinPathFor(binary) else javaPathFor(binary),
            fileLines = splitTextLines(text),
            window = options.lines,
            origin = Origin.DECOMPILED_VINEFLOWER,
            reconstruction = if (isKotlin) Reconstruction.KOTLIN else null,
            warnings = warnings,
            options = options,
            release = classRelease(opened, winner, binary),
        )
    }

    /**
     * Serves `--around <member-ref>` from reconstructed text (T-026): the
     * member is located through the T-021 seam over the decompiled file, with
     * overload ambiguity decided from bytecode first (D-009) exactly like the
     * sources path ([aroundOutcome]). The slice is lenient like [decompiledBodyOutcome].
     */
    private fun decompiledAroundOutcome(
        binary: String,
        rawRef: String,
        aroundRaw: String,
        label: String,
        target: ClassInfo,
        effectiveRef: MemberSymbolRef,
        lookupRefs: List<MemberSymbolRef>,
        matchRefs: List<String>,
        specified: Boolean,
        decompiled: MemberText,
        options: SourceOptions,
        warnings: List<Warning>,
        release: Int? = null,
    ): ServiceOutcome {
        val text = decompiled.text
        fun answer(body: dev.jdx.sources.SourceBody): ServiceOutcome = ServiceOutcome.Source(
            buildSourceBlock(
                canonicalRef = binary,
                declaringType = binary,
                file = body.file,
                fileLines = splitTextLines(text),
                startLine = body.startLine,
                endLine = body.endLine,
                provenance = listOf(
                    Provenance(
                        artifact = label,
                        origin = Origin.DECOMPILED_VINEFLOWER,
                        file = body.file,
                        lineRange = body.startLine..body.endLine,
                        release = release,
                        reconstruction = decompiled.reconstruction,
                    ),
                ),
                warnings = warnings.sortedBy { it.code },
                contextLines = options.contextLines,
                lineNumbers = options.lineNumbers,
                maxLines = options.maxLines,
            ),
        )
        decompiled.body?.let { return answer(it) }
        val decompiledRoot = dev.jdx.sources.MemorySourceRoot(mapOf(javaPathFor(binary) to text))
        var memberNotFound = false
        for (lookupRef in lookupRefs) {
            when (val found = dev.jdx.sources.findJavaBodiesLenient(decompiledRoot, lookupRef)) {
                is dev.jdx.sources.JavaBodyResult.Found -> {
                    if (!specified && found.bodies.size > 1) {
                        return ServiceOutcome.Failure(ErrorResult.ambiguous(aroundRaw, matchRefs))
                    }
                    val body = found.bodies.singleOrNull() ?: return ServiceOutcome.Failure(
                        if (matchRefs.size > 1) {
                            ErrorResult.ambiguous(aroundRaw, matchRefs)
                        } else {
                            // One method in the bytecode, several in the text that fit it (`T[]`
                            // twice): not the caller's ambiguity, so the next engine answers.
                            ErrorResult.notFound(
                                aroundRaw,
                                detail = "several declarations in the decompiled text of $binary fit $aroundRaw " +
                                    "(raw bytecode: --engine javap)",
                            )
                        },
                    )
                    // Same `$VF:` stub law as [decompiledBodyOutcome] (issue #86):
                    // a marker-only around-slice is an engine failure, not source.
                    if (VineflowerStubs.isFailureStub(body.text)) {
                        return ServiceOutcome.Failure(
                            ErrorResult.notFound(
                                aroundRaw,
                                detail = "could not decompile $aroundRaw with vineflower: " +
                                    "${VineflowerStubs.failureReason(body.text)} " +
                                    "(raw bytecode: --engine javap)",
                            ),
                        )
                    }
                    return answer(body)
                }
                is dev.jdx.sources.JavaBodyResult.MemberNotFound -> {
                    memberNotFound = true
                }
                is dev.jdx.sources.JavaBodyResult.NoSource,
                is dev.jdx.sources.JavaBodyResult.NotJava,
                -> {
                    // Unreachable: the root holds exactly the decompiled file —
                    // kept for exhaustiveness (L-073).
                    memberNotFound = true
                }
                is dev.jdx.sources.JavaBodyResult.ParserUnavailable -> {
                    // Unreachable: the Java seam never emits this (no parser
                    // involved) — kept for exhaustiveness.
                    memberNotFound = true
                }
                is dev.jdx.sources.JavaBodyResult.ParseError ->
                    return ServiceOutcome.Failure(
                        ErrorResult.notFound(
                            rawRef,
                            detail = "could not parse decompiled text for $binary: ${found.message} " +
                                "(member exists in bytecode; file view still works: " +
                                "jdx source '$binary' --engine vineflower) " +
                                "(raw bytecode: --engine javap)",
                        ),
                    )
            }
        }
        check(memberNotFound) { "lookup spellings exhausted without a terminal result" }
        return ServiceOutcome.Failure(
            ErrorResult.notFound(
                aroundRaw,
                detail = "$aroundRaw has no decompiled counterpart in $label " +
                    "(SOURCES_VERSION_MISMATCH)",
            ),
        )
    }

    // -- javap engine (T-027) ----------------------------------------------------

    /**
     * The erased descriptor behind one bytecode match: the key the `javap`
     * `descriptor:` lines carry, so disassembly sections pair with the same
     * match the sources path would slice for.
     */
    private fun javapDescriptorOf(match: BytecodeMember): String = when (match) {
        is BytecodeMember.Method -> match.info.descriptor.descriptor
        is BytecodeMember.Field -> match.info.type.descriptor
        // T-078 properties have no javap section (T-039 owns bodies): callers
        // filter properties before reaching here; this branch never fires.
        is BytecodeMember.Property -> ""
    }

    /**
     * The member name behind one bytecode match, in `javap` terms: `<init>`
     * for constructors (printed as the FQN), the plain name otherwise.
     */
    private fun javapNameOf(match: BytecodeMember): String = when (match) {
        is BytecodeMember.Method -> match.info.name
        is BytecodeMember.Field -> match.info.name
        is BytecodeMember.Property -> match.view.propertyName
    }

    /**
     * Serves `body <member> --engine javap` (T-027): disassembles the winning
     * class through [BodyOptions.javapDecompiler] and serves the matched
     * member's section — the IDE's *Show Bytecode* action. Overload ambiguity
     * was already decided from bytecode (D-009); the erased descriptor pairs
     * the match with its section, so erased-vs-generic query spellings need
     * no retry here. Presentation (`--context`, `--line-numbers`,
     * `--max-lines`, `--with-signature`) is byte-identical in shape to the
     * sources path — only the provenance differs.
     */
    private fun javapBodyOutcome(
        memberRef: MemberSymbolRef,
        rawRef: String,
        binary: String,
        target: ClassInfo,
        bytecodeMatches: List<BytecodeMember>,
        matchRefs: List<String>,
        signatureLine: String?,
        doc: List<String>? = null,
        opened: List<OpenRoot>,
        winner: Int,
        label: String,
        warnings: List<Warning>,
        options: BodyOptions,
    ): ServiceOutcome {
        val text = when (
            val disassembled = decompileClassText(opened, winner, binary, rawRef, options.javapDecompiler)
        ) {
            is DecompiledText.Failed -> return disassembled.outcome
            is DecompiledText.Ready -> disassembled.text
        }
        val sections = splitJavapSections(text)
        // Non-empty by construction: `executeBody` returns before this point
        // when no bytecode member matches. Bridge/covariant pairs share name
        // and erased parameters but carry distinct descriptors (and returns):
        // the first declaration-order match wins, mirroring the
        // `--with-signature` header choice above.
        val first = bytecodeMatches.first()
        val section = findJavapSection(sections, javapNameOf(first), javapDescriptorOf(first))
            ?: return ServiceOutcome.Failure(
                ErrorResult.notFound(
                    rawRef,
                    detail = "$rawRef has no disassembled counterpart in $label " +
                        "(SOURCES_VERSION_MISMATCH)",
                ),
            )
        val fileLines = splitTextLines(text)
        val answered = classRelease(opened, winner, binary)
        return ServiceOutcome.Body(
            buildBodyBlock(
                canonicalRef = matchRefs.singleOrNull() ?: SymbolRefPrinter.print(
                    MemberSymbolRef(
                        declaringType = target.name,
                        name = memberRef.name,
                        parameterTypes = memberRef.parameterTypes,
                    ),
                ),
                declaringType = binary,
                file = javaPathFor(binary),
                fileLines = fileLines,
                startLine = section.startLine,
                endLine = section.endLine,
                provenance = listOf(
                    Provenance(
                        artifact = label,
                        origin = Origin.DECOMPILED_JAVAP,
                        file = javaPathFor(binary),
                        lineRange = section.startLine..section.endLine,
                        release = answered,
                    ),
                ),
                warnings = warnings.sortedBy { it.code },
                contextLines = options.contextLines,
                lineNumbers = options.lineNumbers,
                maxLines = options.maxLines,
                signature = signatureLine,
                doc = doc,
            ),
        )
    }

    /**
     * Serves `source <type> --engine javap` (T-027): whole disassembly,
     * `--lines` window, or `--around` member section. The windowing math is
     * the shared [fileSourceOutcome]; only the text origin differs.
     */
    private fun javapSourceOutcome(
        rawRef: String,
        binary: String,
        label: String,
        target: ClassInfo,
        opened: List<OpenRoot>,
        winner: Int,
        options: SourceOptions,
        warnings: List<Warning>,
    ): ServiceOutcome {
        val text = when (
            val disassembled = decompileClassText(opened, winner, binary, rawRef, options.javapDecompiler)
        ) {
            is DecompiledText.Failed -> return disassembled.outcome
            is DecompiledText.Ready -> disassembled.text
        }
        val aroundRaw = options.aroundRef
        if (aroundRaw != null) {
            val matched = matchAroundMember(target, aroundRaw, rawRef)
            if (matched is AroundMatch.Failed) return matched.outcome
            matched as AroundMatch.Ready
            return javapAroundOutcome(
                binary = binary,
                aroundRaw = aroundRaw,
                label = label,
                target = target,
                matched = matched,
                text = text,
                options = options,
                warnings = warnings,
                release = classRelease(opened, winner, binary),
            )
        }
        return fileSourceOutcome(
            binary = binary,
            rawRef = rawRef,
            artifact = label,
            file = javaPathFor(binary),
            fileLines = splitTextLines(text),
            window = options.lines,
            origin = Origin.DECOMPILED_JAVAP,
            warnings = warnings,
            options = options,
            release = classRelease(opened, winner, binary),
        )
    }

    /**
     * Serves `source --around <member-ref> --engine javap` (T-027): the member
     * is located through its erased descriptor (the same bytecode-first match
     * [matchAroundMember] decided), and its disassembly section is expanded by
     * `--context` exactly like the sources path.
     */
    private fun javapAroundOutcome(
        binary: String,
        aroundRaw: String,
        label: String,
        target: ClassInfo,
        matched: AroundMatch.Ready,
        text: String,
        options: SourceOptions,
        warnings: List<Warning>,
        release: Int? = null,
    ): ServiceOutcome {
        // `matchAroundMember` already proved exactly one resolvable member
        // (ambiguity exits 2 there); the first declaration-order match is the
        // section served, mirroring [javapBodyOutcome].
        val first = matched.matches.firstOrNull()
            ?: return ServiceOutcome.Failure(
                ErrorResult.notFound(aroundRaw, suggestSimilarMember(target, matched.effectiveRef.name)),
            )
        val section = findJavapSection(splitJavapSections(text), javapNameOf(first), javapDescriptorOf(first))
            ?: return ServiceOutcome.Failure(
                ErrorResult.notFound(
                    aroundRaw,
                    detail = "$aroundRaw has no disassembled counterpart in $label " +
                        "(SOURCES_VERSION_MISMATCH)",
                ),
            )
        val fileLines = splitTextLines(text)
        return ServiceOutcome.Source(
            buildSourceBlock(
                canonicalRef = binary,
                declaringType = binary,
                file = javaPathFor(binary),
                fileLines = fileLines,
                startLine = section.startLine,
                endLine = section.endLine,
                provenance = listOf(
                    Provenance(
                        artifact = label,
                        origin = Origin.DECOMPILED_JAVAP,
                        file = javaPathFor(binary),
                        lineRange = section.startLine..section.endLine,
                        release = release,
                    ),
                ),
                warnings = warnings.sortedBy { it.code },
                contextLines = options.contextLines,
                lineNumbers = options.lineNumbers,
                maxLines = options.maxLines,
            ),
        )
    }

    /**
     * Serves a whole file or `--lines` window from already-read lines —
     * shared by the sources path ([sourceOutcome], via [readSourceLines]) and
     * the decompiled path (via [splitTextLines]), so window clamping and
     * beyond-EOF honesty cannot drift between origins.
     */
    private fun fileSourceOutcome(
        binary: String,
        rawRef: String,
        artifact: String,
        file: String,
        fileLines: List<String>,
        window: Pair<Int, Int>?,
        origin: Origin,
        warnings: List<Warning>,
        options: SourceOptions,
        release: Int? = null,
        reconstruction: Reconstruction? = null,
    ): ServiceOutcome {
        val (startLine, endLine) = if (window != null) {
            if (window.first > fileLines.size) {
                return ServiceOutcome.Failure(
                    ErrorResult.notFound(
                        rawRef,
                        detail = "--lines ${window.first}:${window.second} is beyond $file " +
                            "(${fileLines.size} lines)",
                    ),
                )
            }
            window.first to minOf(window.second, fileLines.size)
        } else {
            1 to fileLines.size.coerceAtLeast(1)
        }
        return ServiceOutcome.Source(
            buildSourceBlock(
                canonicalRef = binary,
                declaringType = binary,
                file = file,
                fileLines = fileLines,
                startLine = startLine,
                endLine = endLine,
                provenance = listOf(
                    Provenance(
                        artifact = artifact,
                        origin = origin,
                        file = file,
                        lineRange = startLine..endLine,
                        release = release,
                        reconstruction = reconstruction,
                    ),
                ),
                warnings = warnings.sortedBy { it.code },
                contextLines = 0,
                lineNumbers = options.lineNumbers,
                maxLines = options.maxLines,
            ),
        )
    }

    /**
     * Reads one source file as display lines: split on newlines with `\r`
     * stripped, dropping a single trailing empty line when the file ends with
     * a newline — otherwise every newline-terminated file gains a phantom
     * extra line (a 38-line file would report `1-39`). Returns `null` when the
     * entry cannot be read. Member ranges from the T-021 seam never address
     * the dropped line (no declaration covers it), so `--around` shares this
     * numbering safely. Internal (not private) so the golden suite serves the
     * byte-identical lines the service would.
     */
    internal fun readSourceLines(
        sources: dev.jdx.sources.SourceRoot,
        path: String,
    ): List<String>? = try {
        splitTextLines(
            sources.openSource(path).use { it.readBytes().toString(Charsets.UTF_8) },
        )
    } catch (e: Exception) {
        null
    }

    /**
     * Splits source text into display lines: newlines with `\r` stripped,
     * dropping a single trailing empty line when the text ends with a newline
     * — otherwise every newline-terminated file gains a phantom extra line.
     * Shared by the sources path ([readSourceLines]) and the decompiled path,
     * so both number lines identically.
     */
    internal fun splitTextLines(text: String): List<String> {
        val lines = text.split('\n').map { line -> line.removeSuffix("\r") }
        return if (lines.size > 1 && lines.last().isEmpty()) lines.dropLast(1) else lines
    }

    /**
     * Serves `source <type>`: resolves the type from bytecode (D-009), then
     * serves the winning root's paired sources — whole file, `--lines`
     * window, or `--around` member slice — as one verbatim [SourceBlock].
     */
    private fun executeSource(
        typeName: TypeName.ClassType,
        rawRef: String,
        roots: RootsSpec,
        options: SourceOptions,
        candidateScope: Set<String>? = null,
    ): ServiceOutcome {
        val opened = openRoots(roots)
        try {
            val binariesByRoot = opened.map { it.root.classEntryPaths().map(::entryToBinary).toSet() }
            val providers = mutableMapOf<String, MutableList<Int>>()
            binariesByRoot.forEachIndexed { index, binaries ->
                for (binary in binaries) providers.getOrPut(binary) { mutableListOf() }.add(index)
            }
            val allBinaries = providers.keys

            val candidates = matchCandidates(typeName, candidateScope ?: allBinaries)
            if (candidates.isEmpty()) {
                val suggestions = suggestSimilar(typeName.simpleName, allBinaries)
                return ServiceOutcome.Failure(ErrorResult.notFound(rawRef, suggestions, detail = gameJarHint(typeName.packageName, roots.extraWarnings)))
            }
            if (candidates.size > 1) {
                return ServiceOutcome.Failure(ErrorResult.ambiguous(rawRef, candidates))
            }
            val binary = candidates.single()
            val winner = providers.getValue(binary).first()

            val warnings = mutableListOf<Warning>()
            warnings.addAll(roots.extraWarnings)
            for (open in opened) warnings.addAll(open.root.warnings)
            val extraProviders = providers.getValue(binary).drop(1)
            if (extraProviders.isNotEmpty()) {
                val names = listOf(winner).plus(extraProviders).map { rootLabel(opened[it], binary) }
                warnings.add(
                    Warning(
                        code = WarningCode.DUPLICATE_FQN,
                        message = "$binary is provided by ${names.joinToString(", ")}; " +
                            "showing ${names.first()} (classpath order)",
                        subject = binary,
                    ),
                )
            }

            val workspace = Workspace(opened, providers, warnings)
            val target = workspace.load(binary)
            if (target == null) {
                return failure(
                    5,
                    rawRef,
                    "artifact read error: $binary in ${rootLabel(opened[winner], binary)} cannot be parsed",
                )
            }

            // The one `--around` check that needs supertypes; everything else about the
            // member is settled in [matchAroundMember].
            options.aroundRef?.let { aroundRaw ->
                val around = (SymbolRefParser.parse(aroundRaw) as? SymbolRefParseResult.Ok)?.ref as? MemberSymbolRef
                if (around != null && matchBytecodeMembers(target, around).isNotEmpty() &&
                    matchBytecodeMembers(target, around, workspace = workspace).isEmpty()
                ) {
                    return ServiceOutcome.Failure(
                        ErrorResult.notFound(aroundRaw, suggestSimilarMember(target, around.name)),
                    )
                }
            }

            val label = rootLabel(opened[winner], binary)
            // `--engine vineflower` skips the paired sources entirely (T-026):
            // the class is always reconstructed, even when sources are paired.
            if (options.engine == DecompilerId.VINEFLOWER) {
                return decompiledSourceOutcome(rawRef, binary, label, target, opened, winner, options, warnings)
            }
            // `--engine javap` skips the paired sources entirely (T-027): the
            // class is always disassembled, even when sources are paired.
            if (options.engine == DecompilerId.JAVAP) {
                return javapSourceOutcome(rawRef, binary, label, target, opened, winner, options, warnings)
            }
            val scalaPlace = if (target.isScala && options.aroundRef == null) workspace.locateScala(target, null) else null
            val scalaSpan = (scalaPlace as? ScalaSourceResult.Located)?.span
            if (scalaPlace is ScalaSourceResult.NotRecorded) {
                withScannedScala(opened[winner], target, scalaPlace.target, warnings) { file, _ ->
                    fileSourceOutcome(
                        binary, rawRef, file.root.displayName, file.path, file.lines, options.lines, Origin.LEXER, warnings, options,
                        classRelease(opened, winner, binary),
                    )
                }?.let { return it }
            }
            if (scalaSpan != null) {
                withScalaFile(opened[winner], scalaSpan, binary, warnings) { file ->
                    fileSourceOutcome(
                        binary, rawRef, file.root.displayName, file.path, file.lines, options.lines, Origin.SOURCES, warnings, options,
                        classRelease(opened, winner, binary),
                    )
                }?.let { return it }
            }
            val sources = sliceableSourcesFor(opened[winner], target)
                // No sources root is routine (most jars ship without one): the
                // ladder degrades to reconstruction (T-026), then to raw
                // disassembly when reconstruction itself fails (T-073) —
                // not a dead end.
                ?: return defaultSourceOutcome(rawRef, binary, label, target, opened, winner, options, warnings)
            try {
                return sourceOutcome(binary, rawRef, label, target, sources, options, warnings, opened, winner)
            } finally {
                runCatching { sources.close() }
            }
        } finally {
            opened.forEach { it.root.close() }
        }
    }

    /**
     * Reads the source file behind [binary] and slices the requested window.
     * Whole files and `--lines` windows are verbatim text (no parse); only
     * `--around` parses via the T-021 seam to locate the member.
     */
    private fun sourceOutcome(
        binary: String,
        rawRef: String,
        label: String,
        target: ClassInfo,
        sources: dev.jdx.sources.SourceRoot,
        options: SourceOptions,
        warnings: List<Warning>,
        opened: List<OpenRoot>,
        winner: Int,
    ): ServiceOutcome {
        val aroundRaw = options.aroundRef
        if (aroundRaw != null) {
            return aroundOutcome(binary, rawRef, aroundRaw, label, target, sources, options, warnings, opened, winner)
        }
        // `.kt` flesh (T-039): whole files need no PSI parse, only the path —
        // and the Kotlin scan confirms it, so a same-package mention never
        // serves the wrong file. Java keeps its precedence (a `.java` sibling
        // wins over a `.kt` direct hit per T-074).
        val path = dev.jdx.sources.findJavaSourcePath(sources, binary)
            ?.takeIf { !it.endsWith(".kt") }
            ?: openKotlinParserFor(
                options.kotlinUserHome,
                options.kotlinSidecarOs,
                options.kotlinSidecarEnv,
            ).use { kt ->
                dev.jdx.sources.findKotlinSourcePath(sources, binary, kt)
            }
            ?: return noSourceFileOutcome(binary, rawRef, label, sources)
        val fileLines = readSourceLines(sources, path)
            ?: return failure(5, rawRef, "source read error: cannot read $path")
        val allWarnings = warnings + listOfNotNull(
            mismatchWarning(
                target,
                sources,
                binary,
                kotlinHome = options.kotlinUserHome,
                kotlinOs = options.kotlinSidecarOs,
                kotlinEnv = options.kotlinSidecarEnv,
            ),
            // Natively neither the path nor its members could be confirmed against the class.
            skippedKotlinWarning(NativeImage.isNative() && path.endsWith(".kt"), binary),
        )
        return fileSourceOutcome(
            binary = binary,
            rawRef = rawRef,
            artifact = sources.displayName,
            file = path,
            fileLines = fileLines,
            window = options.lines,
            origin = Origin.SOURCES,
            warnings = allWarnings,
            options = options,
            release = classRelease(opened, winner, binary),
        )
    }

    /**
     * Maps a missing source file to its honest degradation: a `.kt`-only root
     * whose file the Kotlin scan could not confirm names the sidecar (T-039);
     * a root that holds no file at all for the class names a possible version
     * mismatch (T-028) — reconstruction is only the fallback when no sources
     * root exists at all.
     */
    private fun noSourceFileOutcome(
        binary: String,
        rawRef: String,
        label: String,
        sources: dev.jdx.sources.SourceRoot,
    ): ServiceOutcome {
        val available = try {
            sources.sourcePaths().toSet()
        } catch (e: Exception) {
            return failure(5, rawRef, "source read error: cannot list $label: ${e.message}")
        }
        val ktOnly = dev.jdx.sources.sourceCandidatesFor(binary)
            .filter { it.endsWith(".kt") }.any { it in available }
        if (ktOnly) {
            return ServiceOutcome.Failure(
                ErrorResult.notFound(
                    rawRef,
                    detail = "$binary only ships Kotlin sources here " +
                        "(${dev.jdx.sources.kotlinMissingHint()})",
                ),
            )
        }
        return ServiceOutcome.Failure(
            ErrorResult.notFound(
                rawRef,
                detail = "$binary has no source counterpart in $label " +
                    "(SOURCES_VERSION_MISMATCH)",
            ),
        )
    }

    /**
     * Matches an `--around` member against bytecode (D-009) with the
     * erased→generic-spelling retry keys: shared by the sources path
     * ([aroundOutcome]) and the decompiled path, so ambiguity and did-you-mean
     * cannot drift between origins.
     */
    private sealed interface AroundMatch {
        data class Ready(
            val effectiveRef: MemberSymbolRef,
            val lookupRefs: List<MemberSymbolRef>,
            val matchRefs: List<String>,
            val specified: Boolean,
            /** The bytecode-first matches (D-009) the refs above were built from. */
            val matches: List<BytecodeMember>,
        ) : AroundMatch

        data class Failed(val outcome: ServiceOutcome) : AroundMatch
    }

    private fun matchAroundMember(target: ClassInfo, aroundRaw: String, rawRef: String): AroundMatch {
        val parsed = SymbolRefParser.parse(aroundRaw)
        val aroundRef = (parsed as? SymbolRefParseResult.Ok)?.ref as? MemberSymbolRef
            ?: return AroundMatch.Failed(
                failure(3, rawRef, "usage error: invalid --around reference '$aroundRaw'"),
            )
        val effectiveRef = aroundRef.copy(declaringType = target.name)
        // Overload ambiguity is structural (D-009): decided from bytecode
        // before any source is read, so a stale sources jar cannot mislead.
        val bytecodeMatches = matchBytecodeMembers(target, effectiveRef)
        if (bytecodeMatches.isEmpty()) {
            if (effectiveRef.name == "<clinit>") {
                return AroundMatch.Failed(
                    failure(3, rawRef, "usage error: static initialisers have no source to center on: '$aroundRaw'"),
                )
            }
            return AroundMatch.Failed(
                ServiceOutcome.Failure(
                    ErrorResult.notFound(aroundRaw, suggestSimilarMember(target, effectiveRef.name)),
                ),
            )
        }
        val specified = effectiveRef.parameterTypes != null
        val matchRefs = canonicalMemberRefs(target, bytecodeMatches)
        if (!specified && bytecodeMatches.size > 1) {
            return AroundMatch.Failed(ServiceOutcome.Failure(ErrorResult.ambiguous(aroundRaw, matchRefs)))
        }
        if (specified && bytecodeMatches.size > 1 && effectiveRef.returnType == null) {
            return AroundMatch.Failed(ServiceOutcome.Failure(ErrorResult.ambiguous(aroundRaw, matchRefs)))
        }
        // Source lookup spellings: the query as written, plus — for generic
        // members queried in erased form (`identity(java.lang.Object)` for
        // `U identity(U)`) — the generic signature's own spellings (`U`),
        // which is what the source text actually says. Bytecode stays the
        // authority (the match above already proved the member); these are
        // just the keys the T-021 narrowing understands.
        val lookupRefs = sourceLookupRefs(target, effectiveRef, bytecodeMatches)
        return AroundMatch.Ready(effectiveRef, lookupRefs, matchRefs, specified, bytecodeMatches)
    }

    /**
     * Serves `--around <member-ref>`: locates the member through the T-021
     * seam and slices its range expanded by `--context`. Overload ambiguity
     * is decided from bytecode first (D-009), mirroring [executeBody].
     */
    private fun aroundOutcome(
        binary: String,
        rawRef: String,
        aroundRaw: String,
        label: String,
        target: ClassInfo,
        sources: dev.jdx.sources.SourceRoot,
        options: SourceOptions,
        warnings: List<Warning>,
        opened: List<OpenRoot>,
        winner: Int,
    ): ServiceOutcome {
        val matched = matchAroundMember(target, aroundRaw, rawRef)
        if (matched is AroundMatch.Failed) return matched.outcome
        matched as AroundMatch.Ready
        val (effectiveRef, lookupRefs, matchRefs, specified) = matched
        // `.kt` member spellings for the Kotlin attempt (T-039).
        val ktAliases = kotlinSourceAliases(target, matched.matches.singleOrNull())
        // One `--around` parser (T-039): cheap to open, parsed only when a
        // `.kt` member actually centers the slice.
        val ktParser = openKotlinParserFor(
            options.kotlinUserHome,
            options.kotlinSidecarOs,
            options.kotlinSidecarEnv,
        )
        try {
            var memberNotFound = false
            for (lookupRef in lookupRefs) {
                // `.kt` flesh (T-039): same NoSource/NotJava → Kotlin mapping
                // as the body path; the Found shape below serves both.
                val found = when (
                    val java = dev.jdx.sources.findJavaBodies(sources, lookupRef)
                ) {
                    is dev.jdx.sources.JavaBodyResult.NoSource,
                    is dev.jdx.sources.JavaBodyResult.NotJava,
                    -> dev.jdx.sources.findKotlinBodies(sources, lookupRef, ktParser, ktAliases)
                    else -> java
                }
                when (found) {
                is dev.jdx.sources.JavaBodyResult.Found -> {
                    if (!specified && found.bodies.size > 1) {
                        return ServiceOutcome.Failure(ErrorResult.ambiguous(aroundRaw, matchRefs))
                    }
                    val body = found.bodies.singleOrNull()
                        ?: return ServiceOutcome.Failure(ErrorResult.ambiguous(aroundRaw, matchRefs))
                    val fileLines = readSourceLines(sources, body.file)
                        ?: return failure(5, rawRef, "source read error: cannot read ${body.file}")
                    val allWarnings = warnings + listOfNotNull(mismatchWarning(target, sources, binary, ktParser))
                    return ServiceOutcome.Source(
                        buildSourceBlock(
                            canonicalRef = binary,
                            declaringType = binary,
                            file = body.file,
                            fileLines = fileLines,
                            startLine = body.startLine,
                            endLine = body.endLine,
                            provenance = listOf(
                                Provenance(
                                    artifact = sources.displayName,
                                    origin = Origin.SOURCES,
                                    file = body.file,
                                    lineRange = body.startLine..body.endLine,
                                    release = classRelease(opened, winner, binary),
                                ),
                            ),
                            warnings = allWarnings.sortedBy { it.code },
                            contextLines = options.contextLines,
                            lineNumbers = options.lineNumbers,
                            maxLines = options.maxLines,
                        ),
                    )
                }
                is dev.jdx.sources.JavaBodyResult.MemberNotFound -> {
                    memberNotFound = true
                }
                is dev.jdx.sources.JavaBodyResult.NoSource ->
                    // The sources root exists but holds no file for this
                    // class: a stale or mismatched sources jar (T-028), not
                    // a missing one — mirrors [noSourceFileOutcome].
                    return ServiceOutcome.Failure(
                        ErrorResult.notFound(
                            rawRef,
                            detail = "$binary has no source counterpart in $label " +
                                "(SOURCES_VERSION_MISMATCH)",
                        ),
                    )
                is dev.jdx.sources.JavaBodyResult.NotJava ->
                    // Unreachable: the mapping above sends every `NotJava`
                    // through the Kotlin seam, which never emits it — kept
                    // for exhaustiveness.
                    return ServiceOutcome.Failure(
                        ErrorResult.notFound(
                            rawRef,
                            detail = "$binary has no source counterpart in $label " +
                                "(SOURCES_VERSION_MISMATCH)",
                        ),
                    )
                is dev.jdx.sources.JavaBodyResult.ParserUnavailable ->
                    // No usable PSI (T-039): the `.kt` file might as well be
                    // absent — degrade down the reconstruction ladder, which
                    // centers `--around` on decompiled/javap text.
                    return defaultSourceOutcome(
                        rawRef, binary, label, target, opened, winner, options,
                        warnings + listOfNotNull(skippedKotlinWarning(ktParser, binary)),
                    )
                is dev.jdx.sources.JavaBodyResult.ParseError ->
                    return failure(5, rawRef, found.message)
            }
        }
        check(memberNotFound) { "lookup spellings exhausted without a terminal result" }
        return ServiceOutcome.Failure(
            ErrorResult.notFound(
                aroundRaw,
                detail = "$aroundRaw has no source counterpart in $label " +
                    "(SOURCES_VERSION_MISMATCH)",
            ),
        )
    } finally {
        runCatching { ktParser.close() }
    }
    }

    /**
     * The refs to look [matches] up by in source text: [ref] as written, then, for a single
     * match, its generic spelling. Sources are matched on array dimensions and written
     * qualifiers, so the written ref takes both from the match: `join(String)` asks for
     * `join(java.lang.String[])` once the bytecode has settled that this is the method
     * meant (issue #353).
     */
    private fun sourceLookupRefs(
        target: ClassInfo,
        ref: MemberSymbolRef,
        matches: List<BytecodeMember>,
    ): List<MemberSymbolRef> {
        val have = (matches.firstOrNull() as? BytecodeMember.Method)?.info?.descriptor?.parameters
        val wanted = writtenParameters(ref)
        val written = if (have == null || wanted == null || have.size < wanted.size) {
            ref
        } else {
            ref.copy(
                parameterTypes = wanted.zip(have) { want, actual ->
                    // A type variable (`U`) is not the erased type's name: keep it as written.
                    val element = if (namesType(want, actual)) elementOf(actual) else elementOf(want)
                    val dims = arrayDims(actual)
                    if (dims == 0) element else arrayTypeName(element, dims)
                },
            )
        }
        return listOfNotNull(written, matches.singleOrNull()?.let { genericSpelledRef(target, it) }).distinct()
    }

    /**
     * The generic signature's spelling of a matched member's parameters (`U` for
     * `U identity(U)`), or `null` when there is none (non-generic members, fields).
     * Used as a second source-lookup key when the query came in erased form.
     */
    private fun genericSpelledRef(target: ClassInfo, match: BytecodeMember): MemberSymbolRef? {
        val info = (match as? BytecodeMember.Method)?.info ?: return null
        val generic = info.genericSignature ?: return null
        val spelled = generic.parameters.map { sigToTypeName(it) ?: return null }
        return MemberSymbolRef(declaringType = target.name, name = info.name, parameterTypes = spelled)
    }

    private fun sigToTypeName(sig: dev.jdx.core.model.TypeSignature): TypeName? = when (sig) {
        is dev.jdx.core.model.TypeVariableSignature ->
            TypeName.ClassType("", listOf(sig.name))
        is dev.jdx.core.model.BaseTypeSignature ->
            TypeName.PrimitiveType(sig.primitive)
        is dev.jdx.core.model.ArrayTypeSignature ->
            sigToTypeName(sig.elementType)?.let { arrayTypeName(it, 1) }
        is dev.jdx.core.model.ClassTypeSignature ->
            // `Map$Entry<K, V>` is one signature segment, so the binary name is split afresh.
            runCatching {
                val nesting = (listOf(sig.simpleName) + sig.innerClasses.map { it.simpleName }).joinToString("$")
                typeNameFromBinaryName(if (sig.packageName.isEmpty()) nesting else "${sig.packageName}.$nesting")
            }.getOrNull()
        else -> null
    }

    /** Renders one sliced [SourceBody] as a [ServiceOutcome.Body], reading its file for context. */
    private fun bodyOutcome(
        body: dev.jdx.sources.SourceBody,
        sources: dev.jdx.sources.SourceRoot,
        label: String,
        binary: String,
        canonicalRef: String,
        warnings: List<Warning>,
        options: BodyOptions,
        rawRef: String,
        signature: String? = null,
        doc: List<String>? = null,
        release: Int? = null,
    ): ServiceOutcome {
        val fileLines = try {
            sources.openSource(body.file).use {
                it.readBytes().toString(Charsets.UTF_8).split('\n')
                    .map { line -> line.removeSuffix("\r") }
            }
        } catch (e: Exception) {
            return failure(5, rawRef, "source read error: cannot read ${body.file}: ${e.message}")
        }
        return ServiceOutcome.Body(
            buildBodyBlock(
                canonicalRef = canonicalRef,
                declaringType = binary,
                file = body.file,
                fileLines = fileLines,
                startLine = body.startLine,
                endLine = body.endLine,
                provenance = listOf(
                    Provenance(
                        artifact = label,
                        origin = body.origin,
                        file = body.file,
                        lineRange = body.startLine..body.endLine,
                        release = release,
                    ),
                ),
                warnings = warnings.sortedBy { it.code },
                contextLines = options.contextLines,
                lineNumbers = options.lineNumbers,
                maxLines = options.maxLines,
                signature = signature,
                doc = doc,
            ),
        )
    }

    /** Bytecode members matching [ref] by name, arity and source-simple-name narrowing. */
    private fun matchBytecodeMembers(
        target: ClassInfo,
        ref: MemberSymbolRef,
        // `--view jvm` (T-037): JVM-exact matching only — no property alias,
        // no Kotlin declaration-name aliases (true `javap` parity).
        jvmView: Boolean = false,
        // Scala and Groovy (issue #30): report a `val`/`var` as the property it is instead of
        // the accessor or field. Only `signature` wants that; every other command
        // needs the member that exists in the class file.
        foldAccessors: Boolean = false,
        // Given, a match that fits only by ignoring array dimensions gives way to an
        // inherited member that fits exactly: [target] then declares no such member.
        workspace: Workspace? = null,
    ): List<BytecodeMember> {
        if (ref.name == "<clinit>") return emptyList()
        val scalaView = target.isScala && !jvmView
        val wanted = writtenParameters(ref).let { if (scalaView) it?.map(::erasedScalaType) else it }
        if (ref.name == "<init>") {
            val ctors = target.methods.filter { it.name == "<init>" }
            if (wanted == null) return ctors.map { BytecodeMember.Method(it) }
            return preferSameArrays(ctors.filter { it.descriptor.parameters.size == wanted.size && paramsMatch(it, wanted) }, wanted)
                .map { BytecodeMember.Method(it) }
        }
        // T-078 property alias: a bare `Owner#name` naming a folded Kotlin property
        // resolves to the property view (JVM exact first — accessors still match
        // below when the query spells `getX`; property alias second).
        // A Groovy property folds for `signature` only: `body` wants the field behind it,
        // which is what both the reconstruction and `javap` can show.
        val foldsProperty = !scalaView && (!target.isGroovy || foldAccessors)
        if (!jvmView && foldsProperty && wanted == null && ref.returnType == null && ref.name in target.kotlinProperties) {
            val view = target.kotlinProperties.getValue(ref.name)
            return listOf(BytecodeMember.Property(view))
        }
        // Kotlin aliases (T-077): a query may spell the Kotlin declaration name
        // (`originalName`) or the JVM name (`renamedForJvm`) — the match always
        // returns the JVM-truthful member; only selection is alias-aware.
        val views = if (jvmView) emptyMap() else target.kotlinMethodViews
        val methods = target.methods.filter { it.name != "<clinit>" && methodNameMatches(it, ref.name, views) }
        val fields = if (wanted == null && ref.returnType == null) {
            target.fields.filter { it.name == ref.name && !(scalaView && it.name in target.kotlinHiddenFields) }
                .map { BytecodeMember.Field(it) }
        } else if (wanted == null) {
            // A return-qualified ref names a method, never a field.
            emptyList()
        } else {
            emptyList()
        }
        val methodCandidates = if (wanted == null) {
            methods.map { BytecodeMember.Method(it) }
        } else {
            preferSameArrays(methods.filter { methodMatchesParams(it, wanted, views) }, wanted)
                .also { if (workspace != null && inheritsCloserMatch(it, target, ref, workspace)) return emptyList() }
                .map { BytecodeMember.Method(it) }
        }
        val all = methodCandidates.map { if (scalaView && foldAccessors) foldScalaAccessor(target, it) else it } + fields
        val returnType = ref.returnType
        if (wanted != null && returnType != null && all.size > 1) {
            val wantKey = bodyTypeKey(returnType)
            val kept = all.filter {
                it !is BytecodeMember.Method || bodyTypeKey(it.info.descriptor.returnType) == wantKey ||
                    it.info.genericSignature?.let { sig -> signatureTypeKey(sig.returnType) == wantKey } == true
            }
            if (kept.isNotEmpty()) return kept
        }
        return all
    }

    /** The property behind a Scala accessor method, or [match] itself when it is not one. */
    private fun foldScalaAccessor(target: ClassInfo, match: BytecodeMember.Method): BytecodeMember {
        val view = target.kotlinProperties[match.info.name] ?: return match
        return if (match.info.descriptor.parameters.isEmpty()) BytecodeMember.Property(view) else match
    }

    /**
     * Lets a parameter be spelled the way the Scala view prints it: `put(Int)` finds
     * `put(int)`. Everything with a class of its own already matches by name.
     */
    private fun erasedScalaType(type: TypeName): TypeName {
        val name = (type as? TypeName.ClassType)?.takeIf { it.packageName.isEmpty() || it.packageName == "scala" }
            ?: return if (type is TypeName.ArrayType) arrayTypeName(erasedScalaType(type.elementType), type.dimensions) else type
        SCALA_PRIMITIVES[name.simpleName]?.let { return TypeName.PrimitiveType(it) }
        if (name.simpleName in SCALA_TOP_TYPES) return TypeName.ClassType("java.lang", listOf("Object"))
        // `scala.Predef.String` and `scala.List` are aliases with no class of their own.
        val target = ScalaWellKnown.dealias(name.fqn)
        return if (target == name.fqn) type else typeNameFromBinaryName(target)
    }

    private val SCALA_TOP_TYPES = setOf("Any", "AnyRef", "AnyVal", "Matchable")

    private val SCALA_PRIMITIVES = JvmPrimitive.entries.filter { it != JvmPrimitive.VOID }
        .associateBy { primitive -> primitive.keyword.replaceFirstChar(Char::uppercaseChar) }

    private sealed interface BytecodeMember {
        data class Method(val info: MethodInfo) : BytecodeMember
        data class Field(val info: FieldInfo) : BytecodeMember
        data class Property(val view: dev.jdx.core.model.KotlinPropertyView) : BytecodeMember
    }

    /**
     * A Kotlin view of one JVM method for display and alias matching (T-077):
     * the declaring class's `@Metadata` entry for [method], or `null` for
     * Java and unmapped Kotlin members (the JVM projection). `--view jvm`
     * (T-037) always reads `null`.
     */
    private fun kotlinViewOf(
        target: ClassInfo,
        method: MethodInfo,
        jvmView: Boolean = false,
    ): KotlinMethodView? =
        if (jvmView) {
            null
        } else {
            target.kotlinMethodViews[kotlinViewKey(method.name, method.descriptor.descriptor)]
        }

    /** JVM-name or Kotlin-alias name match (T-077); `<clinit>` never matches. */
    private fun methodNameMatches(
        method: MethodInfo,
        wanted: String,
        views: Map<String, KotlinMethodView>,
    ): Boolean {
        if (method.name == wanted) return true
        return views[kotlinViewKey(method.name, method.descriptor.descriptor)]?.displayName == wanted
    }

    /**
     * JVM-arity match, or Kotlin-arity match for a `suspend` method queried
     * without its hidden `Continuation` (T-077): the JVM tail strips to
     * exactly the wanted list.
     */
    private fun methodMatchesParams(
        method: MethodInfo,
        wanted: List<TypeName>,
        views: Map<String, KotlinMethodView>,
    ): Boolean {
        if (matchParameters(method.descriptor.parameters, method.genericSignature?.parameters, wanted)) return true
        val view = views[kotlinViewKey(method.name, method.descriptor.descriptor)]
        if (view?.stripAppliesTo(method.descriptor.parameters) != true) return false
        return matchParameters(
            method.descriptor.parameters.dropLast(1),
            method.genericSignature?.parameters,
            wanted,
        )
    }

    /**
     * [matchParameters] ignores array dimensions, so `join(String)` finds `join(String...)`.
     * When some overload has exactly the written dimensions that one is meant, and the rest
     * only matched through that leniency: `put(int)` is not also `put(int[])` (issue #353).
     */
    private fun preferSameArrays(matches: List<MethodInfo>, wanted: List<TypeName>): List<MethodInfo> =
        matches.filter { hasSameArrays(it, wanted) }.ifEmpty { matches }

    private fun hasSameArrays(method: MethodInfo, wanted: List<TypeName>): Boolean =
        method.descriptor.parameters.zip(wanted).all { (have, want) -> arrayDims(have) == arrayDims(want) }

    /**
     * Whether [declared] matches [ref] only by ignoring array dimensions while [target]
     * inherits a member with exactly the written ones: `Sub#put(int)` is the inherited
     * `put(int)`, not the `put(int[])` that `Sub` declares.
     */
    private fun inheritsCloserMatch(
        declared: List<MethodInfo>,
        target: ClassInfo,
        ref: MemberSymbolRef,
        workspace: Workspace,
    ): Boolean {
        val wanted = writtenParameters(ref) ?: return false
        if (declared.isEmpty() || declared.any { hasSameArrays(it, wanted) }) return false
        return findInheritedMember(target, ref, workspace)?.second.orEmpty()
            .any { it is BytecodeMember.Method && hasSameArrays(it.info, wanted) }
    }

    private fun arrayDims(type: TypeName): Int = (type as? TypeName.ArrayType)?.dimensions ?: 0

    private fun paramsMatch(method: MethodInfo, wanted: List<TypeName>): Boolean =
        matchParameters(method.descriptor.parameters, method.genericSignature?.parameters, wanted)

    private fun matchParameters(
        have: List<TypeName>,
        generic: List<dev.jdx.core.model.TypeSignature>?,
        wanted: List<TypeName>,
    ): Boolean {
        if (have.size != wanted.size) return false
        return have.zip(wanted).withIndex().all { (index, pair) ->
            val (haveOne, want) = pair
            if (namesType(want, haveOne)) true
            // Generic methods erase type variables (`U identity(U)` is `(Object)Object`
            // in the descriptor): the generic signature still names `U` (D-009 —
            // bytecode stays the authority, both spellings are its own words).
            else generic != null && index < generic.size && !isQualified(want) &&
                signatureTypeKey(generic[index]) == bodyTypeKey(want)
        }
    }

    /**
     * Whether the ref's [want] names [have], array dimensions aside: a simple name names any
     * type called that, a qualified one only that type (`java.util.Date` is not
     * `java.sql.Date`), and `Map.Entry` is qualified as far as it goes. A Kotlin built-in
     * means its JVM type: `kotlin.collections.List` is `java.util.List`, not `java.awt.List`.
     */
    private fun namesType(want: TypeName, have: TypeName): Boolean {
        val wanted = elementOf(want)
        val actual = elementOf(have)
        val builtIn = KotlinMembers.jvmParameterTypes(wanted.fqn)
        if (builtIn.isNotEmpty()) return actual in builtIn
        if (wanted !is TypeName.ClassType || actual !is TypeName.ClassType) return wanted == actual
        return actual.fqn == wanted.fqn || actual.fqn.endsWith("." + wanted.fqn)
    }

    /** [ref]'s parameter types with `kotlin.IntArray` written as the `int[]` it is. */
    private fun writtenParameters(ref: MemberSymbolRef): List<TypeName>? = ref.parameterTypes?.map { type ->
        val array = KotlinMembers.jvmParameterTypes(elementOf(type).fqn).singleOrNull() as? TypeName.ArrayType
        when {
            array == null -> type
            type is TypeName.ArrayType -> arrayTypeName(array, type.dimensions)
            else -> array
        }
    }

    private fun elementOf(type: TypeName): TypeName = (type as? TypeName.ArrayType)?.elementType ?: type

    private fun isQualified(type: TypeName): Boolean = '.' in elementOf(type).fqn

    /**
     * Bare simple name of a generic-signature type, mirroring [bodyTypeKey]:
     * type variables keep their name, arrays collapse to their element.
     */
    private fun signatureTypeKey(sig: dev.jdx.core.model.TypeSignature): String = when (sig) {
        is dev.jdx.core.model.TypeVariableSignature -> sig.name
        is dev.jdx.core.model.BaseTypeSignature -> sig.primitive.keyword
        is dev.jdx.core.model.ArrayTypeSignature -> signatureTypeKey(sig.elementType)
        is dev.jdx.core.model.ClassTypeSignature -> sig.simpleName
        else -> "void"
    }

    /**
     * Compares one side of a bytecode-vs-ref type comparison by bare simple name,
     * mirroring the T-021 source key: `java.lang.Object` and `Object` share a key,
     * and varargs/arrays collapse to their element (`String...` matches `String[]`).
     */
    private fun bodyTypeKey(type: TypeName): String = when (type) {
        is TypeName.ArrayType -> bodyTypeKey(type.elementType)
        is TypeName.PrimitiveType -> type.simpleName
        is TypeName.ClassType -> type.simpleName
    }

    /**
     * Canonical refs for bytecode matches: `:return` is suffixed only when sibling
     * rows share name and erased parameters (bridge/covariant overloads,
     * PROPOSAL.md §6) — the same rule [buildMemberListing] uses. Sorted, so
     * ambiguity candidate lists are stable.
     */
    private fun canonicalMemberRefs(
        target: ClassInfo,
        matches: List<BytecodeMember>,
        jvmView: Boolean = false,
    ): List<String> =
        orderedMemberRefs(target, matches, jvmView).sorted()

    /**
     * The same refs in declaration order, for pairing against [matches] with
     * [zip]: the sorted form above must never be zipped against the
     * declaration-ordered match list — the orders differ for bridge/field
     * siblings and the refs would land on the wrong rows.
     */
    private fun orderedMemberRefs(
        target: ClassInfo,
        matches: List<BytecodeMember>,
        jvmView: Boolean = false,
    ): List<String> {
        val methods = matches.filterIsInstance<BytecodeMember.Method>()
        val siblingCounts = methods.groupingBy {
            it.info.name to it.info.descriptor.parameters.joinToString("") { parameter -> parameter.descriptor }
        }.eachCount()
        return matches.map { match ->
            when (match) {
                is BytecodeMember.Method -> {
                    // Sibling detection stays JVM-keyed (stable under renames);
                    // the ref itself spells the Kotlin view (T-077).
                    val key = match.info.name to
                        match.info.descriptor.parameters.joinToString("") { parameter -> parameter.descriptor }
                    methodRefString(
                        declaring = target.name,
                        member = match.info,
                        view = kotlinViewOf(target, match.info, jvmView),
                        disambiguateReturn = (siblingCounts[key] ?: 0) > 1 && match.info.name != "<init>",
                    )
                }
                is BytecodeMember.Field ->
                    SymbolRefPrinter.print(MemberSymbolRef(target.name, match.info.name))
                // T-078 properties spell `Owner#name` (no params — properties never overload).
                is BytecodeMember.Property ->
                    SymbolRefPrinter.print(match.view.ref(target.name))
            }
        }
    }

    /** Did-you-mean refs for a missed member: name-near members of the same type. */
    private fun suggestSimilarMember(
        target: ClassInfo,
        missed: String,
        cap: Int = 5,
        // `--view jvm` (T-037): JVM names only — no Kotlin aliases, no properties.
        jvmView: Boolean = false,
    ): List<String> {
        // Kotlin declaration names join the pool (T-077): a mistyped
        // `originalName` should suggest the Kotlin spelling, not the JVM one.
        // T-078 property names join too.
        val names = (target.methods.map { it.name } +
            (if (jvmView) emptyList() else target.methods.mapNotNull { kotlinViewOf(target, it)?.displayName }) +
            target.fields.map { it.name } +
            (if (jvmView) emptyList() else target.kotlinProperties.keys.toList()))
            .filter { it != "<clinit>" }.distinct()
        val near = names.filter { levenshtein(it, missed) <= 2 }.sorted()
            .ifEmpty { return emptyList() }
        val refs = mutableListOf<String>()
        for (name in near) {
            for (method in target.methods.filter { it.name == name }) {
                refs.add(
                    SymbolRefPrinter.print(
                        MemberSymbolRef(
                            declaringType = target.name,
                            name = method.name,
                            parameterTypes = method.descriptor.parameters,
                        ),
                    ),
                )
            }
            // Alias hits spell the Kotlin ref (T-077): the JVM loop above
            // found nothing under a Kotlin name, so emit the view spelling.
            if (!jvmView) {
                for (method in target.methods.filter {
                    it.name != name && kotlinViewOf(target, it)?.displayName == name
                }) {
                    refs.add(methodRefString(target.name, method, kotlinViewOf(target, method), false))
                }
            }
            for (field in target.fields.filter { it.name == name }) {
                refs.add(SymbolRefPrinter.print(MemberSymbolRef(target.name, field.name)))
            }
            // T-078 property hits spell `Owner#name`.
            // A Scala property is its accessor method, which the loop above has already named.
            if (!jvmView && !target.isScala && name in target.kotlinProperties) {
                refs.add(SymbolRefPrinter.print(MemberSymbolRef(target.name, name)))
            }
            if (refs.size >= cap) break
        }
        return refs.take(cap)
    }

    // -- paths ------------------------------------------------------------------

    private fun entryToBinary(entry: String): String =
        entry.removeSuffix(".class").replace('/', '.')

    private fun entryForBinary(binary: String): String =
        binary.replace('.', '/') + ".class"
}

package dev.jdx.core.model

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test

/**
 * Annotation value-predicate helpers (issue #26): `--where key=value` parsing,
 * rendered-use spelling, quote-tolerant value matching, structured
 * [AnnotationValue] AST walks, and annotation-default merging.
 */
class AnnotationMatchTest {

    private fun deprecated(vararg pairs: Pair<String, String>): AnnotationInfo =
        AnnotationInfo(typeNameFromBinaryName("java.lang.Deprecated"), pairs.toMap())

    @Test
    fun `parse requires key equals value`() {
        parseAnnotationWhere("forRemoval=true").getOrThrow() shouldBe
            AnnotationWhere("forRemoval", "true")
        parseAnnotationWhere("since=\"99\"").getOrThrow() shouldBe
            AnnotationWhere("since", "\"99\"")
        parseAnnotationWhere("noEquals").isFailure shouldBe true
        parseAnnotationWhere("=true").isFailure shouldBe true
        parseAnnotationWhere("noEquals").exceptionOrNull()!!.message shouldContain "key=value"
    }

    @Test
    fun `renderUse sorts element names`() {
        deprecated("since" to "\"99\"", "forRemoval" to "true").renderUse() shouldBe
            "@java.lang.Deprecated(forRemoval=true, since=\"99\")"
        deprecated().renderUse() shouldBe "@java.lang.Deprecated"
    }

    @Test
    fun `matchesWhere is AND over clauses and quote-tolerant`() {
        val annot = deprecated("forRemoval" to "true", "since" to "\"99\"")
        annot.matchesWhere(emptyList()) shouldBe true
        annot.matchesWhere(listOf(AnnotationWhere("forRemoval", "true"))) shouldBe true
        annot.matchesWhere(listOf(AnnotationWhere("since", "99"))) shouldBe true
        annot.matchesWhere(listOf(AnnotationWhere("since", "\"99\""))) shouldBe true
        annot.matchesWhere(
            listOf(
                AnnotationWhere("forRemoval", "true"),
                AnnotationWhere("since", "99"),
            ),
        ) shouldBe true
        annot.matchesWhere(listOf(AnnotationWhere("forRemoval", "false"))) shouldBe false
        annot.matchesWhere(listOf(AnnotationWhere("missing", "x"))) shouldBe false
        annot.matchesWhere(
            listOf(
                AnnotationWhere("forRemoval", "true"),
                AnnotationWhere("since", "1"),
            ),
        ) shouldBe false
    }

    @Test
    fun `enum constants match by simple name or Type dot CONSTANT`() {
        // Issue #211: bytecode stores the fully qualified constant.
        val stored = "net.neoforged.bus.api.EventPriority.HIGHEST"
        annotationValueMatches(stored, "HIGHEST") shouldBe true
        annotationValueMatches(stored, "EventPriority.HIGHEST") shouldBe true
        annotationValueMatches(stored, stored) shouldBe true
        annotationValueMatches(stored, "LOWEST") shouldBe false
        annotationValueMatches(stored, "EST") shouldBe false
        annotationValueMatches(stored, "Priority.HIGHEST") shouldBe false
        annotationValueMatches(stored, "other.EventPriority.HIGHEST") shouldBe false
        // Nested enum types render with `$`; either separator works.
        annotationValueMatches("a.Bus\$Prio.HIGH", "Prio.HIGH") shouldBe true
        annotationValueMatches("a.Bus\$Prio.HIGH", "Bus.Prio.HIGH") shouldBe true
        annotationValueMatches("a.Bus.Prio.HIGH", "Bus\$Prio.HIGH") shouldBe true
        // Arrays of constants reuse the scalar rule per element.
        annotationValueMatches("{a.E.X, a.E.Y}", "{Y, X}") shouldBe true
        // Not enum-shaped: strings, class literals, numbers, booleans.
        annotationValueMatches("\"a.b.HIGHEST\"", "HIGHEST") shouldBe false
        annotationValueMatches("java.lang.String.class", "class") shouldBe false
        annotationValueMatches("java.lang.String.class", "String.class") shouldBe false
        annotationValueMatches("1.5", "5") shouldBe false
        annotationValueMatches("true", "true") shouldBe true
    }

    @Test
    fun `matchesWhere fills omitted elements from annotation defaults`() {
        // Issue #26: bare @Deprecated omits forRemoval; default false matches.
        val bare = deprecated()
        bare.matchesWhere(listOf(AnnotationWhere("forRemoval", "false"))) shouldBe false
        bare.matchesWhere(
            listOf(AnnotationWhere("forRemoval", "false")),
            defaults = mapOf("forRemoval" to "false", "since" to "\"\""),
        ) shouldBe true
        bare.matchesWhere(
            listOf(AnnotationWhere("forRemoval", "true")),
            defaults = mapOf("forRemoval" to "false"),
        ) shouldBe false
        // Explicit values still win over defaults.
        deprecated("forRemoval" to "true").matchesWhere(
            listOf(AnnotationWhere("forRemoval", "false")),
            defaults = mapOf("forRemoval" to "false"),
        ) shouldBe false
        // renderUse never invents defaults into the printed use.
        bare.renderUse() shouldBe "@java.lang.Deprecated"
    }

    @Test
    fun `structured elements match nested paths and arrays without string peel`() {
        // Issue #26 AnnotationValue AST: Nested / Arr walk directly.
        val annot = annotationInfo(
            typeNameFromBinaryName("com.example.Outer"),
            mapOf(
                "nested" to AnnotationValue.Nested(
                    typeNameFromBinaryName("com.example.Inner"),
                    mapOf(
                        "k" to AnnotationValue.Scalar("1"),
                        "since" to AnnotationValue.Scalar("\"99\""),
                    ),
                ),
                "tags" to AnnotationValue.Arr(
                    listOf(
                        AnnotationValue.Scalar("\"a\""),
                        AnnotationValue.Scalar("\"b\""),
                    ),
                ),
            ),
        )
        annot.matchesWhere(listOf(AnnotationWhere("nested.k", "1"))) shouldBe true
        annot.matchesWhere(listOf(AnnotationWhere("nested.since", "99"))) shouldBe true
        annot.matchesWhere(listOf(AnnotationWhere("tags", "{b, a}"))) shouldBe true
        annot.matchesWhere(listOf(AnnotationWhere("nested.k", "2"))) shouldBe false
        // Omitted AST key uses top-level defaults only.
        annot.matchesWhere(
            listOf(AnnotationWhere("level", "0")),
            defaults = mapOf("level" to "0"),
        ) shouldBe true
        annot.renderUse() shouldBe
            "@com.example.Outer(nested=@com.example.Inner(k=1, since=\"99\"), tags={\"a\", \"b\"})"
    }

    @Test
    fun `annotationElementDefaults reads AnnotationDefault methods`() {
        fun method(name: String, descriptor: String, default: String? = null): MethodInfo =
            MethodInfo(
                name = name,
                descriptor = JvmDescriptor.parse(descriptor) as JvmDescriptor.Method,
                access = Access.NONE,
                annotationDefault = default,
            )
        val type = typeNameFromBinaryName("u.Mark") as TypeName.ClassType
        val info = ClassInfo(
            name = type,
            kind = TypeKind.ANNOTATION,
            methods = listOf(
                method("level", "()I", "0"),
                method("name", "()Ljava/lang/String;", "\"\""),
                method("required", "()I"),
            ),
        )
        info.annotationElementDefaults() shouldBe mapOf("level" to "0", "name" to "\"\"")
        ClassInfo(
            name = typeNameFromBinaryName("u.NotAnnot") as TypeName.ClassType,
            kind = TypeKind.CLASS,
            methods = listOf(method("level", "()I", "0")),
        ).annotationElementDefaults() shouldBe emptyMap()
    }

    @Test
    fun `matchesWhere walks dotted nested paths`() {
        // Issue #26 richer modelling: --where nested.k=1 peels @Inner(…).
        val annot = AnnotationInfo(
            typeNameFromBinaryName("com.example.Outer"),
            mapOf(
                "nested" to "@com.example.Inner(k=1, since=\"99\")",
                "level" to "1",
            ),
        )
        annot.matchesWhere(listOf(AnnotationWhere("nested.k", "1"))) shouldBe true
        annot.matchesWhere(listOf(AnnotationWhere("nested.since", "99"))) shouldBe true
        annot.matchesWhere(listOf(AnnotationWhere("nested.since", "\"99\""))) shouldBe true
        annot.matchesWhere(
            listOf(
                AnnotationWhere("nested.k", "1"),
                AnnotationWhere("level", "1"),
            ),
        ) shouldBe true
        annot.matchesWhere(listOf(AnnotationWhere("nested.k", "2"))) shouldBe false
        annot.matchesWhere(listOf(AnnotationWhere("nested.missing", "1"))) shouldBe false
        annot.matchesWhere(listOf(AnnotationWhere("level.k", "1"))) shouldBe false
        annot.matchesWhere(listOf(AnnotationWhere("nested.", "1"))) shouldBe false
        // Full nested value still matches as an opaque string.
        annot.matchesWhere(
            listOf(AnnotationWhere("nested", "@com.example.Inner(k=1, since=\"99\")")),
        ) shouldBe true
    }

    @Test
    fun `matchesWhere walks multi-segment nested paths`() {
        val annot = AnnotationInfo(
            typeNameFromBinaryName("com.example.Outer"),
            mapOf("a" to "@com.example.Mid(b=@com.example.Inner(k=1))"),
        )
        annot.matchesWhere(listOf(AnnotationWhere("a.b.k", "1"))) shouldBe true
        annot.matchesWhere(listOf(AnnotationWhere("a.b.k", "2"))) shouldBe false
        annot.matchesWhere(listOf(AnnotationWhere("a.b", "@com.example.Inner(k=1)"))) shouldBe true
    }

    @Test
    fun `matchesWhere compares arrays as order-insensitive multisets`() {
        val annot = AnnotationInfo(
            typeNameFromBinaryName("com.example.Mark"),
            mapOf(
                "tags" to "{\"a\", \"b\"}",
                "nums" to "{1, 2, 2}",
            ),
        )
        annot.matchesWhere(listOf(AnnotationWhere("tags", "{\"a\", \"b\"}"))) shouldBe true
        annot.matchesWhere(listOf(AnnotationWhere("tags", "{\"b\", \"a\"}"))) shouldBe true
        // Quote tolerance on array elements.
        annot.matchesWhere(listOf(AnnotationWhere("tags", "{a, b}"))) shouldBe true
        annot.matchesWhere(listOf(AnnotationWhere("tags", "{b, a}"))) shouldBe true
        annot.matchesWhere(listOf(AnnotationWhere("tags", "{\"a\", \"c\"}"))) shouldBe false
        annot.matchesWhere(listOf(AnnotationWhere("tags", "{\"a\"}"))) shouldBe false
        // Multiset: duplicate elements matter.
        annot.matchesWhere(listOf(AnnotationWhere("nums", "{2, 1, 2}"))) shouldBe true
        annot.matchesWhere(listOf(AnnotationWhere("nums", "{1, 2}"))) shouldBe false
        annot.matchesWhere(listOf(AnnotationWhere("nums", "{1, 2, 2, 2}"))) shouldBe false
    }

    @Test
    fun `peelAnnotationUseQuery strips at-sign and element parens`() {
        // Issue #26 shortcut: @Fqn(k=v) is the natural spelling for
        // "every use of this annotation with these values".
        peelAnnotationUseQuery("@java.lang.Deprecated")!!.getOrThrow() shouldBe
            AnnotationUseQuery("java.lang.Deprecated")
        peelAnnotationUseQuery("@Deprecated(forRemoval=true)")!!.getOrThrow() shouldBe
            AnnotationUseQuery(
                "Deprecated",
                listOf(AnnotationWhere("forRemoval", "true")),
            )
        peelAnnotationUseQuery(
            "java.lang.Deprecated(forRemoval=true, since=\"99\")",
        )!!.getOrThrow() shouldBe
            AnnotationUseQuery(
                "java.lang.Deprecated",
                listOf(
                    AnnotationWhere("forRemoval", "true"),
                    AnnotationWhere("since", "\"99\""),
                ),
            )
        // Arrays / nested annotations keep commas inside braces / parens.
        peelAnnotationUseQuery("@Mark(value={a, b}, other=@Inner(x=1))")!!.getOrThrow() shouldBe
            AnnotationUseQuery(
                "Mark",
                listOf(
                    AnnotationWhere("value", "{a, b}"),
                    AnnotationWhere("other", "@Inner(x=1)"),
                ),
            )
    }

    @Test
    fun `peelAnnotationUseQuery leaves ordinary refs alone`() {
        peelAnnotationUseQuery("java.lang.Deprecated") shouldBe null
        peelAnnotationUseQuery("com.google.gson.Gson#toJson(Object)") shouldBe null
        peelAnnotationUseQuery("com.example.Foo(Object)") shouldBe null
        peelAnnotationUseQuery("com.example.Foo(...)") shouldBe null
    }

    @Test
    fun `peelAnnotationUseQuery rejects malformed element lists`() {
        val bare = peelAnnotationUseQuery("@Deprecated(forRemoval)")!!
        bare.isFailure shouldBe true
        bare.exceptionOrNull()!!.message shouldContain "key=value"
        val unclosed = peelAnnotationUseQuery("@Deprecated(forRemoval=true")!!
        unclosed.isFailure shouldBe true
        unclosed.exceptionOrNull()!!.message shouldContain "closing ')'"
    }

    @Test
    fun `recipes expand bare aliases for annotated`() {
        // Issue #26 dedicated command: short aliases → well-known types.
        lookupAnnotationRecipe("deprecated") shouldBe
            AnnotationUseQuery("java.lang.Deprecated")
        lookupAnnotationRecipe("@forRemoval") shouldBe
            AnnotationUseQuery(
                "java.lang.Deprecated",
                listOf(AnnotationWhere("forRemoval", "true")),
            )
        lookupAnnotationRecipe("TEST") shouldBe
            AnnotationUseQuery("org.junit.jupiter.api.Test")
        lookupAnnotationRecipe("junit5") shouldBe
            AnnotationUseQuery("org.junit.jupiter.api.Test")
        lookupAnnotationRecipe("junit4") shouldBe
            AnnotationUseQuery("org.junit.Test")
        lookupAnnotationRecipe("bean") shouldBe
            AnnotationUseQuery("org.springframework.context.annotation.Bean")
        // FQNs / use-spelling / member refs are never recipes.
        lookupAnnotationRecipe("java.lang.Deprecated") shouldBe null
        lookupAnnotationRecipe("Deprecated(forRemoval=true)") shouldBe null
        lookupAnnotationRecipe("Gson#toJson") shouldBe null
    }

    @Test
    fun `resolveAnnotatedQuery prefers recipes then leaves peelables alone`() {
        resolveAnnotatedQuery("forRemoval") shouldBe AnnotatedQuery(
            query = "java.lang.Deprecated",
            recipeWhere = listOf(AnnotationWhere("forRemoval", "true")),
            recipe = "forRemoval",
        )
        resolveAnnotatedQuery("@deprecated") shouldBe AnnotatedQuery(
            query = "java.lang.Deprecated",
            recipe = "deprecated",
        )
        // Annotation-use spelling stays for usages --kind annotation to peel.
        resolveAnnotatedQuery("Deprecated(forRemoval=true)") shouldBe
            AnnotatedQuery("Deprecated(forRemoval=true)")
        resolveAnnotatedQuery("java.lang.Deprecated") shouldBe
            AnnotatedQuery("java.lang.Deprecated")
    }

    @Test
    fun `recipe names list is the public help vocabulary`() {
        ANNOTATION_RECIPE_NAMES shouldBe listOf(
            "deprecated", "forRemoval", "test", "junit5", "junit4", "bean",
        )
        for (name in ANNOTATION_RECIPE_NAMES) {
            (lookupAnnotationRecipe(name) != null) shouldBe true
        }
    }
}

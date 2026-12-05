package dev.jdx.index.service

import dev.jdx.index.artifact.ArtifactTestJars
import dev.jdx.index.asm.buildClass
import java.nio.file.Path
import org.objectweb.asm.Opcodes

/**
 * Lined usages corpus (issue #8 / #10): same shape as [buildUsagesCaseJar] but
 * with `SourceFile` + `LineNumberTable` so `usages` can assert `file:line` on
 * bytecode rows. The sibling `usages-lined-sources.jar` holds `lined/App.java`
 * with the greet call on line 5 — matching the [LineNumberTable] — so
 * `--context N` can assert an inline snippet. Kept separate so the unlined
 * case jar's hit counts stay stable for the rest of [UsagesServiceTest].
 */
internal fun buildLinedUsagesJar(dir: Path): Path {
    val jar = ArtifactTestJars.craftJar(
        dir.resolve("usages-lined.jar"),
        mapOf(
            "lined/Lib.class" to buildClass(
                "lined/Lib",
                access = Opcodes.ACC_PUBLIC or Opcodes.ACC_ABSTRACT or Opcodes.ACC_SUPER,
            ) {
                method(
                    Opcodes.ACC_PUBLIC or Opcodes.ACC_ABSTRACT,
                    "greet",
                    "(Ljava/lang/String;)Ljava/lang/String;",
                    null,
                    null,
                )
            },
            "lined/App.class" to buildClass("lined/App") {
                source("App.java")
                method(Opcodes.ACC_PUBLIC, "run", "()V", null, null) {
                    // Line 5 matches `lib.greet("hi");` in the sibling sources jar.
                    line(5)
                    invoke(
                        Opcodes.INVOKEVIRTUAL,
                        "lined/Lib",
                        "greet",
                        "(Ljava/lang/String;)Ljava/lang/String;",
                    )
                }
            },
        ),
    )
    ArtifactTestJars.craftJar(
        dir.resolve("usages-lined-sources.jar"),
        mapOf(
            "lined/App.java" to
                """
                package lined;
                public class App {
                    public void run() {
                        Lib lib = null;
                        lib.greet("hi");
                    }
                }
                """.trimIndent().toByteArray(Charsets.UTF_8),
        ),
    )
    return jar
}

/**
 * Crafted usages corpus (T-030, tier 2): ASM-built classes with fully
 * controlled reference edges — every call, field access and type mention is
 * placed by hand, so the expected hit sets are exact, not sampled.
 *
 * - `u.Lib` declares two `greet` overloads (`(String)` and `(String,int)`,
 *   abstract so they carry no edges of their own) plus an `int count` field.
 * - `u.App#run()` calls `greet(String)`, reads and writes `count`, and
 *   mentions the type twice (`NEW` + `CHECKCAST` — deduped to one `ref` edge).
 * - `u.Other#work()` calls the `(String,int)` overload only.
 * - `v.Lib` is an empty namesake: short `Lib` queries are ambiguous (exit 2).
 * - T-075 enrichment: `u.Widget` (concrete, empty) is constructed once by
 *   `u.Factory#create()` (`NEW` + `<init>` call → `--kind new`); `u.Boom`
 *   (exception) is declared in `u.App#risky()`'s `throws` (`--kind throw`);
 *   `u.Mark` (annotation with `int level()` default 0) annotates the
 *   `u.Factory` class (`level=1`), the `u.Other#work()` method (`level=2`),
 *   and `u.Boom` with a bare `@Mark` (no elements) — so `--where level=0`
 *   (issue #26 annotation-default merging) matches Boom via the default while
 *   `--where level=1` still isolates Factory.
 * - Nested / array predicates (issue #26 richer modelling): `u.Nest` has
 *   `inner()` → `u.Mark` and `tags()` → `String[]`; `u.Widget` carries
 *   `@Nest(inner=@Mark(level=1), tags={"a","b"})` so `--where inner.level=1`
 *   and order-insensitive `--where tags={b, a}` can be asserted. Structured
 *   [dev.jdx.core.model.AnnotationValue] AST is filled by AsmClassReader.
 */
internal fun buildUsagesCaseJar(dir: Path): Path {
    val abstractMethod = Opcodes.ACC_PUBLIC or Opcodes.ACC_ABSTRACT
    return ArtifactTestJars.craftJar(
        dir.resolve("usages-case.jar"),
        mapOf(
            "u/Lib.class" to buildClass(
                "u/Lib",
                access = Opcodes.ACC_PUBLIC or Opcodes.ACC_ABSTRACT or Opcodes.ACC_SUPER,
            ) {
                field(Opcodes.ACC_PUBLIC, "count", "I", null, null)
                method(abstractMethod, "greet", "(Ljava/lang/String;)Ljava/lang/String;", null, null)
                method(abstractMethod, "greet", "(Ljava/lang/String;I)Ljava/lang/String;", null, null)
            },
            "u/App.class" to buildClass("u/App") {
                method(Opcodes.ACC_PUBLIC, "run", "()V", null, null) {
                    typeInsn(Opcodes.NEW, "u/Lib")
                    invoke(Opcodes.INVOKEVIRTUAL, "u/Lib", "greet", "(Ljava/lang/String;)Ljava/lang/String;")
                    fieldInsn(Opcodes.GETFIELD, "u/Lib", "count", "I")
                    fieldInsn(Opcodes.PUTFIELD, "u/Lib", "count", "I")
                    typeInsn(Opcodes.CHECKCAST, "u/Lib")
                }
                method(Opcodes.ACC_PUBLIC, "risky", "()V", null, arrayOf("u/Boom")) {
                    code(Opcodes.RETURN to null)
                }
            },
            "u/Other.class" to buildClass("u/Other") {
                method(Opcodes.ACC_PUBLIC, "work", "()V", null, null) {
                    annotation("Lu/Mark;", true).apply {
                        visit("level", 2)
                        visitEnd()
                    }
                    invoke(Opcodes.INVOKEVIRTUAL, "u/Lib", "greet", "(Ljava/lang/String;I)Ljava/lang/String;")
                }
            },
            "u/Widget.class" to buildClass("u/Widget") {
                // Nested + array values for issue #26 path / multiset matching.
                annotate("Lu/Nest;", true).apply {
                    val nested = visitAnnotation("inner", "Lu/Mark;")
                    nested.visit("level", 1)
                    nested.visitEnd()
                    val tags = visitArray("tags")
                    tags.visit(null, "a")
                    tags.visit(null, "b")
                    tags.visitEnd()
                    visitEnd()
                }
                method(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null) {
                    invoke(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V")
                    code(Opcodes.RETURN to null)
                }
            },
            "u/Factory.class" to buildClass("u/Factory") {
                annotate("Lu/Mark;", true).apply {
                    visit("level", 1)
                    visitEnd()
                }
                method(Opcodes.ACC_PUBLIC, "create", "()V", null, null) {
                    typeInsn(Opcodes.NEW, "u/Widget")
                    invoke(Opcodes.INVOKESPECIAL, "u/Widget", "<init>", "()V")
                }
            },
            "u/Boom.class" to buildClass("u/Boom", superName = "java/lang/Exception") {
                // Bare @Mark — level omitted; AnnotationDefault 0 fills
                // `--where level=0` (issue #26 default merging).
                annotate("Lu/Mark;", true).apply { visitEnd() }
            },
            "u/Mark.class" to buildClass(
                "u/Mark",
                access = Opcodes.ACC_PUBLIC or Opcodes.ACC_ABSTRACT or Opcodes.ACC_ANNOTATION or Opcodes.ACC_INTERFACE,
            ) {
                method(abstractMethod, "level", "()I", null, null) {
                    annotationDefault(0)
                }
            },
            "u/Nest.class" to buildClass(
                "u/Nest",
                access = Opcodes.ACC_PUBLIC or Opcodes.ACC_ABSTRACT or Opcodes.ACC_ANNOTATION or Opcodes.ACC_INTERFACE,
            ) {
                method(abstractMethod, "inner", "()Lu/Mark;", null, null)
                method(abstractMethod, "tags", "()[Ljava/lang/String;", null, null)
            },
            "v/Lib.class" to buildClass("v/Lib"),
        ),
    )
}

/**
 * Enum-valued annotation corpus (issue #211): `e.Sub` has a
 * `priority()` element typed by the nested enum `e.Bus$Priority`.
 * `e.Handlers#onHigh()` carries `@Sub(priority=HIGHEST)` and
 * `e.Handlers#onLow()` carries `@Sub(priority=LOWEST)`, stored in bytecode
 * as the fully qualified `e.Bus$Priority.HIGHEST` — so short spellings
 * (`HIGHEST`, `Priority.HIGHEST`, `Bus.Priority.HIGHEST`) can be asserted
 * against the stored form, and a filter that drops both uses can assert the
 * "found, but none matched" message.
 */
internal fun buildEnumWhereJar(dir: Path): Path {
    val abstractMethod = Opcodes.ACC_PUBLIC or Opcodes.ACC_ABSTRACT
    return ArtifactTestJars.craftJar(
        dir.resolve("enum-where.jar"),
        mapOf(
            "e/Sub.class" to buildClass(
                "e/Sub",
                access = Opcodes.ACC_PUBLIC or Opcodes.ACC_ABSTRACT or Opcodes.ACC_ANNOTATION or Opcodes.ACC_INTERFACE,
            ) {
                method(abstractMethod, "priority", "()Le/Bus\$Priority;", null, null)
            },
            "e/Bus\$Priority.class" to buildClass(
                "e/Bus\$Priority",
                access = Opcodes.ACC_PUBLIC or Opcodes.ACC_FINAL or Opcodes.ACC_SUPER or Opcodes.ACC_ENUM,
                superName = "java/lang/Enum",
            ),
            "e/Handlers.class" to buildClass("e/Handlers") {
                method(Opcodes.ACC_PUBLIC, "onHigh", "()V", null, null) {
                    annotation("Le/Sub;", true).apply {
                        visitEnum("priority", "Le/Bus\$Priority;", "HIGHEST")
                        visitEnd()
                    }
                    code(Opcodes.RETURN to null)
                }
                method(Opcodes.ACC_PUBLIC, "onLow", "()V", null, null) {
                    annotation("Le/Sub;", true).apply {
                        visitEnum("priority", "Le/Bus\$Priority;", "LOWEST")
                        visitEnd()
                    }
                    code(Opcodes.RETURN to null)
                }
            },
        ),
    )
}

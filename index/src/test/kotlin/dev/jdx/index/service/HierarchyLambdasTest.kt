package dev.jdx.index.service

import dev.jdx.index.artifact.ArtifactTestJars
import dev.jdx.index.asm.buildClass
import dev.jdx.index.refs.LambdaExtractor
import dev.jdx.index.service.JdxService.HierarchyOptions
import dev.jdx.index.service.JdxService.RootsSpec
import dev.jdx.index.service.JdxService.ServiceOutcome
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.nio.file.Path
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.Handle
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type

/**
 * Issue #178: `implementors` / `hierarchy --down` also report lambdas and
 * method references typed as the queried interface, in a separate marked
 * section — the named-subtype list does not change.
 */
@Tag("tier2")
class HierarchyLambdasTest {

    private val metafactory = Handle(
        Opcodes.H_INVOKESTATIC,
        "java/lang/invoke/LambdaMetafactory",
        "metafactory",
        "(Ljava/lang/invoke/MethodHandles\$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;" +
            "Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodHandle;Ljava/lang/invoke/MethodType;)" +
            "Ljava/lang/invoke/CallSite;",
        false,
    )

    private val voidType = Type.getMethodType("()V")

    private fun iface(name: String, extends: String? = null): ByteArray =
        buildClass(
            name,
            access = Opcodes.ACC_PUBLIC or Opcodes.ACC_INTERFACE or Opcodes.ACC_ABSTRACT,
            interfaces = extends?.let { arrayOf(it) },
        ) {
            if (extends == null) method(Opcodes.ACC_PUBLIC or Opcodes.ACC_ABSTRACT, "run", "()V", null, null)
        }

    /** A class whose [host] method creates a callback typed [ifaceInternal] from [impl]. */
    private fun capturing(
        name: String,
        host: String,
        ifaceInternal: String,
        impl: Handle,
        syntheticBody: String? = null,
    ): ByteArray = buildClass(name) {
        method(Opcodes.ACC_PUBLIC, host, "()V", null, null) {
            invokeDynamic("run", "()L$ifaceInternal;", metafactory, voidType, impl, voidType)
            code(Opcodes.POP to null, Opcodes.RETURN to null)
        }
        if (syntheticBody != null) {
            method(
                Opcodes.ACC_PRIVATE or Opcodes.ACC_STATIC or Opcodes.ACC_SYNTHETIC,
                syntheticBody,
                "()V",
                null,
                null,
            ) { code(Opcodes.RETURN to null) }
        }
    }

    private fun lambdaOf(owner: String, body: String) =
        Handle(Opcodes.H_INVOKESTATIC, owner, body, "()V", false)

    private fun corpus(dir: Path): RootsSpec {
        val entries = mapOf(
            "h/Callback.class" to iface("h/Callback"),
            "h/SubCallback.class" to iface("h/SubCallback", extends = "h/Callback"),
            "h/Impl.class" to buildClass("h/Impl", interfaces = arrayOf("h/Callback")) {
                method(Opcodes.ACC_PUBLIC, "run", "()V", null, null) { code(Opcodes.RETURN to null) }
            },
            "h/Hooks.class" to capturing(
                "h/Hooks", "setup", "h/Callback", lambdaOf("h/Hooks", "lambda\$setup\$0"), "lambda\$setup\$0",
            ),
            "h/Wiring.class" to capturing(
                "h/Wiring", "wire", "h/Callback", lambdaOf("h/Handlers", "onTick"),
            ),
            "h/Sub.class" to capturing(
                "h/Sub", "sub", "h/SubCallback", lambdaOf("h/Sub", "lambda\$sub\$0"), "lambda\$sub\$0",
            ),
            "h/Unrelated.class" to capturing(
                "h/Unrelated", "other", "java/lang/Runnable", lambdaOf("h/Unrelated", "lambda\$other\$0"),
                "lambda\$other\$0",
            ),
        )
        val jar = ArtifactTestJars.craftJar(dir.resolve("app.jar"), entries)
        return RootsSpec(jarSpecs = listOf(jar.toString()), includeJdk = false)
    }

    private fun listing(roots: RootsSpec, options: HierarchyOptions = HierarchyOptions(up = false)) =
        (JdxService.hierarchy("h.Callback", roots, options) as ServiceOutcome.Hierarchy).listing

    @Test
    fun `extractor tells a lambda body from a method reference`() {
        val lambda = LambdaExtractor.extract(
            capturing("h/Hooks", "setup", "h/Callback", lambdaOf("h/Hooks", "lambda\$setup\$0"), "lambda\$setup\$0"),
        )
        lambda.map { it.kind to it.interfaceBinary } shouldContainExactly
            listOf(LambdaExtractor.KIND_LAMBDA to "h.Callback")
        lambda.single().hostMember shouldBe "setup"
        val reference = LambdaExtractor.extract(
            capturing("h/Wiring", "wire", "h/Callback", lambdaOf("h/Handlers", "onTick")),
        )
        reference.single().kind shouldBe LambdaExtractor.KIND_METHOD_REFERENCE
        reference.single().implOwner shouldBe "h.Handlers"
        reference.single().implName shouldBe "onTick"
    }

    @Test
    fun `extractor ignores classes with no lambda bootstrap and hostile bytes`() {
        LambdaExtractor.extract(iface("h/Callback")) shouldBe emptyList()
        LambdaExtractor.mayContainLambdas(iface("h/Callback")) shouldBe false
        LambdaExtractor.extract(ByteArray(0)) shouldBe emptyList()
        LambdaExtractor.extract("java/lang/invoke/LambdaMetafactory but not a class".toByteArray()) shouldBe emptyList()
    }

    @Test
    fun `named subtypes stay exactly as before and lambdas are a separate marked list`(@TempDir dir: Path) {
        val result = listing(corpus(dir))
        result.subtypes.map { it.binary } shouldContainExactly listOf("h.Impl", "h.SubCallback")
        result.lambdas.map { Triple(it.binary, it.kind, it.asType) } shouldContainExactly listOf(
            Triple("h.Hooks", "lambda", null),
            Triple("h.Sub", "lambda", "h.SubCallback"),
            Triple("h.Wiring", "method-reference", null),
        )
        result.lambdaTotal shouldBe 3
    }

    @Test
    fun `text rows say lambda or method reference, name the host method and never look like a class row`(@TempDir dir: Path) {
        val text = (JdxService.hierarchy("h.Callback", corpus(dir), HierarchyOptions(up = false)) as ServiceOutcome.Hierarchy)
            .listing.renderText()
        text shouldContain "  subtypes in workspace (2)"
        text shouldContain "  lambdas and method references typed as this interface (3)"
        text shouldContain "    lambda in h.Hooks#setup()  app.jar"
        text shouldContain "    method reference h.Handlers#onTick() in h.Wiring#wire()  app.jar"
        text shouldContain "    lambda in h.Sub#sub()  app.jar (as h.SubCallback)"
        text shouldNotContain "class h.Hooks"
        text shouldNotContain "h.Unrelated"
    }

    @Test
    fun `json carries the lambda rows and the named list is unchanged`(@TempDir dir: Path) {
        val json = (JdxService.hierarchy("h.Callback", corpus(dir), HierarchyOptions(up = false)) as ServiceOutcome.Hierarchy)
            .listing.toJson("implementors")
        json shouldContain "\"subtypes\":[{\"type\":\"h.Impl\""
        json shouldContain "\"lambdas\":[{\"type\":\"h.Hooks\",\"artifact\":\"app.jar\",\"kind\":\"lambda\",\"host\":\"h.Hooks#setup()\"}"
        json shouldContain "\"kind\":\"method-reference\",\"host\":\"h.Wiring#wire()\",\"target\":\"h.Handlers#onTick()\""
        json shouldContain "\"as\":\"h.SubCallback\""
        json shouldContain "\"lambdaTotal\":3"
    }

    @Test
    fun `an interface with no lambda users prints and serialises exactly as before`(@TempDir dir: Path) {
        val jar = ArtifactTestJars.craftJar(
            dir.resolve("plain.jar"),
            mapOf(
                "h/Lonely.class" to iface("h/Lonely"),
                "h/LonelyImpl.class" to buildClass("h/LonelyImpl", interfaces = arrayOf("h/Lonely")),
            ),
        )
        val roots = RootsSpec(jarSpecs = listOf(jar.toString()), includeJdk = false)
        val result = (JdxService.hierarchy("h.Lonely", roots, HierarchyOptions(up = false)) as ServiceOutcome.Hierarchy).listing
        result.lambdas shouldBe emptyList()
        result.renderText() shouldNotContain "lambda"
        result.toJson("implementors") shouldNotContain "lambdas"
        result.renderText() shouldContain "    class h.LonelyImpl  plain.jar"
    }

    @Test
    fun `direct only keeps just lambdas typed as the interface itself`(@TempDir dir: Path) {
        val result = listing(corpus(dir), HierarchyOptions(up = false, directOnly = true))
        result.lambdas.map { it.binary } shouldContainExactly listOf("h.Hooks", "h.Wiring")
    }

    @Test
    fun `up only and class targets list no lambdas`(@TempDir dir: Path) {
        val roots = corpus(dir)
        listing(roots, HierarchyOptions(down = false)).lambdas shouldBe emptyList()
        val impl = (JdxService.hierarchy("h.Impl", roots, HierarchyOptions(up = false)) as ServiceOutcome.Hierarchy).listing
        impl.lambdas shouldBe emptyList()
        impl.renderText() shouldNotContain "lambdas and method references"
    }

    @Test
    fun `limit truncates the lambda rows and says so`(@TempDir dir: Path) {
        val result = listing(corpus(dir), HierarchyOptions(up = false, limit = 1))
        result.lambdas.size shouldBe 1
        result.lambdaTotal shouldBe 3
        result.renderText() shouldContain "1 of 3 lambdas and method references shown (--limit 3 to see more)"
    }

    @Test
    fun `artifact filters apply to lambda rows`(@TempDir dir: Path) {
        val roots = corpus(dir)
        listing(roots, HierarchyOptions(up = false, exclude = "app.jar")).lambdas shouldBe emptyList()
        listing(roots, HierarchyOptions(up = false, inArtifact = "app.jar")).lambdas.size shouldBe 3
    }

    @Test
    fun `javac output is recognised - a lambda, a static and a bound method reference, a constructor reference`(@TempDir dir: Path) {
        val src = dir.resolve("src/p")
        java.nio.file.Files.createDirectories(src)
        java.nio.file.Files.writeString(
            src.resolve("Hook.java"),
            "package p; public interface Hook { void fire(String s); }",
        )
        java.nio.file.Files.writeString(
            src.resolve("Mod.java"),
            """
            package p;
            public class Mod {
                static void staticHandler(String s) {}
                void boundHandler(String s) {}
                public void init() {
                    Hook a = s -> System.out.println(s);
                    Hook b = Mod::staticHandler;
                    Hook c = this::boundHandler;
                    java.util.function.Supplier<StringBuilder> d = StringBuilder::new;
                }
            }
            """.trimIndent(),
        )
        val classes = dir.resolve("classes")
        java.nio.file.Files.createDirectories(classes)
        val compiler = javax.tools.ToolProvider.getSystemJavaCompiler()
        val rc = compiler.run(
            null, null, null,
            "-d", classes.toString(), src.resolve("Hook.java").toString(), src.resolve("Mod.java").toString(),
        )
        rc shouldBe 0
        val roots = RootsSpec(jarSpecs = listOf(classes.toString()), includeJdk = false)
        val result = (JdxService.hierarchy("p.Hook", roots, HierarchyOptions(up = false)) as ServiceOutcome.Hierarchy).listing
        result.subtypes shouldBe emptyList()
        result.lambdas.map { it.kind to (it.target ?: "-") } shouldContainExactly listOf(
            "lambda" to "-",
            "method-reference" to "p.Mod#boundHandler(java.lang.String)",
            "method-reference" to "p.Mod#staticHandler(java.lang.String)",
        )
        result.lambdas.map { it.host }.toSet() shouldBe setOf("p.Mod#init()")
        // The Supplier<StringBuilder> constructor reference is typed Supplier, not Hook: not listed.
        result.lambdas.size shouldBe 3
    }

    @Test
    fun `identical rows from one method collapse into one row with a count`(@TempDir dir: Path) {
        val src = dir.resolve("src/p")
        java.nio.file.Files.createDirectories(src)
        java.nio.file.Files.writeString(src.resolve("Hook.java"), "package p; public interface Hook { void fire(); }")
        java.nio.file.Files.writeString(
            src.resolve("Mod.java"),
            "package p; public class Mod { public void init() { Hook a = () -> {}; Hook b = () -> System.gc(); } }",
        )
        val classes = dir.resolve("classes")
        java.nio.file.Files.createDirectories(classes)
        javax.tools.ToolProvider.getSystemJavaCompiler().run(
            null, null, null,
            "-d", classes.toString(), src.resolve("Hook.java").toString(), src.resolve("Mod.java").toString(),
        ) shouldBe 0
        val roots = RootsSpec(jarSpecs = listOf(classes.toString()), includeJdk = false)
        val result = (JdxService.hierarchy("p.Hook", roots, HierarchyOptions(up = false)) as ServiceOutcome.Hierarchy).listing
        result.lambdas.size shouldBe 1
        result.lambdas.single().count shouldBe 2
        result.renderText() shouldContain "    lambda in p.Mod#init()  classes x2"
        result.toJson("implementors") shouldContain "\"host\":\"p.Mod#init()\",\"count\":2"
    }
}

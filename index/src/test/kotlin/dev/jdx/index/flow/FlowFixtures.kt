package dev.jdx.index.flow

import java.nio.file.Files
import java.nio.file.Path

/**
 * javac-compiled fixture for `jdx flow` (issue #288). Real compiler output, so
 * the analyzer is pinned against the shapes javac actually emits (dup/new
 * pairs, finally handlers, string concat indy, lambdas), not hand-made bytes.
 */
internal object FlowFixtures {
    val SOURCE: String = """
        package fl;

        import java.io.IOException;
        import java.util.function.Supplier;

        public class Flows {
            private String name;
            private int total;

            public Flows(String name) { this.name = name; }

            public String pick(String s, int n) throws IOException {
                if (s == null) throw new IllegalArgumentException("s"); // L-npe
                if (n < 0) return null; // L-null
                if (n == 0) return "zero"; // L-const
                if (n == 1) return s; // L-param
                if (n == 2) return name; // L-field
                if (n == 3) return s.trim(); // L-call
                String t = n > 10 ? "big" : s;
                return t; // L-merge
            }

            public int parse(int n) {
                try {
                    return Integer.parseInt("" + n); // L-try
                } catch (NumberFormatException e) {
                    throw new IllegalStateException(e); // L-wrap
                }
            }

            public void rethrow(Runnable r) throws Exception {
                try {
                    r.run();
                } catch (RuntimeException e) {
                    throw e; // L-rethrow
                }
            }

            public Supplier<String> supplier() { return () -> name; }

            public String concat(int n) { return "n=" + n; }

            public Object cast(Object o) { return (CharSequence) o; }

            public long wide() { return 5L; }

            public int[] array(int n) { return new int[n]; }

            public synchronized void nothing() { }

            public void throwParam(RuntimeException e) { throw e; }

            public int assign(int v) { return this.total = v; }

            public int sum(int a, int b) { return a + b; }

            public String overloaded(int a) { return null; }

            public String overloaded(String a) { return a; }

            public String guarded(Object lock) {
                synchronized (lock) {
                    return name;
                }
            }
        }
    """.trimIndent()

    /** 1-based line of the source line carrying `// [marker]`. */
    fun lineOf(marker: String): Int =
        SOURCE.lines().indexOfFirst { it.contains("// $marker") }.also { require(it >= 0) { marker } } + 1

    /** Compiles [SOURCE] into `dir/classes` (extra javac [flags], e.g. `-g`) and returns the class dir. */
    fun compile(dir: Path, vararg flags: String): Path {
        val src = dir.resolve("src/fl").also { Files.createDirectories(it) }
        Files.writeString(src.resolve("Flows.java"), SOURCE)
        val classes = dir.resolve("classes").also { Files.createDirectories(it) }
        val status = javax.tools.ToolProvider.getSystemJavaCompiler().run(
            null,
            null,
            null,
            *flags,
            "--release",
            "17",
            "-d",
            classes.toString(),
            src.resolve("Flows.java").toString(),
        )
        check(status == 0) { "javac failed: $status" }
        return classes
    }

    fun bytes(classes: Path): ByteArray = Files.readAllBytes(classes.resolve("fl/Flows.class"))
}

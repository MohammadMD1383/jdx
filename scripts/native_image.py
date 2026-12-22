#!/usr/bin/env python3
"""Native-image harness (issue #31), driven by .github/workflows/native.yml.

  compare  runs every case on the JVM CLI and on the native binary and fails unless
           exit code, stdout and stderr are byte-identical. Cases ending in `-psi` read
           `.kt` sources through the compiler, which only the JVM can load: there the
           native answer must say so instead. Also drives `daemon` and `serve` once, and
           checks what happens on a machine with no JDK.
  bench    cold-start medians of both, as a Markdown table
  train    runs every case on a GraalVM JVM under the tracing agent; merge the output
           directories with `native-image-configure generate` into
           app/src/nativeImage/metadata/reachability-metadata.json

Cases run in parallel; each side of each case has its own home and cache directory.
"""
import argparse, concurrent.futures as cf, difflib, os, re, shutil, statistics, subprocess, sys, tempfile, time, urllib.error, urllib.request


def cases(jars):
    g, k, mr = (f"{jars}/plain/{n}.jar" for n in ("gson", "kotlin", "mr"))
    # A `<name>-sources.jar` beside the jar is what pairs it with sources.
    gs, ks = f"{jars}/paired/gson.jar", f"{jars}/paired/fixtures.jar"
    KM = "dev.jdx.fixtures.KotlinMembers"
    G, K = ["--jars", g], ["--jars", k]
    base = {
        "version": ["version"],
        "help": ["--help"],
        "help-agent": ["help", "--agent"],
        "usage-error": ["members"],
        "members": ["members", "com.google.gson.Gson", *G],
        "members-inherited": ["members", "com.google.gson.stream.JsonReader", "--inherited", *G],
        "members-jdk": ["members", "java.util.HashMap"],
        "members-kotlin": ["members", "kotlin.text.Regex", *K],
        "members-notfound": ["members", "com.google.gson.Gsom", *G],
        "members-ambiguous": ["members", "Entry", *G],
        "show": ["show", "com.google.gson.TypeAdapter", *G],
        "show-jdk": ["show", "java.util.concurrent.ConcurrentHashMap"],
        "outline-kotlin": ["outline", "kotlin.collections.CollectionsKt", *K],
        "signature": ["signature", "com.google.gson.Gson#toJson", *G],
        "doc": ["doc", "com.google.gson.Gson#toJson(Object)", "--jars", gs],
        "doc-jdk": ["doc", "java.lang.String#strip()"],
        "body-sources": ["body", "com.google.gson.Gson#toJson(Object)", "--jars", gs],
        "body-decompiled": ["body", "com.google.gson.Gson#getAdapter(Class)", "--jars", g],
        "body-javap": ["body", "com.google.gson.Gson#toJson(Object)", "--engine", "javap", "--jars", g],
        "body-jdk": ["body", "java.lang.String#strip()"],
        "body-kotlin-psi": ["body", f"{KM}#withDefault(int,String)", "--jars", ks],
        "around-kotlin-psi": ["source", KM, "--around", f"{KM}#withDefault(int,String)", "--jars", ks],
        "source-kotlin-psi": ["source", KM, "--jars", ks],
        "doc-kotlin-psi": ["doc", "dev.jdx.fixtures.KotlinTraffic", "--jars", ks],
        "outline-doc-kotlin-psi": ["outline", "dev.jdx.fixtures.KotlinShapesKt", "--with-doc", "--jars", ks],
        "samples-kotlin-psi": ["samples", f"{KM}#<init>()", "--jars", ks],
        "body-kotlin-lexer": ["body", f"{KM}#withDefault(int,String)", "--kotlin-mode", "lexer", "--jars", ks],
        "body-kotlin-auto": ["body", f"{KM}#withDefault(int,String)", "--kotlin-mode", "auto", "--jars", ks],
        "body-kotlin-decompiled": ["body", "kotlin.text.Regex#matches(CharSequence)", "--jars", k],
        "source-sources": ["source", "com.google.gson.JsonNull", "--jars", gs],
        "source-decompiled": ["source", "com.google.gson.internal.LinkedTreeMap", "--jars", g],
        "source-decompiled-lambda": ["source", "com.google.gson.internal.ConstructorConstructor", "--jars", g],
        "source-decompiled-kotlin": ["source", "kotlin.text.Regex", "--jars", k],
        "flow": ["flow", "com.google.gson.Gson#getAdapter(Class)", *G],
        "search": ["search", "*Adapter*", "--kind", "class", *G],
        "search-jdk": ["search", "*Http*Client*", "--kind", "class"],
        "resolve": ["resolve", "Gson", *G],
        "ls": ["ls", *G],
        "tree": ["tree", *G],
        "usages": ["usages", "com.google.gson.TypeAdapter", *G],
        "usages-jdk": ["usages", "java.util.Optional#of", *G],
        "usages-cache": ["usages", "com.google.gson.TypeAdapter", *G],
        "annotated": ["annotated", "com.google.gson.annotations.SerializedName", *G],
        "hierarchy": ["hierarchy", "com.google.gson.TypeAdapter", *G],
        "hierarchy-jdk": ["hierarchy", "java.util.Map", *G],
        "implementors": ["implementors", "com.google.gson.TypeAdapterFactory", *G],
        "callers": ["callers", "com.google.gson.Gson#getAdapter(Class)", *G],
        "calls": ["calls", "com.google.gson.Gson#toJson(Object)", *G],
        "samples": ["samples", "com.google.gson.Gson#getAdapter(Class)", "--jars", gs],
        "literals": ["literals", "Expected", *G],
        "services": ["services", *K],
        "modules": ["modules", "java.sql"],
        "manifest": ["manifest", *G],
        "resources": ["resources", *G],
        "since-jdk": ["since", "java.lang.String#strip()"],
        "members-scala2": ["members", "scala.Option", "--jars", f"{jars}/plain/scala2.jar"],
        "show-scala2": ["show", "scala.collection.immutable.List", "--jars", f"{jars}/plain/scala2.jar"],
        "body-scala2": ["body", "scala.Option#isEmpty", "--jars", f"{jars}/plain/scala2.jar"],
        "members-scala3": ["members", "scala.deriving.Mirror", "--jars", f"{jars}/plain/scala3.jar"],
        "outline-scala3": ["outline", "scala.Tuple", "--jars", f"{jars}/plain/scala3.jar"],
        "diff": ["diff", g, f"{jars}/plain/gson-old.jar"],
        "mr-default": ["members", "Api", "--jars", mr],
        "mr-only21": ["ls", "--jars", mr],
        "no-jdk": ["members", "com.google.gson.Gson", "--no-jdk", *G],
        "corrupt-jar": ["members", "a.B", "--jars", f"{jars}/plain/corrupt.jar"],
        "fetch": ["ls", "com.google.gson*", "--no-jdk", "--coord", "com.google.code.gson:gson:2.10", "--fetch"],
        "posix-locale": ["doc", "com.google.gson.Gson", "--jars", gs],
        "jvm-flag": ["-Dfoo=bar", "version"],
        "setup": ["setup", "--agent", "claude-code", "--scope", "project"],
        "cache-info": ["cache", "info"],
        "ws-list": ["ws", "list"],
    }
    out = {}
    for name, argv in base.items():
        out[name] = argv
        if name not in ("version", "help", "help-agent", "usage-error"):
            out[name + "+json"] = argv + ["--json"]
    out["version+json"] = ["version", "--json"]
    return out


# The start of `NATIVE_KOTLIN_LIMIT` in sources/.../KotlinToolchain.kt.
NATIVE_KOTLIN_LIMIT = "the native jdx cannot load the Kotlin compiler"

STDIN = {
    "batch": '{"jdx":1,"command":"members","query":"java.util.Optional","params":{}}\n',
    "mcp": '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2024-11-05","capabilities":{},"clientInfo":{"name":"t","version":"0"}}}\n'
           '{"jsonrpc":"2.0","method":"notifications/initialized"}\n'
           '{"jsonrpc":"2.0","id":2,"method":"tools/list"}\n'
           '{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"jdx_members","arguments":{"query":"java.util.Optional"}}}\n',
}


def run(cmd, name, jars, kotlin_home=None):
    root = os.path.realpath(tempfile.mkdtemp(prefix="jdx-ni-"))
    env = dict(os.environ, HOME=root, JDX_CACHE_DIR=root + "/cache", JDX_CONFIG_DIR=root + "/config", XDG_RUNTIME_DIR=root)
    if "cache" in name and "usages" in name:
        env["JDX_INDEX_CACHE"] = "1"
    if name.startswith("posix-locale"):
        env.update(LC_ALL="C", LANG="C")
    if kotlin_home and "kotlin-psi" in name:
        shutil.copytree(kotlin_home, root + "/cache/kotlin")
    if name in STDIN:
        # These answer from a stored workspace; `default` is the one they look for.
        subprocess.run([*cmd[:-1], "ws", "create", "default", "--jars", f"{jars}/plain/gson.jar"], capture_output=True, env=env, cwd=root, timeout=300)
    try:
        t = time.monotonic()
        p = subprocess.run(cmd, input=STDIN.get(name, ""), capture_output=True, text=True, env=env, cwd=root, timeout=300)
        return dict(code=p.returncode, out=p.stdout.replace(root, "<root>"), err=p.stderr.replace(root, "<root>"), ms=(time.monotonic() - t) * 1000)
    except subprocess.TimeoutExpired as e:
        return dict(code="timeout", out=str(e.stdout), err=str(e.stderr), ms=300000)
    finally:
        shutil.rmtree(root, ignore_errors=True)


def servers(prefix, jars, foreground_daemon):
    """Drives the long-running modes once: a daemon answering a query, then the HTTP API."""
    root = os.path.realpath(tempfile.mkdtemp(prefix="jdx-ni-"))
    env = dict(os.environ, HOME=root, JDX_CACHE_DIR=root + "/cache", JDX_CONFIG_DIR=root + "/config", XDG_RUNTIME_DIR=root, JDX_INDEX_CACHE="1")
    def cli(*argv):
        p = subprocess.run([*prefix(), *argv], capture_output=True, text=True, env=env, cwd=root, timeout=120)
        return p.returncode, p.stdout + p.stderr
    query = ["members", "com.google.gson.Gson", "-w", "w", "--json"]
    results = {"ws-create": cli("ws", "create", "w", "--jars", f"{jars}/plain/gson.jar"), "direct": cli(*query, "--no-daemon")}
    background = []
    if foreground_daemon:
        background.append(subprocess.Popen([*prefix(), "daemon", "run", "--workspace", "w", "--idle", "60s"], env=env, cwd=root))
        time.sleep(8)
    else:
        results["daemon-start"] = cli("daemon", "start", "--workspace", "w", "--idle", "60s")
    results["daemon-status"] = cli("daemon", "status", "--workspace", "w")
    results["via-daemon"] = cli(*query)
    results["daemon-stop"] = cli("daemon", "stop", "--workspace", "w")
    background.append(subprocess.Popen([*prefix(), "serve", "-w", "w", "--port", "17070"], env=env, cwd=root))
    for _ in range(60):
        try:
            with urllib.request.urlopen("http://127.0.0.1:17070/v1/members?query=com.google.gson.Gson") as r:
                results["http"] = (0, r.read().decode())
            break
        except urllib.error.HTTPError as e:
            results["http"] = (e.code, e.read().decode()); break
        except OSError as e:
            results["http"] = (1, str(e)); time.sleep(0.5)
    background[-1].terminate()
    for p in background:
        p.wait(90)
    log = "".join(open(os.path.join(root, f)).read() for f in os.listdir(root) if f.endswith(".log"))
    shutil.rmtree(root, ignore_errors=True)
    for name, (code, text) in results.items():
        print(f"server {name}: exit {code}: {text[:200]!r}")
    if log:
        print("daemon log:", log[:2000])
    ok = all(code == 0 for code, _ in results.values()) and results["direct"][1].strip() == results["via-daemon"][1].strip() == results["http"][1].strip()
    print("servers", "agree" if ok else "DISAGREE")
    return ok


def without_jdk(native, jvm, jars):
    """On a machine with no JDK: jar queries still answer, JDK queries say what is missing."""
    root = os.path.realpath(tempfile.mkdtemp(prefix="jdx-ni-"))
    bare = dict(HOME=root, PATH=root, JDX_JAVA_HOME_HELPER=root + "/none", JDX_JVM_DEFAULT_DIR=root + "/none", LANG=os.environ.get("LANG", "C.UTF-8"))
    def go(cmd, env):
        p = subprocess.run(cmd, capture_output=True, text=True, env=env, cwd=root, timeout=120)
        return p.returncode, p.stdout, p.stderr
    # gson is a multi-release jar. Naming a release that is neither JDK keeps the answer, and
    # the wording of its MULTI_RELEASE_VARIANT warning, independent of which JDK is there.
    query = ["members", "com.google.gson.Gson", "--no-jdk", "--release", "17", "--jars", f"{jars}/plain/gson.jar"]
    native_answer, jvm_answer = go([native, *query], bare), go([jvm, *query], dict(os.environ, HOME=root))
    if native_answer != jvm_answer:
        for n, j in zip(native_answer, jvm_answer):
            print("\n".join(list(difflib.unified_diff(str(j).splitlines(), str(n).splitlines(), "jvm", "native", lineterm="", n=0))[:12])[:3000])
    checks = {
        "version": go([native, "version"], bare)[0] == 0,
        "--no-jdk query": native_answer == jvm_answer,
        "JDK query exits 6": (lambda r: r[0] == 6 and "no Java runtime found" in r[2])(go([native, "members", "java.util.Map"], bare)),
    }
    shutil.rmtree(root, ignore_errors=True)
    for name, ok in checks.items():
        print(f"no JDK, {name}:", "ok" if ok else "FAILED")
    return all(checks.values())


def shared_cache(native, jvm, jars):
    """Both builds use one cache directory, so each must accept the edge files of the other."""
    ok = True
    for writer, reader in ((jvm, native), (native, jvm)):
        root = os.path.realpath(tempfile.mkdtemp(prefix="jdx-ni-"))
        env = dict(os.environ, HOME=root, JDX_CACHE_DIR=root + "/cache", JDX_INDEX_CACHE="1")
        subprocess.run([writer, "usages", "com.google.gson.TypeAdapter", "--jars", f"{jars}/plain/gson.jar"], capture_output=True, env=env, cwd=root, timeout=300)
        written = sorted(os.listdir(root + "/cache/index/edges"))
        subprocess.run([reader, "cache", "gc"], capture_output=True, env=env, cwd=root, timeout=300)
        kept = sorted(os.listdir(root + "/cache/index/edges"))
        same = bool(written) and written == kept
        print(f"shared cache, {len(written)} files written by {os.path.basename(os.path.dirname(writer))}/{os.path.basename(writer)}, {len(kept)} kept by the other build:", "ok" if same else "FAILED")
        ok = ok and same
        shutil.rmtree(root, ignore_errors=True)
    return ok


def main():
    p = argparse.ArgumentParser()
    p.add_argument("mode", choices=["train", "compare", "bench"])
    p.add_argument("--fat-jar"); p.add_argument("--java"); p.add_argument("--jvm"); p.add_argument("--native")
    p.add_argument("--jars", required=True, help="directory with the input jars, see native.yml")
    p.add_argument("--out", help="train: where the per-case metadata goes")
    p.add_argument("--kotlin-home")
    p.add_argument("--runs", type=int, default=15)
    a = p.parse_args()
    jars = os.path.abspath(a.jars)
    todo = cases(jars)
    todo["batch"] = ["batch"]; todo["mcp"] = ["mcp"]
    workers = os.cpu_count() or 4
    if a.mode == "train":
        os.makedirs(a.out, exist_ok=True)
        a.fat_jar = os.path.abspath(a.fat_jar); a.out = os.path.abspath(a.out)
        todo["upgrade-check"] = ["upgrade", "--check"]; todo["doctor"] = ["doctor", "--json"]
        def one(name):
            d = os.path.join(a.out, name)
            return run([a.java, f"-agentlib:native-image-agent=config-output-dir={d}", "-cp", a.fat_jar, "dev.jdx.cli.JdxCliKt", *todo[name]], name, jars)
        with cf.ThreadPoolExecutor(workers) as ex:
            for name, r in zip(todo, ex.map(one, todo)):
                print(name, r["code"], round(r["ms"]), r["err"][:300].strip())
        seq = iter(range(99))
        servers(lambda: [a.java, f"-agentlib:native-image-agent=config-output-dir={a.out}/server{next(seq)}", "-cp", a.fat_jar, "dev.jdx.cli.JdxCliKt"], jars, True)
        return 0
    if a.mode == "bench":
        a.jvm, a.native = os.path.abspath(a.jvm), os.path.abspath(a.native)
        rows = []
        for name in ("version", "no-jdk", "members", "members-jdk", "body-sources", "body-decompiled", "search", "hierarchy-jdk", "usages"):
            row = [name]
            for cmd in ([a.jvm], [a.native]):
                run(cmd + todo[name], name, jars)
                row.append(statistics.median(run(cmd + todo[name], name, jars)["ms"] for _ in range(3 if name in ("usages", "hierarchy-jdk") else a.runs)))
            rows.append(row)
        text = "| case | JVM launcher ms | native ms |\n|---|---:|---:|\n" + "".join("| %s | %.0f | %.0f |\n" % tuple(r) for r in rows)
        print(text)
        return 0
    a.jvm, a.native = os.path.abspath(a.jvm), os.path.abspath(a.native)
    bad = 0
    def both(name):
        return run([a.jvm, *todo[name]], name, jars, a.kotlin_home), run([a.native, *todo[name]], name, jars, a.kotlin_home)
    with cf.ThreadPoolExecutor(workers) as ex:
        for name, (j, n) in zip(todo, ex.map(both, todo)):
            # Vineflower quotes its own crashes in a comment. Only a JVM adds the "Cannot
            # invoke ... because ... is null" explanation to a NullPointerException.
            j["out"] = re.sub(r"(java\.lang\.NullPointerException): Cannot .*?(?=\\n|\n)", r"\1", j["out"])
            same = all(j[f] == n[f] for f in ("code", "out", "err"))
            if "-psi" in name:
                same = NATIVE_KOTLIN_LIMIT in n["out"] + n["err"] and NATIVE_KOTLIN_LIMIT not in j["out"] + j["err"]
            if name in STDIN:
                same = same and j["code"] == 0
            if name == "posix-locale":
                # A JVM prints `?` for what an ASCII locale cannot spell; the binary writes UTF-8.
                same = j["out"] == "".join(c if ord(c) < 128 else "?" for c in n["out"]) and j["err"] == n["err"]
            bad += not same
            print(("same " if same else "DIFF ") + f"{name}: exit {j['code']}/{n['code']}, {len(j['out'])} bytes, jvm {j['ms']:.0f} ms, native {n['ms']:.0f} ms")
            if not same:
                for f in ("out", "err"):
                    d = list(difflib.unified_diff(j[f].splitlines(), n[f].splitlines(), "jvm " + f, "native " + f, lineterm="", n=0))
                    print("\n".join("    " + x[:400] for x in d[:14]))
    print(f"{len(todo)} cases, {bad} differ")
    served = servers(lambda: [a.native], jars, False)
    bare = without_jdk(a.native, a.jvm, jars)
    cache = shared_cache(a.native, a.jvm, jars)
    return 1 if bad or not served or not bare or not cache else 0


sys.exit(main())

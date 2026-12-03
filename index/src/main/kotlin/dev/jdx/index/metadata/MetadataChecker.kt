package dev.jdx.index.metadata

/**
 * Validates well-known Minecraft mod metadata files (issue #179) without
 * touching them: `fabric.mod.json`, `quilt.mod.json`, `META-INF/mods.toml`
 * (Forge), `META-INF/neoforge.mods.toml` and mixin configs.
 *
 * The checker is pure: the caller supplies what the opened classpath holds
 * through [Context]. It reports [Finding]s and never throws, never downloads
 * anything and never loads a class. Severity is `error` for what the mod
 * loader would reject (malformed file, missing required field, a named class
 * or file that is not in the jar or on the classpath) and `warning` for what
 * is merely suspicious (a declared dependency that none of the opened jars
 * or already-opened nested jars provides, a misshapen optional field).
 */
internal object MetadataChecker {

    enum class Kind(val label: String) {
        FABRIC("fabric.mod.json"),
        QUILT("quilt.mod.json"),
        FORGE("mods.toml"),
        NEOFORGE("neoforge.mods.toml"),
        MIXIN_CONFIG("mixin config"),
    }

    data class Finding(val severity: String, val message: String) {
        companion object {
            fun error(message: String) = Finding("error", message)
            fun warning(message: String) = Finding("warning", message)
        }
    }

    /** What the opened roots offer: classes by binary name, files of the same jar, declared mod ids. */
    class Context(
        val classExists: (String) -> Boolean,
        val resourceExists: (String) -> Boolean,
        val modIds: Set<String>,
    )

    /** Fixed locations of mod metadata inside a jar. */
    val METADATA_PATHS: List<String> = listOf(
        "fabric.mod.json",
        "quilt.mod.json",
        "META-INF/mods.toml",
        "META-INF/neoforge.mods.toml",
    )

    /** What kind of metadata [path] is, or `null` for anything else. */
    fun kindOf(path: String): Kind? = when {
        path == "fabric.mod.json" -> Kind.FABRIC
        path == "quilt.mod.json" -> Kind.QUILT
        path == "META-INF/mods.toml" -> Kind.FORGE
        path == "META-INF/neoforge.mods.toml" -> Kind.NEOFORGE
        isMixinConfigName(path) -> Kind.MIXIN_CONFIG
        else -> null
    }

    /** A root-level `*.json` whose name says mixin, other than a refmap. */
    fun isMixinConfigName(path: String): Boolean {
        if ('/' in path) return false
        val lower = path.lowercase()
        return lower.endsWith(".json") && "mixin" in lower && !lower.endsWith("refmap.json")
    }

    private val FABRIC_BUILTIN = setOf("minecraft", "java", "fabricloader", "fabric-loader")
    private val QUILT_BUILTIN = setOf("minecraft", "java", "quilt_loader", "quilt-loader", "fabricloader")
    private val FORGE_BUILTIN = setOf("minecraft", "forge", "neoforge", "fml")
    private val FABRIC_ID = Regex("[a-z][a-z0-9-_]{1,63}")
    private val QUILT_GROUP = Regex("[a-zA-Z0-9-_.]+")
    private val FORGE_ID = Regex("[a-z][a-z0-9_]{1,63}")

    /** The mod ids [bytes] declares (own id and `provides`), for dependency checks. Never throws. */
    fun declaredIds(kind: Kind, bytes: ByteArray): Set<String> {
        val text = decode(bytes) ?: return emptySet()
        return try {
            when (kind) {
                Kind.FABRIC -> {
                    val root = MiniJson.parse(text) as? Map<*, *> ?: return emptySet()
                    buildSet {
                        (root["id"] as? String)?.let(::add)
                        (root["provides"] as? List<*>)?.forEach { p ->
                            when (p) {
                                is String -> add(p)
                                is Map<*, *> -> (p["id"] as? String)?.let(::add)
                            }
                        }
                    }
                }
                Kind.QUILT -> {
                    val loader = (MiniJson.parse(text) as? Map<*, *>)?.get("quilt_loader") as? Map<*, *>
                        ?: return emptySet()
                    buildSet {
                        (loader["id"] as? String)?.let(::add)
                        (loader["provides"] as? List<*>)?.forEach { p ->
                            when (p) {
                                is String -> add(p)
                                is Map<*, *> -> (p["id"] as? String)?.let(::add)
                            }
                        }
                    }
                }
                Kind.FORGE, Kind.NEOFORGE -> {
                    val mods = MiniToml.parse(text)["mods"] as? List<*> ?: return emptySet()
                    mods.mapNotNull { (it as? Map<*, *>)?.get("modId") as? String }.toSet()
                }
                Kind.MIXIN_CONFIG -> emptySet()
            }
        } catch (_: Exception) {
            emptySet()
        }
    }

    /** Mixin config files [bytes] names, so the caller can check them too. Never throws. */
    fun referencedMixinConfigs(kind: Kind, bytes: ByteArray): List<String> {
        val text = decode(bytes) ?: return emptyList()
        return try {
            when (kind) {
                Kind.FABRIC -> fabricMixins((MiniJson.parse(text) as? Map<*, *>)?.get("mixins"))
                Kind.QUILT -> quiltMixins((MiniJson.parse(text) as? Map<*, *>)?.get("mixin"))
                Kind.FORGE, Kind.NEOFORGE ->
                    (MiniToml.parse(text)["mixins"] as? List<*>).orEmpty()
                        .mapNotNull { (it as? Map<*, *>)?.get("config") as? String }
                Kind.MIXIN_CONFIG -> emptyList()
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun fabricMixins(value: Any?): List<String> =
        (value as? List<*>).orEmpty().mapNotNull {
            when (it) {
                is String -> it
                is Map<*, *> -> it["config"] as? String
                else -> null
            }
        }

    private fun quiltMixins(value: Any?): List<String> = when (value) {
        is String -> listOf(value)
        is List<*> -> value.filterIsInstance<String>()
        else -> emptyList()
    }

    private fun decode(bytes: ByteArray): String? {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
        return try {
            decoder.decode(java.nio.ByteBuffer.wrap(bytes)).toString()
        } catch (_: java.nio.charset.CharacterCodingException) {
            null
        }
    }

    /** Checks one file. Never throws; an unreadable or malformed file is one error finding. */
    fun check(kind: Kind, bytes: ByteArray, ctx: Context): List<Finding> {
        val text = decode(bytes)
            ?: return listOf(Finding.error("not valid UTF-8 text"))
        return try {
            when (kind) {
                Kind.FABRIC -> checkFabric(text, ctx)
                Kind.QUILT -> checkQuilt(text, ctx)
                Kind.FORGE, Kind.NEOFORGE -> checkForge(kind, text, ctx)
                Kind.MIXIN_CONFIG -> checkMixinConfig(text, ctx)
            }
        } catch (e: MiniJson.JsonError) {
            listOf(Finding.error("malformed JSON: ${e.message}"))
        } catch (e: MiniToml.TomlError) {
            listOf(Finding.error("malformed TOML: ${e.message}"))
        } catch (e: Exception) {
            listOf(Finding.error("could not be checked: ${e.message ?: e.javaClass.simpleName}"))
        }
    }

    // -- Fabric ---------------------------------------------------------------

    private fun checkFabric(text: String, ctx: Context): List<Finding> {
        val root = MiniJson.parse(text) as? Map<*, *>
            ?: return listOf(Finding.error("the top level must be a JSON object"))
        val out = mutableListOf<Finding>()
        when (val v = root["schemaVersion"]) {
            null -> out.add(Finding.error("missing required field 'schemaVersion'"))
            !is Long -> out.add(Finding.error("'schemaVersion' must be an integer"))
            else -> if (v != 1L) out.add(Finding.warning("'schemaVersion' is $v; the loader reads 0 and 1"))
        }
        val id = requireString(root, "id", out)
        if (id != null && !FABRIC_ID.matches(id)) {
            out.add(Finding.error("'id' \"$id\" must be 2-64 characters of a-z, 0-9, - or _, starting with a letter"))
        }
        requireString(root, "version", out)

        (root["entrypoints"])?.let { entrypoints ->
            if (entrypoints !is Map<*, *>) {
                out.add(Finding.error("'entrypoints' must be an object"))
            } else {
                for ((key, list) in entrypoints) {
                    val entries = when (list) {
                        is List<*> -> list
                        else -> {
                            out.add(Finding.warning("entrypoint '$key' should be an array"))
                            listOf(list)
                        }
                    }
                    for (entry in entries) {
                        val value = when (entry) {
                            is String -> entry
                            is Map<*, *> -> entry["value"] as? String
                            else -> null
                        }
                        if (value == null) {
                            out.add(Finding.error("entrypoint '$key' has an entry that is neither a string nor an object with 'value'"))
                        } else {
                            checkClassRef("entrypoint '$key'", value, ctx, out)
                        }
                    }
                }
            }
        }

        (root["mixins"])?.let { mixins ->
            if (mixins !is List<*>) {
                out.add(Finding.error("'mixins' must be an array"))
            } else {
                for (m in mixins) {
                    val config = when (m) {
                        is String -> m
                        is Map<*, *> -> m["config"] as? String
                        else -> null
                    }
                    if (config == null) {
                        out.add(Finding.error("'mixins' has an entry that is neither a string nor an object with 'config'"))
                    } else if (!ctx.resourceExists(config)) {
                        out.add(Finding.error("mixin config '$config' is not in this jar"))
                    }
                }
            }
        }

        (root["jars"])?.let { jars ->
            if (jars !is List<*>) {
                out.add(Finding.error("'jars' must be an array"))
            } else {
                for (j in jars) {
                    val file = (j as? Map<*, *>)?.get("file") as? String
                    if (file == null) {
                        out.add(Finding.error("'jars' has an entry without a 'file'"))
                    } else if (!ctx.resourceExists(file)) {
                        out.add(Finding.error("nested jar '$file' is not in this jar"))
                    }
                }
            }
        }

        (root["depends"])?.let { depends ->
            if (depends !is Map<*, *>) {
                out.add(Finding.error("'depends' must be an object"))
            } else {
                for (dep in depends.keys.filterIsInstance<String>()) {
                    if (dep in FABRIC_BUILTIN || dep in ctx.modIds) continue
                    out.add(missingDependency(dep))
                }
            }
        }
        return out
    }

    // -- Quilt ----------------------------------------------------------------

    /**
     * `quilt.mod.json` (issue #200): the same checks as Fabric wherever the
     * Quilt format has the field. `schema_version`, `quilt_loader.group`,
     * `quilt_loader.id` and `quilt_loader.version` are required; `jars` is an
     * array of paths; `mixin` is a string or an array of strings; `depends`
     * entries are a string, an object with `id`, or an array of alternatives.
     * Mixin plugins and refmaps are checked with the mixin configs `mixin` names.
     */
    private fun checkQuilt(text: String, ctx: Context): List<Finding> {
        val root = MiniJson.parse(text) as? Map<*, *>
            ?: return listOf(Finding.error("the top level must be a JSON object"))
        val out = mutableListOf<Finding>()
        when (val v = root["schema_version"]) {
            null -> out.add(Finding.error("missing required field 'schema_version'"))
            !is Long -> out.add(Finding.error("'schema_version' must be an integer"))
            else -> if (v != 1L) out.add(Finding.warning("'schema_version' is $v; the loader reads 1"))
        }
        val loader = when (val v = root["quilt_loader"]) {
            null -> {
                out.add(Finding.error("missing required object 'quilt_loader'"))
                return out
            }
            !is Map<*, *> -> {
                out.add(Finding.error("'quilt_loader' must be an object"))
                return out
            }
            else -> v
        }
        val group = requireString(loader, "group", out, prefix = "quilt_loader.")
        if (group != null && !QUILT_GROUP.matches(group)) {
            out.add(Finding.error("'quilt_loader.group' \"$group\" may only contain a-z, A-Z, 0-9, -, _ and ."))
        }
        val id = requireString(loader, "id", out, prefix = "quilt_loader.")
        if (id != null && !FABRIC_ID.matches(id)) {
            out.add(Finding.error("'quilt_loader.id' \"$id\" must be 2-64 characters of a-z, 0-9, - or _, starting with a letter"))
        }
        requireString(loader, "version", out, prefix = "quilt_loader.")

        (loader["entrypoints"])?.let { entrypoints ->
            if (entrypoints !is Map<*, *>) {
                out.add(Finding.error("'quilt_loader.entrypoints' must be an object"))
            } else {
                for ((key, value) in entrypoints) {
                    // Quilt allows a single entry as well as an array.
                    val entries = if (value is List<*>) value else listOf(value)
                    for (entry in entries) {
                        val ref = when (entry) {
                            is String -> entry
                            is Map<*, *> -> entry["value"] as? String
                            else -> null
                        }
                        if (ref == null) {
                            out.add(Finding.error("entrypoint '$key' has an entry that is neither a string nor an object with 'value'"))
                        } else {
                            checkClassRef("entrypoint '$key'", ref, ctx, out)
                        }
                    }
                }
            }
        }

        (root["mixin"])?.let { mixin ->
            val configs = when (mixin) {
                is String -> listOf(mixin)
                is List<*> -> mixin
                else -> {
                    out.add(Finding.error("'mixin' must be a string or an array of strings"))
                    emptyList()
                }
            }
            for (config in configs) {
                if (config !is String) {
                    out.add(Finding.error("'mixin' has an entry that is not a string"))
                } else if (!ctx.resourceExists(config)) {
                    out.add(Finding.error("mixin config '$config' is not in this jar"))
                }
            }
        }

        (loader["jars"])?.let { jars ->
            if (jars !is List<*>) {
                out.add(Finding.error("'quilt_loader.jars' must be an array"))
            } else {
                for (file in jars) {
                    if (file !is String) {
                        out.add(Finding.error("'quilt_loader.jars' has an entry that is not a string path"))
                    } else if (!ctx.resourceExists(file)) {
                        out.add(Finding.error("nested jar '$file' is not in this jar"))
                    }
                }
            }
        }

        (loader["depends"])?.let { depends ->
            if (depends !is List<*>) {
                out.add(Finding.error("'quilt_loader.depends' must be an array"))
                return@let
            }
            for (dep in depends) {
                when (dep) {
                    is String -> checkQuiltDependency(dep, ctx, out)
                    is Map<*, *> -> {
                        val depId = dep["id"] as? String
                        if (depId == null) {
                            out.add(Finding.error("a 'quilt_loader.depends' entry has no 'id'"))
                        } else if (dep["optional"] != true) {
                            checkQuiltDependency(depId, ctx, out)
                        }
                    }
                    // An array is a set of alternatives; any one of them satisfies it.
                    is List<*> -> Unit
                    else -> out.add(Finding.error("'quilt_loader.depends' has an entry that is neither a string, an object nor an array"))
                }
            }
        }
        return out
    }

    /** A Quilt dependency id may be `group:id`; only the mod id is matched. */
    private fun checkQuiltDependency(raw: String, ctx: Context, out: MutableList<Finding>) {
        val depId = raw.substringAfter(':')
        if (raw in ctx.modIds || depId in QUILT_BUILTIN || depId in ctx.modIds) return
        out.add(missingDependency(depId))
    }

    // -- Forge / NeoForge -----------------------------------------------------

    private fun checkForge(kind: Kind, text: String, ctx: Context): List<Finding> {
        val root = MiniToml.parse(text)
        val out = mutableListOf<Finding>()
        for (field in listOf("modLoader", "loaderVersion", "license")) {
            when (val v = root[field]) {
                null -> out.add(Finding.error("missing required field '$field'"))
                !is String -> out.add(Finding.error("'$field' must be a string"))
                else -> if (v.isBlank()) out.add(Finding.error("'$field' is empty"))
            }
        }
        val mods = root["mods"]
        if (mods !is List<*> || mods.isEmpty()) {
            out.add(Finding.error("missing required table '[[mods]]'"))
        } else {
            for ((index, mod) in mods.withIndex()) {
                val table = mod as? Map<*, *> ?: continue
                val where = "[[mods]] #${index + 1}"
                when (val id = table["modId"]) {
                    null -> out.add(Finding.error("$where is missing 'modId'"))
                    !is String -> out.add(Finding.error("$where 'modId' must be a string"))
                    else -> if (!FORGE_ID.matches(id)) {
                        out.add(Finding.error("$where 'modId' \"$id\" must be 2-64 characters of a-z, 0-9 or _, starting with a letter"))
                    }
                }
            }
        }
        (root["mixins"] as? List<*>)?.forEach { m ->
            val config = (m as? Map<*, *>)?.get("config") as? String
            if (config == null) {
                out.add(Finding.error("a [[mixins]] entry has no 'config'"))
            } else if (!ctx.resourceExists(config)) {
                out.add(Finding.error("mixin config '$config' is not in this jar"))
            }
        }
        val dependencies = root["dependencies"] as? Map<*, *>
        if (dependencies != null) {
            for ((owner, list) in dependencies) {
                for (dep in (list as? List<*>).orEmpty()) {
                    val table = dep as? Map<*, *> ?: continue
                    val depId = table["modId"] as? String
                    if (depId == null) {
                        out.add(Finding.error("a dependency of '$owner' has no 'modId'"))
                        continue
                    }
                    val required = if (kind == Kind.NEOFORGE) {
                        table["type"]?.let { it == "required" } ?: (table["mandatory"] == true)
                    } else {
                        table["mandatory"] == true
                    }
                    if (required && depId !in FORGE_BUILTIN && depId !in ctx.modIds) out.add(missingDependency(depId))
                }
            }
        }
        return out
    }

    // -- mixin config ---------------------------------------------------------

    private fun checkMixinConfig(text: String, ctx: Context): List<Finding> {
        val root = MiniJson.parse(text) as? Map<*, *>
            ?: return listOf(Finding.error("the top level must be a JSON object"))
        val out = mutableListOf<Finding>()
        val pkg = requireString(root, "package", out)
        for (list in listOf("mixins", "client", "server")) {
            val value = root[list] ?: continue
            if (value !is List<*>) {
                out.add(Finding.error("'$list' must be an array of class names"))
                continue
            }
            for (name in value) {
                if (name !is String) {
                    out.add(Finding.error("'$list' has an entry that is not a string"))
                } else if (pkg != null && !ctx.classExists("$pkg.$name")) {
                    out.add(Finding.error("mixin class $pkg.$name (in '$list') is not on the classpath"))
                }
            }
        }
        (root["plugin"] as? String)?.takeIf { it.isNotBlank() }?.let { plugin ->
            if (!ctx.classExists(plugin)) out.add(Finding.error("mixin plugin class $plugin is not on the classpath"))
        }
        (root["refmap"] as? String)?.takeIf { it.isNotBlank() }?.let { refmap ->
            if (!ctx.resourceExists(refmap)) out.add(Finding.warning("refmap '$refmap' is not in this jar"))
        }
        return out
    }

    // -- helpers --------------------------------------------------------------

    private fun requireString(
        obj: Map<*, *>,
        field: String,
        out: MutableList<Finding>,
        prefix: String = "",
    ): String? {
        return when (val v = obj[field]) {
            null -> {
                out.add(Finding.error("missing required field '$prefix$field'"))
                null
            }
            !is String -> {
                out.add(Finding.error("'$prefix$field' must be a string"))
                null
            }
            else -> if (v.isBlank()) {
                out.add(Finding.error("'$prefix$field' is empty"))
                null
            } else {
                v
            }
        }
    }

    /** `pkg.Class` or `pkg.Class::member`: the class must be on the classpath. */
    private fun checkClassRef(what: String, ref: String, ctx: Context, out: MutableList<Finding>) {
        val className = ref.substringBefore("::").trim()
        if (className.isEmpty()) {
            out.add(Finding.error("$what has an empty class name"))
        } else if (!ctx.classExists(className)) {
            out.add(Finding.error("$what class $className is not on the classpath"))
        }
    }

    private fun missingDependency(id: String): Finding =
        Finding.warning("dependency '$id' is not provided by any opened jar or nested jar (add it to --jars, or the game or loader supplies it)")
}

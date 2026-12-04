package cox.config

import cox.protocol.Config
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject

/** The imported `.claude/settings.json` layers: the user's own file and a repository's, which counts as project. */
public data class ClaudeLayers(
    public val user: JsonObject? = null,
    public val project: JsonObject? = null,
)

/**
 * Everything one load reads, already parsed: the files as trees, the environment and the flags. [claude] is asked
 * for only when the `.cox` layers leave `permissions.import_claude_settings` on. [insideCheckout] says whether an
 * absolute path lies inside the checkout [project] came from, by its canonical path.
 */
public class ConfigSources(
    public val user: JsonObject? = null,
    public val project: JsonObject? = null,
    public val environment: Map<String, String> = emptyMap(),
    public val flags: JsonObject = JsonObject(emptyMap()),
    public val insideCheckout: (String) -> Boolean = { false },
    public val claude: () -> ClaudeLayers? = { null },
)

/** The effective config after the guard list, the tree it was decoded from, and where each key came from. */
public class LoadedConfig internal constructor(
    public val config: Config,
    /** The effective tree, every key of every section, the ones the protocol does not model yet included. */
    public val tree: JsonObject,
    /** What the project layer tried and the guard list put back; already applied. */
    public val violations: List<GuardViolation>,
    private val sources: Map<String, Layer>,
    private val baseSources: Map<String, Layer>,
) {
    /**
     * The layer that last set [key]. A key the guard list reverted reports the layer its effective value came
     * from; a key no layer set is a default.
     */
    public fun sourceOf(key: String): Layer {
        val reverted =
            !isHookScalar(key) && violations.any { covers(it.key, key) } && GUARDED_KEYS.any { covers(it, key) }
        val from = if (reverted) baseSources else sources
        return from[key] ?: from.filterKeys { it.startsWith("$key.") }.values.maxByOrNull { it.ordinal }
            ?: Layer.DEFAULT
    }

    private fun isHookScalar(key: String): Boolean =
        key.removePrefix("hooks.") in HOOK_SCALARS && key.startsWith("hooks.")

    // `*` in a guarded key stands for any one name.
    private fun covers(
        guarded: String,
        key: String,
    ): Boolean {
        val parts = dotted(key)
        val pattern = dotted(guarded)
        return pattern.size <= parts.size && pattern.indices.all { pattern[it] == "*" || pattern[it] == parts[it] }
    }

    internal companion object {
        // `providers` is left out: a section a project added never reaches the effective config.
        val GUARDED_KEYS: Set<String> = GuardViolation.GUARD_REASONS.keys - "providers"
    }
}

/** The defaults tree: what the schema fills in for every key, with the shipped `default.toml` laid on it. */
public val defaultTree: JsonObject by lazy {
    merge(
        Schema.shipped.defaults(),
        Json.parseToJsonElement(DefaultConfigData.files.getValue("default.json")).jsonObject,
    )
}

/**
 * Layers the config: defaults < user < project < the Claude Code import < `COX_*` variables < flags. Checks the
 * result against the schema, applies the project guard list, and keeps where each key came from.
 *
 * @throws ConfigException at the first key the schema refuses.
 */
public fun loadConfig(sources: ConfigSources): LoadedConfig {
    val env = envLayer(sources.environment, defaultTree)
    val native = layered(sources, env, ClaudeLayers())
    val claude =
        if ((native.tree.at(IMPORT_KEY) as? JsonPrimitive)?.booleanOrNull != false) sources.claude() else null
    val full = layered(sources, env, claude ?: ClaudeLayers())
    // A repository's `.claude` files join only the tree with the project, so the guards read their rules as its.
    val base = layered(sources.copyWithoutProject(), env, ClaudeLayers(user = claude?.user))
    Schema.shipped.check(full.tree)
    Schema.shipped.check(base.tree)
    val (tree, violations) = applyProjectGuards(full.tree, base.tree, sources.insideCheckout)
    return LoadedConfig(decodeConfig(tree), tree, violations, full.sources, base.sources)
}

/**
 * Whether [text] as the user's config file loads over the defaults; `cox config set` asks before writing, so a
 * value the loader would refuse never reaches the file. Only the default and user layers: a broken project file
 * or variable is not the edit's fault.
 */
public fun checkUserLayer(user: JsonObject) {
    val tree = merge(defaultTree, user)
    Schema.shipped.check(tree)
    decodeConfig(tree)
}

private val IMPORT_KEY = dotted("permissions.import_claude_settings")

private class Layered(
    val tree: JsonObject,
    val sources: Map<String, Layer>,
)

private fun ConfigSources.copyWithoutProject(): ConfigSources =
    ConfigSources(user = user, environment = environment, flags = flags, insideCheckout = insideCheckout)

private fun layered(
    sources: ConfigSources,
    env: JsonObject,
    claude: ClaudeLayers,
): Layered {
    var tree = defaultTree
    val provenance = mutableMapOf<String, Layer>()
    val layers =
        listOfNotNull(
            sources.user?.let { Layer.USER to it },
            sources.project?.let { Layer.PROJECT to it },
            claude.user?.let { Layer.CLAUDE_SETTINGS to it },
            claude.project?.let { Layer.CLAUDE_SETTINGS to it },
            Layer.ENV to env,
            Layer.FLAG to sources.flags,
        )
    layers.forEach { (layer, values) ->
        tree = if (layer == Layer.CLAUDE_SETTINGS) adjoin(tree, values) else merge(tree, values)
        values.leaves().forEach { (key, _) -> provenance[key] = layer }
    }
    return Layered(tree, provenance)
}

package cox.config

import cox.protocol.Config
import cox.protocol.HookConfig
import cox.protocol.ProviderSection
import cox.protocol.Providers
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNamingStrategy
import kotlinx.serialization.json.JsonObject

// The TOML keys are the snake_case of the protocol's field names. Keys the protocol does not model yet (sections
// later milestones read) stay in the tree; the schema has already checked every one of them.
@OptIn(ExperimentalSerializationApi::class)
private val json =
    Json {
        namingStrategy = JsonNamingStrategy.SnakeCase
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

// The event arrays sit beside the fixed keys of `[hooks]`, so every array-valued key is an event.
private fun hookEvents(hooks: JsonObject?): Map<String, List<HookConfig>> =
    hooks
        .orEmpty()
        .filterValues { it is JsonArray }
        .mapValues { (_, list) -> json.decodeFromJsonElement(ListSerializer(HookConfig.serializer()), list) }

// Each `[plugins.<id>]` table sits beside the fixed keys of `[plugins]`, so every other table there is a plugin's.
private val PLUGIN_KEYS = setOf("enabled", "decide")

private fun pluginEntries(plugins: JsonObject?): Map<String, JsonElement> =
    plugins.orEmpty().filter { (key, value) -> key !in PLUGIN_KEYS && value is JsonObject }

/** The typed config of a checked tree. */
internal fun decodeConfig(tree: JsonObject): Config =
    try {
        val providers = (tree["providers"] as? JsonObject).orEmpty()
        val config = json.decodeFromJsonElement(Config.serializer(), tree)
        config.copy(
            hooks = config.hooks.copy(events = hookEvents(tree["hooks"] as? JsonObject)),
            plugins = config.plugins.copy(entries = pluginEntries(tree["plugins"] as? JsonObject)),
            providers =
                Providers(
                    providers.mapValues { (_, section) ->
                        json.decodeFromJsonElement(ProviderSection.serializer(), section)
                    },
                ),
        )
    } catch (e: SerializationException) {
        // The schema check runs first, so this is a schema and protocol mismatch, not a user's mistake.
        throw ConfigException("", e.message ?: "the config does not match the protocol's types", e)
    }

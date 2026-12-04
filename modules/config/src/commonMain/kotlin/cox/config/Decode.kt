package cox.config

import cox.protocol.Config
import cox.protocol.ProviderSection
import cox.protocol.Providers
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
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

/** The typed config of a checked tree. */
internal fun decodeConfig(tree: JsonObject): Config =
    try {
        val providers = (tree["providers"] as? JsonObject).orEmpty()
        json.decodeFromJsonElement(Config.serializer(), tree).copy(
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

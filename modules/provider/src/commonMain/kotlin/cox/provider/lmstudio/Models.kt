package cox.provider.lmstudio

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** The answer to `GET /api/v1/models`. */
@Serializable
public data class ModelList(
    /** Every model the server has downloaded, loaded or not. */
    public val models: List<Model> = emptyList(),
) {
    /** The entry whose key is [model]: the id `/v1/messages` takes. */
    public fun find(model: String): Model? = models.firstOrNull { it.key == model }
}

/** One downloaded model. */
@Serializable
public data class Model(
    /** The model id, such as `prism-ml/bonsai-27b`. */
    public val key: String,
    /** The most context the model supports. */
    @SerialName("max_context_length") public val maxContextLength: Int? = null,
    /** Running instances; empty when the model is not loaded. */
    @SerialName("loaded_instances") public val loadedInstances: List<LoadedInstance> = emptyList(),
    /** Absent on embedding models. */
    public val capabilities: ModelCapabilities? = null,
) {
    /**
     * The context window compaction must fit: the smallest loaded instance's, since any of them may serve a
     * request. `null` when the model is not loaded.
     */
    public fun loadedContext(): Int? = loadedInstances.minOfOrNull { it.config.contextLength }

    /** Whether the model was trained for tool use, when the server says. */
    public fun toolUse(): Boolean? = capabilities?.trainedForToolUse

    /**
     * One line per thing a session should warn about: a model not trained for tool use drives the tool loop
     * poorly, and an unloaded one leaves the context window to the catalog's guess.
     */
    public fun warnings(): List<String> =
        listOfNotNull(
            "LM Studio reports `$key` as not trained for tool use; tool calls may fail".takeIf { toolUse() != true },
            (
                "`$key` is not loaded in LM Studio, so its context window is a guess; " +
                    "set providers.lmstudio.load = true to load it at session start"
            ).takeIf { loadedContext() == null },
        )
}

/** One running instance of a model. */
@Serializable
public data class LoadedInstance(
    /** The instance id. */
    public val id: String = "",
    /** What the instance was loaded with. */
    public val config: InstanceConfig = InstanceConfig(),
)

/** What an instance was loaded with. */
@Serializable
public data class InstanceConfig(
    /** The context length actually allocated, which is not necessarily the one asked for. */
    @SerialName("context_length") public val contextLength: Int = 0,
)

/** What a model can do, as the server reports it. */
@Serializable
public data class ModelCapabilities(
    /** Whether the model was trained for tool use. */
    @SerialName("trained_for_tool_use") public val trainedForToolUse: Boolean? = null,
    /** Reasoning toggles, when the model has any. */
    public val reasoning: Reasoning? = null,
)

/** A model's reasoning toggles. */
@Serializable
public data class Reasoning(
    /** Such as `["off", "on"]`. */
    @SerialName("allowed_options") public val allowedOptions: List<String> = emptyList(),
)

/** The answer to `POST /api/v1/models/load`. */
@Serializable
public data class LoadResponse(
    /** The new instance's id. */
    @SerialName("instance_id") public val instanceId: String = "",
    /** `loaded` on success. */
    public val status: String = "",
    /** Present when the request asked for the load config to be echoed. */
    @SerialName("load_config") public val loadConfig: InstanceConfig? = null,
)

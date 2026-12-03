package cox.models

import cox.protocol.CoxJson
import cox.protocol.Effort
import cox.protocol.ProviderModel
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** One built-in model row as data/models/models.json writes it: a provider section's model entry. */
@Serializable
internal data class BuiltinModel(
    val section: String,
    val id: String,
    @SerialName("display_name") val displayName: String? = null,
    @SerialName("context_window") val contextWindow: Int = 0,
    val efforts: List<Effort> = emptyList(),
    @SerialName("reasoning_effort") val reasoningEffort: Boolean? = null,
    val images: Boolean? = null,
) {
    fun toProviderModel(): ProviderModel =
        ProviderModel(id, contextWindow, efforts, displayName, reasoningEffort, images)
}

@Serializable
private class ModelsFile(
    val models: List<BuiltinModel>,
)

@Serializable
private class PricesFile(
    val prices: List<Price>,
)

/**
 * The rows cox ships, parsed once on first use. scripts/models_data.py writes and checks the files, so a file that
 * fails to parse here is a build that should never have passed, and failing loudly is right.
 */
internal object BuiltinData {
    private const val MODELS_FILE = "models.json"
    private const val PRICES_FILE = "prices.json"

    val models: List<BuiltinModel> by lazy {
        CoxJson.decodeFromString<ModelsFile>(ModelData.files.getValue(MODELS_FILE)).models
    }

    val prices: List<Price> by lazy {
        CoxJson.decodeFromString<PricesFile>(ModelData.files.getValue(PRICES_FILE)).prices
    }
}

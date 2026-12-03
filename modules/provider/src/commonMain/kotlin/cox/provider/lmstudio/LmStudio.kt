package cox.provider.lmstudio

import cox.protocol.CoxJson
import cox.protocol.ProviderError
import cox.protocol.ProviderException
import cox.protocol.Transport
import cox.provider.Credentials
import cox.provider.HttpCall
import cox.provider.HttpTransport
import cox.provider.failure
import cox.provider.text
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * LM Studio's native REST API (`/api/v1`): the part cox reads to learn what the server is really running (the
 * loaded context length, whether the model was trained for tool use, whether it is loaded at all) and
 * `models/load` to load it on demand. Chat stays on the Anthropic-compatible `/v1/messages`, because the native
 * chat endpoint takes no custom tool schemas; nothing here streams.
 *
 * LM Studio publishes no spec, so the shapes are written by hand and unknown fields are ignored: a newer server
 * adding fields does not break a session. The native API takes the same token as `/v1/messages`, as a bearer.
 */
public class LmStudio(
    transport: Transport,
    private val apiKey: String?,
    private val http: HttpTransport,
) {
    private val baseUrl = transport.baseUrl.trimEnd('/')
    private val timeoutS = transport.timeoutS

    /** `GET /api/v1/models`. */
    public suspend fun models(): ModelList = send(MODELS_PATH, body = null, ModelList.serializer())

    /**
     * `POST /api/v1/models/load` for [model]. [contextLength] `null` lets the server pick its default. The load
     * config is always asked back: it stands in when the model list does not show the new instance yet.
     */
    public suspend fun load(
        model: String,
        contextLength: Int?,
    ): LoadResponse {
        val body =
            buildJsonObject {
                put("model", model)
                if (contextLength != null) put("context_length", contextLength)
                put("echo_load_config", true)
            }
        return send(LOAD_PATH, body.toString(), LoadResponse.serializer())
    }

    /**
     * What a session needs before it starts: the entry of [model], loaded first when it is not and [load] is set.
     * A model the server does not list is a bad request: the first chat call would fail anyway.
     */
    public suspend fun prepare(
        model: String,
        load: Boolean,
        contextLength: Int?,
    ): Model {
        val entry = listed(model)
        if (!load || entry.loadedContext() != null) return entry
        val loaded = load(model, contextLength)
        // What was allocated is read back, never assumed from the request; the echoed config only fills in when
        // the list lags behind the load.
        val after = listed(model)
        val echoed = loaded.loadConfig
        return if (after.loadedInstances.isEmpty() && echoed != null) {
            after.copy(loadedInstances = listOf(LoadedInstance(loaded.instanceId, echoed)))
        } else {
            after
        }
    }

    private suspend fun listed(model: String): Model =
        models().find(model)
            ?: throw ProviderException(ProviderError.BadRequest("LM Studio at $baseUrl lists no model `$model`"))

    private suspend fun <T> send(
        path: String,
        body: String?,
        shape: DeserializationStrategy<T>,
    ): T {
        val headers = listOfNotNull(apiKey?.let(Credentials::bearer))
        val text =
            http.exchange(HttpCall(baseUrl + path, headers, body, timeoutS)) { reply ->
                if (!reply.ok) throw ProviderException(reply.failure())
                reply.text()
            }
        return try {
            CoxJson.decodeFromString(shape, text)
        } catch (_: SerializationException) {
            throw ProviderException(ProviderError.Parse(WHOLE_BODY))
        }
    }

    private companion object {
        const val MODELS_PATH = "/api/v1/models"
        const val LOAD_PATH = "/api/v1/models/load"

        // The answer is one JSON document, not a stream of frames: there is no later line to point at.
        const val WHOLE_BODY = 1L
    }
}

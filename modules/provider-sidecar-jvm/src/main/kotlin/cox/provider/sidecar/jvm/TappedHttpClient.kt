package cox.provider.sidecar.jvm

import ai.koog.http.client.KoogHttpClient
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlin.reflect.KClass

/**
 * One call's view of a section's HTTP client. The body Koog wrote goes through [patch] on its way out, and every
 * stream frame passes [tap] before Koog decodes it. Closing it leaves the shared client open.
 */
internal class TappedHttpClient(
    private val shared: KoogHttpClient,
    private val patch: (JsonObject) -> JsonObject,
    private val tap: Tap,
) : KoogHttpClient by shared {
    override fun <T : Any, R : Any, O : Any> sse(
        path: String,
        requestBody: T,
        requestBodyType: KClass<T>,
        dataFilter: (String?) -> Boolean,
        decodeStreamingResponse: (String) -> R,
        processStreamingChunk: (R) -> O?,
        parameters: Map<String, String>,
        headers: Map<String, String>,
    ): Flow<O> =
        shared.sse(
            path = path,
            requestBody = patched(requestBody, requestBodyType),
            requestBodyType = requestBodyType,
            dataFilter = dataFilter,
            decodeStreamingResponse = { data ->
                tap.see(data)
                decodeStreamingResponse(data)
            },
            processStreamingChunk = processStreamingChunk,
            parameters = parameters,
            headers = headers,
        )

    override fun close() {
        // The section's client outlives the call.
    }

    // Koog's streaming clients write the body as a JSON string; anything else passes as it is.
    private fun <T : Any> patched(
        body: T,
        type: KClass<T>,
    ): T {
        val json = (body as? String)?.let(::parsed) ?: return body
        return type.java.cast(patch(json).toString())
    }

    private fun parsed(text: String): JsonObject? =
        try {
            Json.parseToJsonElement(text) as? JsonObject
        } catch (_: SerializationException) {
            null
        }
}

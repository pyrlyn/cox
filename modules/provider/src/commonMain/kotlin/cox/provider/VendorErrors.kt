package cox.provider

import cox.protocol.ProviderError
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Maps the error a vendor sends inside a stream to a [ProviderError]. The native wires and the provider sidecar read
 * the same frames, so the reading lives here once; [HttpErrors] does the same for a failed status.
 */
public object VendorErrors {
    // The API's own default for an `invalid_request_error` that carries no message.
    private const val INVALID_REQUEST = "Invalid request"

    /**
     * The failure an Anthropic `error` frame reports. Unlike every other frame it is never a parse failure: an error
     * of a type cox does not know, or of no recognisable shape, still ends the call, as a network error.
     */
    public fun anthropic(body: JsonElement): ProviderError {
        val error = (body as? JsonObject)?.get("error") as? JsonObject
        val type = error?.text("type")
        val message = error?.get("message")
        val text = error?.text("message")
        val readable = message == null || text != null
        return when {
            error == null || !readable -> ProviderError.Network
            type == "overloaded_error" -> ProviderError.Overloaded
            type == "rate_limit_error" -> ProviderError.RateLimited(retryAfter = null)
            type == "invalid_request_error" -> ProviderError.BadRequest(text ?: INVALID_REQUEST)
            type == "authentication_error" -> ProviderError.Auth
            else -> ProviderError.Network
        }
    }

    /** The failure of an OpenAI Responses `error` event, by its [code] and [message]. */
    public fun responses(
        code: String?,
        message: String,
    ): ProviderError {
        val known = code.orEmpty()
        return when {
            "rate_limit" in known -> ProviderError.RateLimited()
            "auth" in known || "api_key" in known -> ProviderError.Auth
            else -> ProviderError.BadRequest(message)
        }
    }

    /** The failure of the `error` member a Chat Completions server puts in a stream frame. */
    public fun chat(error: JsonElement): ProviderError {
        val fields = error as? JsonObject
        val message = fields?.text("message").orEmpty()
        val kind = fields?.text("type").orEmpty()
        val lower = message.lowercase()
        return when {
            "rate limit" in message || "rate_limit" in kind -> ProviderError.RateLimited()
            "auth" in kind || "api key" in lower || "unauthorized" in lower -> ProviderError.Auth
            else -> ProviderError.BadRequest(message)
        }
    }

    private fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
}

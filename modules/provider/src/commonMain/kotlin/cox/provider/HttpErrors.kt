package cox.provider

import cox.protocol.CoxJson
import cox.protocol.ProviderError
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Maps a failed HTTP answer to a [ProviderError]. The Anthropic and the OpenAI families phrase errors differently
 * but mean the same things, so the union lives here once. Every 5xx a gateway is known to send for "try again" is
 * [ProviderError.Overloaded] on every wire.
 */
public object HttpErrors {
    private const val UNAUTHORIZED = 401
    private const val FORBIDDEN = 403
    private const val TOO_MANY_REQUESTS = 429
    private const val BAD_REQUEST = 400
    private const val PAYLOAD_TOO_LARGE = 413

    private const val INTERNAL_ERROR = 500
    private const val BAD_GATEWAY = 502
    private const val UNAVAILABLE = 503
    private const val GATEWAY_TIMEOUT = 504

    // Anthropic's own status for "overloaded".
    private const val OVERLOADED = 529
    private val TRANSIENT = setOf(INTERNAL_ERROR, BAD_GATEWAY, UNAVAILABLE, GATEWAY_TIMEOUT, OVERLOADED)
    private const val SIZE_AND_LIMIT = 2

    /** [retryAfter] is the `retry-after` header in seconds, read before the body was consumed. */
    public fun map(
        status: Int,
        body: String,
        retryAfter: Long?,
    ): ProviderError {
        val message = message(body)
        return when (status) {
            UNAUTHORIZED, FORBIDDEN -> {
                ProviderError.Auth
            }

            TOO_MANY_REQUESTS -> {
                ProviderError.RateLimited(retryAfter)
            }

            in TRANSIENT -> {
                ProviderError.Overloaded
            }

            // A prompt that is too long is a 400 in practice; 413 is for the size of the body itself. Both are
            // read the same way.
            BAD_REQUEST, PAYLOAD_TOO_LARGE -> {
                contextTooLong(message)?.let { (got, max) -> ProviderError.ContextTooLong(max = max, got = got) }
                    ?: ProviderError.BadRequest(message)
            }

            else -> {
                ProviderError.BadRequest(message)
            }
        }
    }

    /**
     * The message of the `{"error": {"message": ...}}` envelope both families use; the raw body when it is
     * anything else, so a proxy's plain-text error is not lost.
     */
    public fun message(body: String): String {
        val parsed =
            try {
                CoxJson.parseToJsonElement(body)
            } catch (_: SerializationException) {
                null
            }
        val error = (parsed as? JsonObject)?.get("error") as? JsonObject
        val message = error?.get("message") as? JsonPrimitive
        return message?.takeIf { it.isString }?.content ?: body
    }

    /**
     * The request size and the limit, in that order, out of a too-long message. Vendors have no fixed schema for
     * it ("too long", "exceeds context length"), so this reads the first two numbers of a message that says
     * either; anything else is not a context error.
     */
    public fun contextTooLong(message: String): Pair<Int, Int>? {
        val lower = message.lowercase()
        if ("too long" !in lower && "exceed" !in lower) return null
        val numbers =
            message
                .split(NOT_A_DIGIT)
                .filter { it.isNotEmpty() }
                .mapNotNull { it.toIntOrNull() }
        return if (numbers.size >= SIZE_AND_LIMIT) numbers[0] to numbers[1] else null
    }

    private val NOT_A_DIGIT = Regex("[^0-9]+")
}

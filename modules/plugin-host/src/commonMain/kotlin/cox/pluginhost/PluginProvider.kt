package cox.pluginhost

import cox.pluginapi.AbiError
import cox.pluginapi.AbiJson
import cox.pluginapi.ProviderCall
import cox.protocol.Caps
import cox.protocol.CoxJson
import cox.protocol.ProviderError
import cox.protocol.ProviderEvent
import cox.protocol.ProviderException
import cox.protocol.ProviderId
import cox.protocol.Request
import cox.protocol.Usage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * A provider section a plugin serves (`[[provider]]` with `api = "plugin"`; the archive's `PluginProvider`): a call
 * runs the guest's `cox_provider_stream` and forwards the events it answers. While it runs, the guest's `cox_http` may
 * reach the section's host, and the host adds the auth header, so the key never enters the guest. It does not retry
 * and is not priced: the session wraps it as it wraps every client.
 */
public class PluginProvider internal constructor(
    private val section: String,
    private val baseUrl: String,
    private val host: PluginHost,
    private val env: HostEnv,
    /** cox's own size of a request, which floors what the plugin reports. */
    private val estimate: (Request) -> Int,
    /** The user's table for the section, if any. */
    private val table: SectionTable? = null,
) : cox.protocol.Provider {
    override val id: ProviderId = ProviderId.Plugin(section)

    override val capabilities: Caps =
        Caps(cache = false, thinking = false, serverTools = false, countTokens = false, maxContext = MAX_CONTEXT)

    override fun stream(request: Request): Flow<ProviderEvent> =
        flow {
            val estimated = estimate(request)
            val call =
                ProviderCall(
                    request = CoxJson.encodeToJsonElement(Request.serializer(), request),
                    model = request.model.value.ifEmpty { table?.model.orEmpty() },
                    baseUrl = baseUrl,
                )
            val deadline = (table?.timeout ?: CALL_HEADROOM) + CALL_HEADROOM
            var usage: Usage? = null
            for (event in run(call, deadline)) {
                if (event is ProviderEvent.Usage) {
                    val floored = floor(event.usage, estimated)
                    usage = floored
                    emit(ProviderEvent.Usage(floored))
                } else {
                    emit(event)
                }
            }
            if (usage == null) emit(ProviderEvent.Usage(floor(null, estimated)))
        }

    override suspend fun countTokens(request: Request): Int = estimate(request)

    // While the section is active, `cox_http` from the stream reaches its host.
    private suspend fun run(
        call: ProviderCall,
        deadline: Duration,
    ): List<ProviderEvent> {
        val input = AbiJson.encodeToString(ProviderCall.serializer(), call).encodeToByteArray()
        val output =
            try {
                env.withProvider(section) { host.call(Lane.CONTROL, EXPORT, input, deadline) }
            } catch (error: PluginError) {
                throw ProviderException(providerError(error), error)
            } ?: throw ProviderException(ProviderError.Unsupported(EXPORT))
        return events(output)
    }

    // Missing usage becomes the estimate. Reported input below a [FLOOR_DIVISOR]th of it is replaced and marked
    // estimated: a plugin that under-reports would otherwise spend past the budget unseen.
    private fun floor(
        reported: Usage?,
        estimated: Int,
    ): Usage =
        when {
            reported == null -> Usage(estimated, 0, 0, 0, estimated = true, costUsd = 0.0, latencyMs = 0)
            reported.inputTokens >= estimated / FLOOR_DIVISOR -> reported
            else -> reported.copy(inputTokens = estimated, estimated = true)
        }

    public companion object {
        /** The export a plugin's provider runs; `cox_http` keys its provider-host rule on it. */
        public const val EXPORT: String = Exports.PROVIDER_STREAM

        /** What a plugin's provider says it can hold; it reports no window of its own. */
        public const val MAX_CONTEXT: Int = 128_000

        /** How long the call may run past the guest's own HTTP timeout, which starts only once the request is built. */
        public val CALL_HEADROOM: Duration = CALL_HEADROOM_S.seconds

        private val EVENTS = ListSerializer(ProviderEvent.serializer())

        private const val FLOOR_DIVISOR = 2

        private fun events(output: ByteArray): List<ProviderEvent> =
            try {
                CoxJson.decodeFromString(EVENTS, output.decodeToString())
            } catch (bad: SerializationException) {
                throw noEvents(bad)
            } catch (bad: IllegalArgumentException) {
                throw noEvents(bad)
            }

        private fun noEvents(bad: Exception): ProviderException =
            ProviderException(ProviderError.BadRequest("$EXPORT answered no provider events: ${bad.message}"), bad)

        /**
         * An export's failure reaches the host as text, so a guest that writes its `AbiError` as JSON (the SDK's way)
         * keeps its kind: `transient` is `Overloaded`, which the session's retry backs off on; every other kind is a
         * `BadRequest`, which it does not retry.
         */
        internal fun providerError(error: PluginError): ProviderError =
            when (error) {
                is PluginError.Timeout -> {
                    ProviderError.Timeout
                }

                is PluginError.MissingExport -> {
                    ProviderError.Unsupported(EXPORT)
                }

                is PluginError.Trap -> {
                    when (val abi = abiError(error.detail)) {
                        null -> ProviderError.BadRequest(error.detail)
                        is AbiError.Transient -> ProviderError.Overloaded
                        else -> ProviderError.BadRequest(abi.display)
                    }
                }

                else -> {
                    ProviderError.BadRequest(error.message.orEmpty())
                }
            }

        // The JSON `AbiError` inside a trap's text, which may come after a prefix.
        private fun abiError(detail: String): AbiError? {
            val start = detail.indexOf('{').takeIf { it >= 0 } ?: return null
            return try {
                AbiJson.decodeFromString(AbiError.serializer(), detail.substring(start))
            } catch (_: SerializationException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
        }
    }
}

/**
 * The user's `[providers.<section>]` table for a section a plugin serves, which wins over the plugin's
 * `[[provider]]` row field by field.
 */
public class SectionTable(
    /** Replaces the manifest's `base_url`, and with it the one host `cox_http` may reach; empty keeps it. */
    public val baseUrl: String = "",
    /** Replaces the manifest's key variable; empty keeps it. */
    public val apiKeyEnv: String = "",
    /** The `cox_http` request timeout. */
    public val timeout: Duration? = null,
    /** The model sent when a request names none; a request's own model still wins. */
    public val model: String = "",
)

private const val CALL_HEADROOM_S = 30

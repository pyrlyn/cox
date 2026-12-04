package cox.provider.sidecar.jvm

import ai.koog.http.client.KoogHttpClientException
import ai.koog.prompt.streaming.IncompleteStreamException
import cox.protocol.ProviderError
import cox.provider.HttpErrors
import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.network.sockets.SocketTimeoutException
import io.ktor.client.plugins.HttpRequestTimeoutException
import java.io.IOException
import java.net.http.HttpTimeoutException

/** The [ProviderError] a failed call is, from what the tap saw first, then from Koog's exception and its causes. */
internal object Failures {
    fun of(
        failure: Throwable,
        tap: Tap,
    ): ProviderError =
        tap.failure ?: generateSequence(failure) { it.cause }.firstNotNullOfOrNull(::known) ?: ProviderError.Network

    private fun known(cause: Throwable): ProviderError? =
        when (cause) {
            // The status and the body are all Koog keeps of a failed response; `retry-after` is lost.
            is KoogHttpClientException -> {
                cause.statusCode?.let { HttpErrors.map(it, cause.errorBody.orEmpty(), null) }
            }

            is HttpRequestTimeoutException, is HttpTimeoutException -> {
                ProviderError.Timeout
            }

            is SocketTimeoutException, is ConnectTimeoutException -> {
                ProviderError.Timeout
            }

            is IncompleteStreamException, is IOException -> {
                ProviderError.Network
            }

            else -> {
                null
            }
        }
}

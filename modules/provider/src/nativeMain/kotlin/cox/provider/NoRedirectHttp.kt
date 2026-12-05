package cox.provider

import http.HttpBody
import http.HttpClient
import http.HttpException
import http.HttpHead
import http.HttpRequest
import http.HttpResponse
import http.HttpSettings
import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.network.sockets.SocketTimeoutException
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpMethod
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import io.ktor.client.HttpClient as Ktor

/**
 * A kit [HttpClient] that hands a redirect back as the reply instead of following it, for `cox_http`: a plugin's URL
 * is checked against its allow-list once, and a redirect followed under that check would reach a host nobody checked.
 * The kit's Ktor client always follows (a gap of the kit), so this one is cox's own, on the same Ktor and the engine
 * the kit links in. It streams only, as [KitTransport] calls it.
 */
internal class NoRedirectHttp(
    settings: HttpSettings,
) : HttpClient {
    private val client =
        Ktor {
            expectSuccess = false
            followRedirects = false
            install(HttpTimeout) {
                connectTimeoutMillis = settings.connectTimeoutMs
                requestTimeoutMillis = settings.requestTimeoutMs
                socketTimeoutMillis = settings.socketTimeoutMs
            }
        }

    override suspend fun post(req: HttpRequest): HttpResponse =
        streamPost(req) { head, body ->
            val buffer = ByteArray(CHUNK)
            var all = ByteArray(0)
            while (true) {
                val count = body.read(buffer)
                if (count < 0) break
                all += buffer.copyOf(count)
            }
            HttpResponse(head.status, all)
        }

    override suspend fun <T> stream(
        req: HttpRequest,
        handle: suspend (HttpHead, HttpBody) -> T,
    ): T = streamed(req, HttpMethod.Get, handle)

    override suspend fun <T> streamPost(
        req: HttpRequest,
        handle: suspend (HttpHead, HttpBody) -> T,
    ): T = streamed(req, HttpMethod.Post, handle)

    override fun close(): Unit = client.close()

    private suspend fun <T> streamed(
        req: HttpRequest,
        verb: HttpMethod,
        handle: suspend (HttpHead, HttpBody) -> T,
    ): T {
        val statement =
            client.prepareRequest(req.url) {
                method = verb
                // Raw headers: Ktor must not merge or re-case what the caller set.
                req.headers.forEach { (name, value) -> headers.append(name, value) }
                if (verb == HttpMethod.Post) setBody(req.body)
            }
        var handled = false
        val outcome =
            runCatching {
                statement.execute { reply ->
                    val headers = reply.headers.entries().flatMap { (name, values) -> values.map { name to it } }
                    val channel = reply.bodyAsChannel()
                    handled = true
                    handle(
                        HttpHead(reply.status.value, headers),
                        HttpBody { buffer -> mapped(req) { channel.readAvailable(buffer, 0, buffer.size) } },
                    )
                }
            }
        val failure = outcome.exceptionOrNull() ?: return outcome.getOrThrow()
        // What the handler threw is the caller's own; only a failure before the reply is the transport's.
        throw if (handled || failure is CancellationException) failure else kind(req, failure)
    }

    private companion object {
        const val CHUNK = 16 * 1024

        suspend fun <T> mapped(
            req: HttpRequest,
            call: suspend () -> T,
        ): T {
            val outcome = runCatching { call() }
            val failure = outcome.exceptionOrNull() ?: return outcome.getOrThrow()
            throw if (failure is CancellationException) failure else kind(req, failure)
        }

        // The kit's mapping of Ktor's failures, so `KitTransport` reads both clients alike.
        fun kind(
            req: HttpRequest,
            failure: Throwable,
        ): HttpException =
            when (failure) {
                is HttpException -> failure
                is HttpRequestTimeoutException -> HttpException(HttpException.Kind.RequestTimeout, "request timeout: ${req.url}", failure)
                is ConnectTimeoutException -> HttpException(HttpException.Kind.ConnectTimeout, "connect timeout: ${req.url}", failure)
                is SocketTimeoutException -> HttpException(HttpException.Kind.SocketTimeout, "socket timeout: ${req.url}", failure)
                else -> HttpException(HttpException.Kind.Io, "${req.url}: ${failure.message}", failure)
            }
    }
}

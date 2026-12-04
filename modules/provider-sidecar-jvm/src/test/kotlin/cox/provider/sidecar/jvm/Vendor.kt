package cox.provider.sidecar.jvm

import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.net.InetAddress
import java.net.InetSocketAddress

/**
 * A vendor on the loopback address that answers every request with one recorded response and keeps what it was
 * sent. Koog runs over its real HTTP engine against it; nothing leaves the machine.
 */
internal class Vendor(
    private val answer: String,
    private val status: Int = OK,
) : AutoCloseable {
    @Volatile
    var body: JsonObject = JsonObject(emptyMap())
        private set

    @Volatile
    var headers: Map<String, String> = emptyMap()
        private set

    @Volatile
    var path: String = ""
        private set

    private val server =
        HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
            createContext("/") { exchange ->
                path = exchange.requestURI.path
                headers = exchange.requestHeaders.entries.associate { it.key.lowercase() to it.value.joinToString(",") }
                body = Json.parseToJsonElement(exchange.requestBody.readBytes().decodeToString()) as JsonObject
                val bytes = answer.encodeToByteArray()
                val type = if (status == OK) "text/event-stream" else "application/json"
                exchange.responseHeaders.add("Content-Type", type)
                exchange.sendResponseHeaders(status, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
            start()
        }

    /** The base URL a section points at, ending in the API version as cox's built-in sections do. */
    fun baseUrl(version: String = "/v1"): String = "http://127.0.0.1:${server.address.port}$version"

    override fun close() {
        server.stop(0)
    }

    private companion object {
        const val OK = 200
    }
}

package cox.telemetry

import cox.provider.HttpCall
import cox.provider.HttpReply
import cox.provider.HttpTransport
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** A collector with no socket: it keeps what it was sent and answers each request with the status [answer] gives. */
internal class FakeCollector(
    private val answer: suspend (request: Int) -> Int = { 200 },
) : HttpTransport {
    val calls = mutableListOf<HttpCall>()

    override suspend fun <T> exchange(
        call: HttpCall,
        read: suspend (HttpReply) -> T,
    ): T {
        calls += call
        return read(HttpReply(answer(calls.size), emptyMap(), emptyFlow()))
    }

    /** The spans of every request, in the order they came. */
    fun spans(): List<JsonObject> = calls.flatMap { spansOf(it.body.orEmpty()) }
}

internal fun spansOf(body: String): List<JsonObject> =
    Json
        .parseToJsonElement(body)
        .jsonObject
        .getValue("resourceSpans")
        .jsonArray
        .flatMap { it.jsonObject.getValue("scopeSpans").jsonArray }
        .flatMap { it.jsonObject.getValue("spans").jsonArray }
        .map { it.jsonObject }

/** The attributes of a span or a resource, each as the text of its one value. */
internal fun JsonObject.attributes(): Map<String, String> =
    getValue("attributes").jsonArray.map { it.jsonObject }.associate { it.text("key") to only(it.getValue("value")) }

internal fun JsonObject.text(key: String): String = getValue(key).jsonPrimitive.content

private fun only(value: JsonElement): String =
    value.jsonObject.values
        .single()
        .jsonPrimitive.content

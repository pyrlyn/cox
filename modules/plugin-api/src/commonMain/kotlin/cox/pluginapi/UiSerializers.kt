package cox.pluginapi

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

private const val PAIR_SIZE = 2

private val lines = ListSerializer(ListSerializer(Span.serializer()))
private val rowList = ListSerializer(KeyValueRowSerializer)

/** The wire form of [Widget]: serde's externally tagged enum, which the generated serializers cannot write. */
internal object WidgetSerializer : KSerializer<Widget> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("cox.pluginapi.Widget")

    override fun serialize(
        encoder: Encoder,
        value: Widget,
    ) {
        val (tag, payload) = tagged(encoder.asJson().json, value)
        encoder.asJson().encodeJsonElement(JsonObject(mapOf(tag to payload)))
    }

    private fun tagged(
        json: Json,
        value: Widget,
    ): Pair<String, JsonElement> =
        when (value) {
            is Widget.Text -> "text" to json.encodeToJsonElement(lines, value.lines)
            is Widget.SelectList -> "list" to json.encodeToJsonElement(Widget.SelectList.serializer(), value)
            is Widget.Table -> "table" to json.encodeToJsonElement(Widget.Table.serializer(), value)
            is Widget.KeyValue -> "key_value" to json.encodeToJsonElement(rowList, value.rows)
            is Widget.Gauge -> "gauge" to json.encodeToJsonElement(Widget.Gauge.serializer(), value)
            is Widget.Stack -> "stack" to json.encodeToJsonElement(Widget.Stack.serializer(), value)
            is Widget.Image -> "image" to json.encodeToJsonElement(Widget.Image.serializer(), value)
            is Widget.Block -> "block" to json.encodeToJsonElement(Widget.Block.serializer(), value)
        }

    override fun deserialize(decoder: Decoder): Widget {
        val tree = decoder.asJson().decodeJsonElement()
        val entry =
            (tree as? JsonObject)?.entries?.singleOrNull()
                ?: throw SerializationException("a widget is an object with exactly one key")
        return untagged(decoder.asJson().json, entry.key, entry.value)
    }

    private fun untagged(
        json: Json,
        tag: String,
        payload: JsonElement,
    ): Widget =
        when (tag) {
            "text" -> Widget.Text(json.decodeFromJsonElement(lines, payload))
            "list" -> json.decodeFromJsonElement(Widget.SelectList.serializer(), payload)
            "table" -> json.decodeFromJsonElement(Widget.Table.serializer(), payload)
            "key_value" -> Widget.KeyValue(json.decodeFromJsonElement(rowList, payload))
            "gauge" -> json.decodeFromJsonElement(Widget.Gauge.serializer(), payload)
            "stack" -> json.decodeFromJsonElement(Widget.Stack.serializer(), payload)
            "image" -> json.decodeFromJsonElement(Widget.Image.serializer(), payload)
            "block" -> json.decodeFromJsonElement(Widget.Block.serializer(), payload)
            else -> throw SerializationException("unknown widget `$tag`")
        }
}

/** `(Span, Vec<Span>)`: a two-element array, as serde writes a tuple. */
internal object KeyValueRowSerializer : KSerializer<KeyValueRow> {
    private val spans = ListSerializer(Span.serializer())

    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("cox.pluginapi.KeyValueRow")

    override fun serialize(
        encoder: Encoder,
        value: KeyValueRow,
    ) {
        val json = encoder.asJson().json
        encoder.asJson().encodeJsonElement(
            JsonArray(
                listOf(
                    json.encodeToJsonElement(Span.serializer(), value.key),
                    json.encodeToJsonElement(spans, value.values),
                ),
            ),
        )
    }

    override fun deserialize(decoder: Decoder): KeyValueRow {
        val pair = decoder.asJson().decodeJsonElement().jsonArray
        if (pair.size != PAIR_SIZE) throw SerializationException("a key/value row is [key, values]")
        val json = decoder.asJson().json
        return KeyValueRow(
            json.decodeFromJsonElement(Span.serializer(), pair[0]),
            json.decodeFromJsonElement(spans, pair[1]),
        )
    }
}

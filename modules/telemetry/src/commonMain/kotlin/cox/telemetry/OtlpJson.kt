package cox.telemetry

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * The body of an OTLP/HTTP trace export in its JSON encoding (an `ExportTraceServiceRequest`): ids in hex, enums as
 * numbers, 64-bit integers as strings. Every collector that takes the protobuf body takes this one.
 */
internal object OtlpJson {
    private const val SCOPE = "cox"
    private const val STATUS_ERROR = 2

    fun traces(
        resource: Map<String, String>,
        spans: List<Span>,
    ): String =
        buildJsonObject {
            putJsonArray("resourceSpans") {
                addJsonObject {
                    putJsonObject("resource") { attributes(resource.mapValues { SpanValue.text(it.value) }) }
                    putJsonArray("scopeSpans") {
                        addJsonObject {
                            putJsonObject("scope") {
                                put("name", SCOPE)
                                put("version", COX_VERSION)
                            }
                            putJsonArray("spans") { spans.forEach { add(span(it)) } }
                        }
                    }
                }
            }
        }.toString()

    private fun span(span: Span): JsonObject =
        buildJsonObject {
            put("traceId", span.trace)
            put("spanId", span.id)
            span.parent?.let { put("parentSpanId", it) }
            put("name", span.name)
            put("kind", span.kind.code)
            put("startTimeUnixNano", span.startNanos.toString())
            put("endTimeUnixNano", span.endNanos.toString())
            attributes(span.attributes)
            if (span.failed) putJsonObject("status") { put("code", STATUS_ERROR) }
        }

    private fun JsonObjectBuilder.attributes(values: Map<String, JsonObject>) {
        putJsonArray("attributes") {
            values.forEach { (key, value) ->
                addJsonObject {
                    put("key", key)
                    put("value", value)
                }
            }
        }
    }
}

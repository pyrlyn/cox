package cox.telemetry

import kotlinx.serialization.json.JsonObject

/** A span that has started and is still gathering its attributes. */
internal class OpenSpan(
    val parent: String?,
    val name: String,
    val kind: SpanKind,
    val start: Long,
    val attributes: MutableMap<String, JsonObject>,
) {
    val id: String = SpanIds.span()
    var failed: Boolean = false
        private set

    fun fail(type: String) {
        failed = true
        attributes["error.type"] = SpanValue.text(type)
    }
}

/** One trace: opens its spans on the clock [now] and hands each to [out] when it closes. */
internal class Tracer(
    private val now: () -> Long,
    private val out: (Span) -> Unit,
) {
    private val trace = SpanIds.trace()

    fun open(
        name: String,
        parent: OpenSpan?,
        attributes: Map<String, JsonObject>,
        kind: SpanKind = SpanKind.INTERNAL,
    ): OpenSpan = OpenSpan(parent?.id, name, kind, now(), LinkedHashMap(attributes))

    fun close(span: OpenSpan) {
        // The wall clock can be set back while a call runs; a span must not end before it starts.
        val end = now().coerceAtLeast(span.start)
        out(Span(trace, span.id, span.parent, span.name, span.kind, span.start, end, span.attributes, span.failed))
    }
}

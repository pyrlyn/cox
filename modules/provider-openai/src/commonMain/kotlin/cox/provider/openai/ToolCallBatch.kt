package cox.provider.openai

import cox.protocol.CallId
import cox.protocol.ProviderError
import cox.protocol.ProviderEvent
import cox.protocol.ProviderException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * The tool calls of one Chat answer, accumulated across deltas. Chat interleaves parallel calls by wire index and
 * splits each call's arguments over many chunks, but an input delta names no call, so nothing is emitted until the
 * batch ends; then each call comes out whole, one ending before the next starts.
 */
internal class ToolCallBatch {
    private class Call(
        // Minted when the index first appears; the request builder sends it back as `tool_call_id`.
        val id: CallId = CallId.new(),
        var name: String = "",
        val arguments: StringBuilder = StringBuilder(),
        // Tells calls apart on a server that omits `index`.
        var wireId: String? = null,
        // The last one sent wins.
        var signature: String? = null,
    )

    private val calls = mutableListOf<Call>()

    /** Takes one `delta.tool_calls[i]` chunk of frame [frame]. */
    fun add(
        chunk: JsonElement,
        frame: Long,
    ) {
        val fields = chunk.obj() ?: EMPTY
        val wireId = fields.string("id")?.takeIf { it.isNotEmpty() }
        val index = fields.count("index") ?: implicitIndex(wireId)
        // A server's index is untrusted: one far past the calls seen so far would make this allocate without bound.
        if (index >= MAX_CALLS) throw ProviderException(ProviderError.Parse(frame))
        while (calls.size <= index) calls += Call()
        val call = calls[index.toInt()]
        wireId?.let { call.wireId = it }
        thoughtSignature(fields)?.let { call.signature = it }
        val function = fields["function"].obj()
        // Some servers resend the name on later chunks.
        function?.string("name")?.takeIf { it.isNotEmpty() }?.let { call.name = it }
        function?.string("arguments")?.let { call.arguments.append(it) }
    }

    /**
     * Emits the batch in index order, each call as start, its signature, its input, end, and empties it. A call
     * that never got a name has no tool to run and is dropped.
     */
    fun flush(events: MutableList<ProviderEvent>) {
        for (call in calls.filter { it.name.isNotEmpty() }) {
            events += ProviderEvent.ToolUseStart(call.id, call.name)
            call.signature?.let { events += ProviderEvent.ToolUseSignature(it) }
            if (call.arguments.isNotEmpty()) events += ProviderEvent.ToolUseInputDelta(call.arguments.toString())
            events += ProviderEvent.ToolUseEnd
        }
        calls.clear()
    }

    // Without an index a chunk continues the current call, unless a new wire id says it opens another; otherwise
    // parallel calls would merge into one.
    private fun implicitIndex(wireId: String?): Long {
        val last = maxOf(calls.size - 1, 0)
        val opensNew = wireId != null && calls.getOrNull(last)?.let { it.wireId != wireId } == true
        return (if (opensNew) last + 1 else last).toLong()
    }

    private companion object {
        val EMPTY = JsonObject(emptyMap())

        // Far more calls than any model sends in one answer.
        const val MAX_CALLS = 1024L
    }
}

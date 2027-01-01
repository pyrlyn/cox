package cox.core

import cox.protocol.ArchiveId
import cox.protocol.Risk
import cox.protocol.ToolCall
import cox.protocol.contentDigest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * The read-only results the model saw in the last [window] provider calls. The same call with the same output is
 * shown as a pointer to the earlier result instead of a second copy. The output decides, not the lack of a write: a
 * file changed behind cox's back has another digest. A window of 0 turns this off.
 */
internal class Dedup(
    private val window: Int,
) {
    private data class Key(
        val tool: String,
        val input: JsonElement,
    )

    private class Seen(
        val id: ArchiveId,
        val round: Int,
        val subject: String,
        val digest: String,
    )

    private val seen = HashMap<Key, Seen>()

    /**
     * The pointer that stands for [output] of [call] in provider call [round], or null when the model has to see it;
     * then it is remembered under its archive row [id].
     */
    fun observe(
        call: ToolCall,
        id: ArchiveId,
        round: Int,
        output: String,
    ): String? {
        if (window <= 0) return null
        // JSON objects compare by content here, so the order of the keys does not matter.
        val key = Key(call.name, call.input)
        val bytes = output.encodeToByteArray()
        val digest = contentDigest(bytes)
        val earlier = seen[key]?.takeIf { it.digest == digest && round - it.round < window }
        if (earlier == null) seen[key] = Seen(id, round, call.subject, digest)
        // A short output is cheaper to repeat than to point at.
        return earlier?.let(::pointer)?.takeIf { it.encodeToByteArray().size < bytes.size }
    }

    /** Forgets what [call] may change: a write its subject, a command everything. */
    fun invalidate(call: ToolCall) {
        when (call.risk) {
            Risk.READ_ONLY -> {}

            Risk.WRITE -> {
                seen.values.removeAll { overlaps(it.subject, call.subject) }
            }

            Risk.EXEC, Risk.DESTRUCTIVE -> {
                clear()
            }
        }
    }

    /** Forgets everything: after a rewind the model no longer has the results a pointer would name. */
    fun clear() {
        seen.clear()
    }

    private fun pointer(earlier: Seen): String =
        "unchanged since turn ${earlier.round}, see #${earlier.id} (expand to re-show)"

    private fun overlaps(
        a: String,
        b: String,
    ): Boolean = a.isNotEmpty() && b.isNotEmpty() && (a.startsWith(b) || b.startsWith(a))
}

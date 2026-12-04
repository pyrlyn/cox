package cox.app

import cox.protocol.ArchiveId
import cox.protocol.SessionId
import kotlinx.serialization.json.JsonElement

/**
 * One open session as the server drives it: the archive's `LiveSession`, whose timeline fold and controller come
 * with the terminal UI (K6). Payloads are the FFI's JSON until their types are ported. A refusal is an
 * [AppException], whose text the client sees.
 */
public interface LiveSession {
    public val id: SessionId

    /** What opening it warned about, shown once. */
    public val warnings: List<String>

    /** The session's plugin panes. */
    public val plugins: PluginSurface

    /** The timeline's blocks as they stand. */
    public fun snapshot(): List<JsonElement>

    /**
     * The patches folded since the last pull, coalesced, waiting for at least one; null once the session ended and
     * everything was pulled. Cancelling a pull loses nothing: the next one gets it.
     */
    public suspend fun nextPatches(): List<JsonElement>?

    /** Runs [intent]; a fork or handoff answers with its child, already open. */
    public suspend fun send(intent: JsonElement): LiveSession?

    /** An archived output in full. */
    public suspend fun output(archive: ArchiveId): String

    public fun complete(
        token: String,
        limit: Int,
    ): List<JsonElement>

    public suspend fun changes(): JsonElement

    public fun plan(): List<JsonElement>

    /** Stops its turns and kills what they detached; the stream ends once what is queued was pulled. */
    public fun end()
}

/** A session's plugin canvases and actions. */
public interface PluginSurface {
    /** The next canvas update, waiting for one; null when none will come. Cancelling a pull loses nothing. */
    public suspend fun nextCanvas(): JsonElement?

    /** Whether the plugins granted the command [id] names. */
    public fun action(id: String): Boolean

    public fun canvases(): List<JsonElement>

    public fun show(
        plugin: String,
        widthPt: UInt,
        heightPt: UInt,
    )

    public fun hide(plugin: String)

    /** The composer's attachment for a click on [frame], if any. */
    public suspend fun select(
        plugin: String,
        frame: String,
        value: String,
    ): JsonElement?
}

/** A session with no plugins loaded: nothing to show, no command granted. */
public object NoPlugins : PluginSurface {
    override suspend fun nextCanvas(): JsonElement? = null

    override fun action(id: String): Boolean = false

    override fun canvases(): List<JsonElement> = emptyList()

    override fun show(
        plugin: String,
        widthPt: UInt,
        heightPt: UInt,
    ) {
        // No plugin draws, so there is no canvas to size.
    }

    override fun hide(plugin: String) {
        // Nothing was shown.
    }

    override suspend fun select(
        plugin: String,
        frame: String,
        value: String,
    ): JsonElement? = null
}

/** What opening, resuming or driving a session can fail with; its message is what the client is shown. */
public class AppException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause) {
    public companion object {
        /** The archive's `AppError::NotOpen`. */
        public fun notOpen(session: SessionId): AppException = AppException("session $session is not open here")
    }
}

package cox.app

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.serialization.json.JsonElement

/** What the app asks the platform for. Plain Kotlin, so a test implements it in memory. */
public interface Host {
    /** A new inbox item arrived; [badge] is the count that blocks a turn. */
    public fun notify(
        item: JsonElement,
        badge: UInt,
    )

    /** The badge fell with no new item to carry it. */
    public fun badge(badge: UInt)

    /** An MCP server's login page, or a link the person asked to follow. */
    public fun openUrl(url: String)

    /** A plugin's desktop notice; true when posted, false leaves the session to show it in the transcript. */
    public fun pluginNotice(alert: JsonElement): Boolean = false

    /** The stored secret for a provider section (`anthropic`, `openai`, a `[providers.<name>]`). */
    public fun secret(section: String): String?
}

/**
 * The app server's [Host]: platform calls become notifications for the client. Unbounded, because the inbox is rare
 * enough; the patch stream is what can be large, and it is bounded elsewhere.
 */
public class ServerHost private constructor(
    private val events: SendChannel<ServerEvent>,
) : Host {
    override fun notify(
        item: JsonElement,
        badge: UInt,
    ) {
        push(ServerEvent.Inbox(item, badge))
    }

    override fun badge(badge: UInt) {
        push(ServerEvent.Badge(badge))
    }

    /** The client opens it only after the user confirms, and only `http(s)`. */
    override fun openUrl(url: String) {
        push(ServerEvent.OpenUrl(url))
    }

    /** The client posts it; true, since a remote session has no frontmost state of its own to consult. */
    override fun pluginNotice(alert: JsonElement): Boolean {
        push(ServerEvent.PluginNotice(alert))
        return true
    }

    /** Never: a key does not cross the wire in either direction. */
    override fun secret(section: String): String? = null

    // The client is gone once the receiver is; nothing is left to tell.
    private fun push(event: ServerEvent) {
        events.trySend(event)
    }

    public companion object {
        /** The host and the events it pushes, for [serve]. */
        public fun channel(): Pair<ServerHost, ReceiveChannel<ServerEvent>> {
            val events = Channel<ServerEvent>(Channel.UNLIMITED)
            return ServerHost(events) to events
        }
    }
}

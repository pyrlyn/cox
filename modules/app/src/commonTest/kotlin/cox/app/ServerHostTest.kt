package cox.app

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The server's host, from the archive's `server.rs`. */
class ServerHostTest {
    /** Ported from `server_host_sends_a_plugin_notice_to_the_client`. */
    @Test
    fun serverHostSendsAPluginNoticeToTheClient() {
        val (host, events) = ServerHost.channel()
        val alert = JsonObject(mapOf("plugin" to JsonPrimitive("clock"), "title" to JsonPrimitive("Break")))
        assertTrue(host.pluginNotice(alert))
        assertEquals(ServerEvent.PluginNotice(alert), events.tryReceive().getOrNull())
    }

    /** Ported from `server_host_turns_platform_calls_into_notifications`. */
    @Test
    fun serverHostTurnsPlatformCallsIntoNotifications() {
        val (host, events) = ServerHost.channel()
        host.badge(BADGE)
        host.openUrl("https://example.com/")
        val item = JsonObject(mapOf("seq" to JsonPrimitive(1)))
        host.notify(item, BADGE)
        assertEquals(ServerEvent.Badge(BADGE), events.tryReceive().getOrNull())
        assertEquals(ServerEvent.OpenUrl("https://example.com/"), events.tryReceive().getOrNull())
        assertEquals(ServerEvent.Inbox(item, BADGE), events.tryReceive().getOrNull())
        assertNull(host.secret("anthropic"))
    }

    @Test
    fun aGoneClientLosesNothingButTheEvent() {
        val (host, events) = ServerHost.channel()
        events.cancel()
        host.badge(BADGE)
        assertNull(events.tryReceive().getOrNull())
    }

    private companion object {
        const val BADGE: UInt = 2u
    }
}

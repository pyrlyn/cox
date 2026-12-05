package cox.pluginhost

import cox.pluginapi.DesktopNotice
import cox.pluginapi.MAX_NOTICE_ACTIONS
import cox.pluginapi.NoticeLevel
import cox.pluginapi.Surface
import cox.protocol.Level
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

/** The archive's `hostfn.rs` tests of the functions that stay inside the host, reply for reply. */
class HostEnvTest {
    private val clock = TestTimeSource()

    private fun env(
        vararg granted: String,
        surface: Surface = Surface.Terminal,
        kv: PluginKv? = ScratchKv(),
        log: PluginLog? = null,
    ) = HostEnv("t", surface, granted.toSet(), HostServices(kv = kv), log, clock)

    private fun desktop(env: HostEnv): MutableList<DesktopNotice> =
        mutableListOf<DesktopNotice>().also { got -> env.bindDesktopSink { got += it } }

    @Test
    fun desktopNotifyOnTheTerminalIsNotOnThisSurfaceAndOnTheDesktopNeedsItsGrant() {
        val notice = """{"level":"info","title":"hello"}"""
        val onTerminal = env("desktop.notify")
        val terminal = onTerminal.reply("cox_desktop_notify", "cox_command", notice, HostFunctions.DESKTOP_MODULE)
        val ungranted = env(surface = Surface.Desktop)
        val got = desktop(ungranted)

        assertEquals("""{"Err":{"kind":"not_on_this_surface","surface":"terminal"}}""", terminal)
        assertEquals(
            Replies.notGranted("desktop.notify"),
            ungranted.reply("cox_desktop_notify", "cox_command", notice, HostFunctions.DESKTOP_MODULE),
        )
        assertTrue(got.isEmpty())
    }

    @Test
    fun aDesktopNoticeIsCleanedCappedTrimmedHeldUntilBoundAndOnePerTenSeconds() {
        val env = env("desktop.notify", surface = Surface.Desktop)
        val actions = listOf("one", "two", "three").joinToString(",") { """{"label":"$it","command":"$it"}""" }
        val notice = """{"level":"security","title":"\u001b[2Jdone\u202e","body":"b","actions":[$actions]}"""

        fun post(text: String) = env.reply("cox_desktop_notify", "cox_command", text, HostFunctions.DESKTOP_MODULE)

        assertEquals(Replies.OK_NULL, post(notice))
        assertEquals(Replies.failed("one desktop notice per 10 seconds"), post(notice))
        val got = desktop(env)
        clock += 10.seconds
        assertEquals(Replies.OK_NULL, post("""{"level":"info","title":"later"}"""))

        assertEquals(listOf("done", "later"), got.map { it.title })
        assertEquals(NoticeLevel.Warn, got[0].level)
        assertEquals(MAX_NOTICE_ACTIONS, got[0].actions.size)
    }

    @Test
    fun notifyCannotRaiseTheLevelAndIsRefusedInARender() {
        val env = env()
        for (level in listOf("security", "budget", "warn")) {
            val reply = env.reply("cox_notify", "cox_command", """{"level":"$level","text":"\u001b[2Jpwned"}""")
            assertEquals(Replies.OK_NULL, reply, level)
        }
        env.reply("cox_notify", "cox_command", """{"level":"info","text":"hi"}""")

        assertEquals(List(3) { Level.WARN to "pwned" } + (Level.INFO to "hi"), env.takeNotices())
        assertEquals(
            Replies.NOT_IN_THIS_CONTEXT,
            env.reply("cox_notify", "cox_render", """{"level":"info","text":"x"}"""),
        )
        assertTrue(env.takeNotices().isEmpty())
    }

    @Test
    fun sixteenNoticesWaitAndTheSeventeenthIsRefused() {
        val env = env()
        repeat(16) { assertEquals(Replies.OK_NULL, env.reply("cox_notify", "cox_command", """{"text":"n"}""")) }

        assertEquals(Replies.failed("too many notices"), env.reply("cox_notify", "cox_command", """{"text":"n"}"""))
        assertEquals(List(16) { Level.WARN to "n" }, env.takeNotices())
    }

    @Test
    fun kvIsDeniedWithoutItsGrantAndRoundTripsWithIt() {
        val store = ScratchKv()
        val put = """{"key":"turns","value":{"b":1,"a":[{"d":2,"c":3}]}}"""
        val ungranted = env("context", kv = store)
        val granted = env("kv", kv = store)

        assertEquals(Replies.notGranted("kv"), ungranted.reply("cox_kv_put", "cox_command", put))
        assertTrue(store.values.isEmpty(), "a refused put wrote")
        assertEquals(Replies.OK_NULL, granted.reply("cox_kv_put", "cox_command", put))
        // Stored and answered as serde_json wrote a `Value`: compact, keys in byte order at every depth.
        assertEquals("""{"a":[{"c":3,"d":2}],"b":1}""", store.values.getValue("t" to "turns").decodeToString())
        assertEquals("""{"Ok":{"a":[{"c":3,"d":2}],"b":1}}""", granted.reply("cox_kv_get", "cox_command", "\"turns\""))
        assertEquals(Replies.NOT_IN_THIS_CONTEXT, granted.reply("cox_kv_get", "cox_render", "\"turns\""))
        assertEquals(Replies.OK_NULL, granted.reply("cox_kv_delete", "cox_command", "\"turns\""))
        assertEquals(Replies.OK_NULL, granted.reply("cox_kv_get", "cox_command", "\"turns\""))
        assertEquals(Replies.notGranted("kv"), env("kv", kv = null).reply("cox_kv_get", "cox_command", "\"turns\""))
    }

    @Test
    fun kvKeysValuesAndThePluginAreCappedAsTheArchiveCappedThem() {
        val store = ScratchKv()
        val env = env("kv", kv = store)
        val chunk = "\"${"a".repeat(PluginKv.VALUE_LIMIT - 2)}\""

        fun put(
            key: String,
            value: String,
        ) = env.reply("cox_kv_put", "cox_command", """{"key":"$key","value":$value}""")

        assertEquals(Replies.tooLarge(KvFunctions.MAX_KEY_BYTES), put("k".repeat(KvFunctions.MAX_KEY_BYTES + 1), "1"))
        assertEquals(Replies.tooLarge(PluginKv.VALUE_LIMIT), put("big", "\"${"a".repeat(PluginKv.VALUE_LIMIT)}\""))
        repeat(PluginKv.PLUGIN_LIMIT / PluginKv.VALUE_LIMIT) { assertEquals(Replies.OK_NULL, put("k$it", chunk)) }
        assertEquals(Replies.tooLarge(PluginKv.PLUGIN_LIMIT), put("one-more", "1"))
        assertEquals(Replies.OK_NULL, put("k0", chunk))
        store.values["t" to "bad"] = byteArrayOf(0x7b)
        assertEquals(Replies.failed("the stored value is not JSON"), env.reply("cox_kv_get", "cox_command", "\"bad\""))
    }

    @Test
    fun theCanvasExportsAndContextAreRenderContexts() {
        val store = ScratchKv()
        val env = env("kv", "context", kv = store)
        for (export in listOf("cox_canvas", "cox_canvas_select")) {
            assertEquals(
                Replies.NOT_IN_THIS_CONTEXT,
                env.reply("cox_kv_put", export, """{"key":"k","value":1}"""),
                export,
            )
            assertEquals(
                Replies.NOT_IN_THIS_CONTEXT,
                env.reply("cox_notify", export, """{"level":"info","text":"hi"}"""),
            )
            assertTrue(env.reply("cox_context", export, "null").startsWith("""{"Ok":{"compactions":[],"cwd":null,"""))
        }

        assertTrue(store.values.isEmpty())
        assertEquals(Replies.notGranted("context"), env().reply("cox_context", "cox_command", "null"))
    }

    @Test
    fun outputAndCancelledWorkOnlyInsideAToolCall() {
        val env = env()
        val lines = mutableListOf<String>()

        assertEquals(Replies.NOT_IN_THIS_CONTEXT, env.reply("cox_output", "cox_command", "\"x\""))
        assertEquals(Replies.NOT_IN_THIS_CONTEXT, env.reply("cox_cancelled", "cox_command", "null"))
        // Unbound: the caller has gone, so the guest should stop.
        assertEquals("""{"Ok":true}""", env.reply("cox_cancelled", "cox_tool_call", "null"))
        env.bindTool(ToolSlot(output = { lines += it }, cancelled = { false }))
        assertEquals(Replies.OK_NULL, env.reply("cox_output", "cox_tool_call", "\"step 1\""))
        assertEquals("""{"Ok":false}""", env.reply("cox_cancelled", "cox_tool_call", "null"))
        assertEquals(listOf("step 1"), lines)
    }

    @Test
    fun redrawAnswersAsTheArchiveDidUntilASinkIsBound() {
        var redraws = 0

        fun drawing(vararg granted: String) =
            HostEnv("t", granted = granted.toSet(), services = HostServices(redraw = { redraws += 1 }))

        assertEquals(
            Replies.failed("`cox_redraw` is not available in this cox"),
            env("ui.status").reply("cox_redraw", "cox_command", "{}"),
        )
        assertEquals(Replies.notGranted("ui"), drawing("kv").reply("cox_redraw", "cox_command", "null"))
        assertEquals(Replies.NOT_IN_THIS_CONTEXT, drawing("ui.status").reply("cox_redraw", "cox_render", "null"))
        assertEquals(Replies.OK_NULL, drawing("ui.status").reply("cox_redraw", "cox_command", "null"))
        assertEquals(Replies.OK_NULL, drawing("desktop.canvas").reply("cox_redraw", "cox_on_event", "null"))
        assertEquals(2, redraws)
    }

    @Test
    fun logIsRateLimitedPerSecondAndCleaned() {
        val lines = mutableListOf<Pair<PluginLog.Level, String>>()
        val env = env(log = PluginLog(PluginLog.Level.INFO) { level, text -> lines += level to text })
        repeat(25) { env.reply("cox_log", "cox_render", """{"level":"info","text":"\u001b[2Jline"}""") }
        clock += 1.seconds
        env.reply("cox_log", "cox_command", """{"level":"security","text":"next"}""")

        assertEquals(List(20) { PluginLog.Level.INFO to "line" }, lines.take(20))
        assertEquals(
            listOf(
                PluginLog.Level.WARN to "plugin log lines dropped by the rate limit: 5",
                PluginLog.Level.WARN to "next",
            ),
            lines.drop(20),
        )
    }

    @Test
    fun anArgumentThatIsNotJsonOrHasTheWrongShapeIsRefusedAsAValue() {
        val env = env()

        assertEquals(Replies.failed("the argument is not JSON"), env.reply("cox_notify", "cox_command", "{"))
        assertTrue(
            env
                .reply(
                    "cox_notify",
                    "cox_command",
                    "{}",
                ).startsWith("""{"Err":{"kind":"failed","message":"bad argument: """),
        )
    }
}

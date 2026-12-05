package cox.pluginhost

import cox.pluginapi.AbiError
import cox.pluginapi.DesktopNotice
import cox.pluginapi.NoticeLevel
import cox.pluginapi.Surface
import cox.protocol.Level
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** One plugin's host-function state: the checks every function shares, and what lives between calls. */
internal class HostState(
    val pluginId: String,
    val surface: Surface,
    val granted: Set<String>,
    val services: HostServices,
    val log: PluginLog?,
    private val clock: TimeSource.WithComparableMarks,
) {
    val net = PluginNet(granted)
    val notices = Shared(emptyList<Pair<Level, String>>())
    val tool = Shared<ToolSlot?>(null)
    private val logWindow = Shared(LogWindow())
    private val desktop = Shared(DesktopOutbox())

    /** Refuses unless [line] is granted. */
    fun require(line: String) {
        if (line !in granted) throw Refused(AbiError.NotGranted(line))
    }

    /** Refuses inside a render, which has a strict time cap and so may only read. */
    fun outsideRender(export: String) {
        if (export in Exports.RENDER_LIKE) throw Refused(AbiError.NotInThisContext)
    }

    /** Refuses outside `cox_tool_call`, the only export with a running tool call. */
    fun inToolCall(export: String) {
        if (export != Exports.TOOL_CALL) throw Refused(AbiError.NotInThisContext)
    }

    fun notify(
        level: NoticeLevel,
        text: String,
    ) {
        val notice = (if (level == NoticeLevel.Info) Level.INFO else Level.WARN) to clean(text)
        val queued = notices.modify { if (it.size >= PENDING_NOTICES) it to false else (it + notice) to true }
        if (!queued) failed("too many notices")
    }

    fun log(
        level: NoticeLevel,
        text: String,
    ) {
        val now = clock.markNow()
        val (admitted, dropped) = logWindow.modify { it.admit(now) }
        val sink = log ?: return
        if (dropped > 0) sink.write(PluginLog.Level.WARN, "plugin log lines dropped by the rate limit: $dropped")
        if (!admitted) return
        sink.write(if (level == NoticeLevel.Info) PluginLog.Level.INFO else PluginLog.Level.WARN, clean(text))
    }

    /** Hands [notice] to the app now, holds it until the app listens, or refuses it by the rate limit. */
    fun postDesktop(notice: DesktopNotice) {
        val now = clock.markNow()
        val outcome = desktop.modify { it.post(notice, now) }
        when (outcome) {
            is Posted.Now -> outcome.sink(notice)
            Posted.Held -> Unit
            Posted.TooSoon -> failed("one desktop notice per 10 seconds")
            Posted.Full -> failed("the app is not listening yet")
        }
    }

    fun bindDesktopSink(sink: (DesktopNotice) -> Unit) {
        val held =
            desktop.modify { outbox ->
                if (outbox.sink !=
                    null
                ) {
                    outbox to emptyList()
                } else {
                    outbox.copy(sink = sink, pending = emptyList()) to outbox.pending
                }
            }
        held.forEach(sink)
    }

    private class LogWindow(
        val start: ComparableTimeMark? = null,
        val lines: Int = 0,
        val dropped: Int = 0,
    ) {
        /** Whether one more line fits in the current second, and how many the second that just closed dropped. */
        fun admit(now: ComparableTimeMark): Pair<LogWindow, Pair<Boolean, Int>> {
            val fresh = start == null || now - start >= WINDOW
            val window = if (fresh) LogWindow(now, 0, 0) else this
            val closed = if (fresh) dropped else 0
            return if (window.lines < LOG_LINES_PER_SECOND) {
                LogWindow(window.start, window.lines + 1, window.dropped) to (true to closed)
            } else {
                LogWindow(window.start, window.lines, window.dropped + 1) to (false to closed)
            }
        }
    }

    private sealed interface Posted {
        class Now(
            val sink: (DesktopNotice) -> Unit,
        ) : Posted

        data object Held : Posted

        data object TooSoon : Posted

        data object Full : Posted
    }

    private data class DesktopOutbox(
        val last: ComparableTimeMark? = null,
        val sink: ((DesktopNotice) -> Unit)? = null,
        val pending: List<DesktopNotice> = emptyList(),
    ) {
        // One lock decides both the rate and the delivery, so a notice is either held or handed over, never both.
        fun post(
            notice: DesktopNotice,
            now: ComparableTimeMark,
        ): Pair<DesktopOutbox, Posted> {
            if (last != null && now - last < DESKTOP_NOTICE_GAP) return this to Posted.TooSoon
            val counted = copy(last = now)
            return when {
                sink != null -> counted to Posted.Now(sink)
                pending.size < PENDING_DESKTOP -> counted.copy(pending = pending + notice) to Posted.Held
                else -> counted to Posted.Full
            }
        }
    }

    private companion object {
        /** Log lines a plugin may write per second. */
        const val LOG_LINES_PER_SECOND = 20

        /** Notices waiting for the session to take them; more is a refusal, so a loop cannot flood the transcript. */
        const val PENDING_NOTICES = 16

        /** Desktop notices held until the app binds its sink, so `cox_init` can post. */
        const val PENDING_DESKTOP = 4
        val WINDOW = 1.seconds
        val DESKTOP_NOTICE_GAP = DESKTOP_NOTICE_GAP_S.seconds
    }
}

private const val DESKTOP_NOTICE_GAP_S = 10

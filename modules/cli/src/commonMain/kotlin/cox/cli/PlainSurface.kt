package cox.cli

import cox.core.Session
import cox.protocol.Event
import cox.protocol.Submission
import cox.sanitize.sanitize
import cox.tui.State
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select

private const val USER = "you: "

/** What the plain surface reads besides the session: typed lines, Ctrl+C presses, and whether to echo a typed line. */
internal class PlainInput(
    val lines: ReceiveChannel<String>,
    val interrupts: ReceiveChannel<Unit>,
    val echo: Boolean,
)

/** What a typed line asked for. */
internal sealed interface Next {
    data object Prompt : Next

    data object Quit : Next

    data class Turn(
        val submission: Submission,
    ) : Next
}

/** One pass of the loop: what arrived first. */
private sealed interface Step {
    data class Ev(
        val event: Event?,
    ) : Step

    data class Done(
        val failure: Throwable?,
    ) : Step

    data class Line(
        val line: String?,
    ) : Step

    data object Interrupt : Step
}

/**
 * `cox --plain`: the session's events as whole labelled lines, for screen readers and terminals that cannot redraw.
 * Text is printed whole when its item is done, so a table can be flattened and a screen reader hears each line once;
 * approvals and questions are numbered prompts. [status] is the terminal UI's status row, which follows the events and
 * is printed once a turn, since a screen reader cannot watch it change in place.
 */
internal class PlainSurface(
    private val session: Session,
    private val screen: PlainScreen,
    status: State,
    fullThinking: Boolean,
) {
    private val asks = PlainAsks(screen) { session.submit(it) }
    private val printed = PlainEvents(screen, asks, status, fullThinking)
    private val commands = PlainCommands(screen, status)
    private var busy: Deferred<Throwable?>? = null
    private var eof = false
    private var armed = false
    private var events = true

    /** Runs until `/quit`, a second idle Ctrl+C or the end of the input; [first] is the line's prompt, if any. */
    suspend fun drive(
        first: String?,
        input: PlainInput,
    ) = coroutineScope {
        val text = first?.takeIf { it.isNotBlank() }
        if (text != null) {
            screen.line("you", text)
            busy = start(Submission.UserTurn(text, emptyList(), false))
        } else {
            screen.prompt(USER)
        }
        while (step(next(input), input.echo)) continue
        screen.close()
    }

    private suspend fun next(input: PlainInput): Step {
        val running = busy
        val reading = !eof && (running == null || !asks.isEmpty)
        return select {
            if (events) session.events.onReceiveCatching { Step.Ev(it.getOrNull()) }
            running?.onAwait { Step.Done(it) }
            if (reading) input.lines.onReceiveCatching { Step.Line(it.getOrNull()) }
            input.interrupts.onReceive { Step.Interrupt }
        }
    }

    /** Takes [step]; `false` when the surface is done. */
    private suspend fun CoroutineScope.step(
        step: Step,
        echo: Boolean,
    ): Boolean =
        when (step) {
            is Step.Ev -> {
                step.event?.let { printed.on(scrubEvent(it)) } ?: run { events = false }
                true
            }

            is Step.Done -> {
                done(step.failure)
            }

            is Step.Line -> {
                step.line?.let { typed(it, echo) } ?: ended()
            }

            Step.Interrupt -> {
                interrupted()
            }
        }

    /** The turn returned: what it still has queued is printed before the next prompt. */
    private fun done(failure: Throwable?): Boolean {
        busy = null
        while (true) printed.on(scrubEvent(session.events.tryReceive().getOrNull() ?: break))
        failure?.let { screen.line("error", sanitize(it.message ?: it.toString())) }
        asks.clear()
        if (!eof) screen.prompt(USER)
        return !eof
    }

    private suspend fun CoroutineScope.typed(
        line: String,
        echo: Boolean,
    ): Boolean {
        screen.answered(line, echo)
        armed = false
        if (!asks.isEmpty) {
            asks.answer(line)
            return true
        }
        return when (val next = commands.input(line)) {
            Next.Prompt -> true.also { screen.prompt(USER) }
            Next.Quit -> false
            is Next.Turn -> true.also { busy = start(next.submission) }
        }
    }

    /** The input ended: nobody is left to answer what waits, and the surface ends with the turn. */
    private suspend fun ended(): Boolean {
        eof = true
        asks.cancel()
        return busy != null
    }

    /** Ctrl+C stops a running turn; idle, the first arms and the second quits, as in the terminal UI. */
    private suspend fun interrupted(): Boolean {
        when {
            busy != null -> {
                // The core drops a pending approval or question with the turn, so they are only forgotten here.
                session.interrupt()
                asks.clear()
            }

            armed -> {
                return false
            }

            else -> {
                armed = true
                screen.line("notice", "press Ctrl+C again to quit")
            }
        }
        return true
    }

    private fun CoroutineScope.start(submission: Submission): Deferred<Throwable?> =
        async { runCatching { session.submit(submission) }.exceptionOrNull() }
}

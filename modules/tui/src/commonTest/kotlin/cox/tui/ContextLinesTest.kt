package cox.tui

import cox.protocol.ContextBreakdown
import cox.protocol.Event
import cox.protocol.TurnId
import cox.render.Glyphs
import cox.render.Theme
import kotlin.test.Test
import kotlin.test.assertEquals

/** The archive's `/context` scene: a 200k window, a 34k estimate split four ways, and 68k reported by the provider. */
internal fun contextScene(
    state: State = fresh(),
    window: Int? = 200_000,
): State {
    val breakdown = ContextBreakdown(window, 34_000, 3_400, 21_500, 1_100, 8_000, 51_000)
    update(state, Msg.Session(Event.ContextBreakdown(TurnId.new(), breakdown)))
    state.status.contextTokens = 68_000
    return state
}

private fun text(state: State): List<String> =
    contextLines(state.status, Glyphs.UNICODE, Theme.dark(), 60).map {
        it.text
    }

/** `/context`: the window, the share in use, and the split rescaled to what the provider reported. */
class ContextLinesTest {
    @Test
    fun thePartsAreRescaledToTheReportedContext() {
        assertEquals(
            listOf(
                " context · 68000 of 200000 tokens · 34%",
                " ::" + "#".repeat(10) + "=".repeat(4) + ".".repeat(32),
                " : system            6800",
                " # tools            43000",
                " + instructions      2200",
                " = history          16000",
                "   cached           51000",
            ),
            text(contextScene()),
        )
    }

    @Test
    fun anUnknownWindowSaysSoAndFillsTheBarWithWhatIsUsed() {
        val lines = text(contextScene(window = null))
        assertEquals(" context · 68000 tokens · window unknown", lines[0])
        assertEquals(" " + ":".repeat(5) + "#".repeat(30) + "+".repeat(2) + "=".repeat(11), lines[1])
    }

    @Test
    fun beforeTheFirstRequestThereIsNothingToSplit() {
        assertEquals(listOf(" context · no request sent yet"), text(fresh()))
    }

    /** The bar shrinks with a narrow terminal and never runs past it. */
    @Test
    fun aNarrowTerminalShrinksTheBar() {
        val bar = contextLines(contextScene().status, Glyphs.UNICODE, Theme.dark(), 12)[1].text
        assertEquals(" ##+.......", bar)
    }
}

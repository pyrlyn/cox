package cox.tui

import cox.protocol.Content
import cox.protocol.Diff
import cox.protocol.ItemId
import cox.protocol.Level
import cox.protocol.Message
import cox.protocol.Role
import cox.protocol.ToolResult
import cox.render.Line
import cox.render.Look
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class CellLinesTest {
    private val look = Look(width = 60, columns = TEST_COLUMNS)

    private fun texts(
        cell: Cell,
        at: Look = look,
    ): List<String> = assertIs<CellDraw.Lines>(drawCell(cell, at)).lines.map(Line::text)

    private fun result(
        visible: String,
        ok: Boolean = true,
        diff: Diff? = null,
    ) = ToolResult(ok = ok, visible = visible, bytes = visible.length.toLong(), durationMs = 12, diff = diff)

    @Test
    fun userAssistantAndThinking() {
        assertEquals(listOf("› fix it", "  📎 a.png"), texts(Cell.User("fix it", listOf("a.png"))))
        val thought = Cell.Thinking(ItemId.new(), "x".repeat(40), finished = true)
        assertEquals(listOf("∴ thought (~10 tokens · Ctrl+T)"), texts(thought))
        assertEquals(listOf("∴ a", "∴ b"), texts(thought.copy(text = "a\nb"), look.copy(showThinking = true)))
    }

    @Test
    fun noticesErrorsSummariesAndTaskMessages() {
        assertEquals(listOf("[warn] one", "       two"), texts(Cell.Notice(Level.WARN, "one\ntwo")))
        assertEquals(listOf("✗ gone (session ended)"), texts(Cell.Error("gone", fatal = true)))
        assertEquals(
            listOf("— compacted; earlier turns summarised as —", "  earlier"),
            texts(Cell.Summary("earlier")),
        )
        assertEquals(listOf("lint says: ok", "           done"), texts(Cell.TaskMessage("lint", "ok\ndone", true)))
        assertEquals(listOf("→ lint: go"), texts(Cell.TaskMessage("lint", "go", false)))
    }

    /** Plan mode refusing a write is one dim line saying what would have run, not an error card. */
    @Test
    fun planDenialIsOneLine() {
        val cell = Cell.Tool(bashCall("rm -rf x"), result = result("permission denied: plan mode", ok = false))
        assertEquals(listOf("▷ planned: bash rm -rf x"), texts(cell))
    }

    @Test
    fun cardPartsCarryTheHeaderFooterAndFold() {
        val diff = Diff("a.rs", "--- a.rs\n+++ a.rs\n@@ -1 +1,2 @@\n-a\n+b\n+c\n")
        val output = (1..20).joinToString("\n") + "\n[exit 0 in 8ms]"
        val cell = Cell.Tool(bashCall("seq 20"), output, result(output, diff = diff))
        val parts = assertIs<CellDraw.Card>(drawCell(cell, look.copy(expandLast = false))).parts
        assertEquals(CardStage.Done, parts.stage)
        assertEquals(CardHeader("⚙", "bash", "seq 20", listOf("+2 −1", "12ms", "exit 0")), parts.header)
        assertEquals(21, parts.body.size)
        assertEquals("… 10 more lines · Ctrl+E", parts.folding.hint(10).text)
        assertEquals("✓ ${output.length}B 12ms · /undo", parts.last.text)
    }

    @Test
    fun aPendingCardCountsTenthsUnlessStill() {
        val cell = Cell.Tool(bashCall("sleep 5"), started = 3)
        val pending = assertIs<CellDraw.Card>(drawCell(cell, look.copy(tick = 15))).parts
        assertEquals(CardStage.Pending, pending.stage)
        assertEquals("1.2s", pending.last.text)
        val still = assertIs<CellDraw.Card>(drawCell(cell, look.copy(still = true))).parts
        assertEquals("running", still.last.text)
        val user = assertIs<CellDraw.Card>(drawCell(cell.copy(user = true), look)).parts
        assertEquals(CardHeader(null, "$", "sleep 5", emptyList()), user.header)
    }

    /** A resumed session's history seeds finished user and assistant cells. */
    @Test
    fun historySeedsFinishedCells() {
        val state = fresh()
        Replay.seed(
            state,
            listOf(
                Message(Role.USER, listOf(Content.Text("hello"))),
                Message(Role.ASSISTANT, listOf(Content.Text("hi there"))),
            ),
        )
        assertEquals("hello", assertIs<Cell.User>(state.transcript[0]).text)
        val reply = assertIs<Cell.Assistant>(state.transcript[1])
        assertEquals("hi there" to true, reply.text to reply.finished)
    }
}

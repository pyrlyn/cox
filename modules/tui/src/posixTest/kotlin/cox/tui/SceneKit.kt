package cox.tui

import cox.protocol.CallId
import cox.protocol.Event
import cox.protocol.ItemId
import cox.protocol.ItemKind
import cox.protocol.Job
import cox.protocol.ModelId
import cox.protocol.PermissionMode
import cox.protocol.Risk
import cox.protocol.SandboxMode
import cox.protocol.StopReason
import cox.protocol.Tier
import cox.protocol.ToolCall
import cox.protocol.ToolResult
import cox.protocol.TurnId
import cox.protocol.Usage
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import tessera.core.Buffer
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Wide enough for the whole status line; a narrower terminal clips it. */
const val COLS = 100

/** The live region's rows, drawn below the scrollback. */
const val VIEWPORT = TuiLoop.REGION_ROWS

/** A state measured the way the terminal measures, as the screen tests need. */
fun scene(
    mode: PermissionMode = PermissionMode.DEFAULT,
    sandbox: SandboxMode = SandboxMode.WORKSPACE_WRITE,
): State = State(mode, sandbox, TERMINAL_COLUMNS)

/** The archive screenshots' session: a branch with a diff, so the status line shows it. */
fun screenshotScene(): State = scene().also { update(it, Msg.Git(GitStatus("main", 12, 3))) }

/** The terminal: a row for every line of every finished cell, then the live region below them. */
fun screen(
    state: State,
    cols: Int = COLS,
    rows: Int = VIEWPORT,
): Buffer {
    val app = CoxApp(state) {}
    val above = app.takeFinished(cols).map { it.rows }
    val height = above.sumOf { it.height }
    val out = Buffer(cols, height + rows)
    var y = 0
    for (cell in above) {
        copyRows(cell, 0, out, y, cell.height)
        y += cell.height
    }
    val region = Buffer(cols, rows)
    app.view(region)
    copyRows(region, 0, out, height, rows)
    return out
}

fun shot(
    state: State,
    cols: Int = COLS,
): String = BufferSnapshots.plain(screen(state, cols))

/** Compares [actual] with the archive snapshot at [path] under `fixtures/tui`, exactly. */
fun assertFixture(
    path: String,
    actual: String,
) {
    assertEquals(InstaSnapshot.fixture(path).body, actual, path)
}

/**
 * Compares [actual] with the archive snapshot at [path] where cox deliberately differs: the archive fitted the status
 * row by UTF-8 bytes, so it dropped segments that fit. Every other row must match exactly, and a status row that
 * differs must keep every segment the archive kept, in order, adding only the ones the bug dropped.
 */
fun assertFixtureCorrected(
    path: String,
    actual: String,
) {
    val expected = InstaSnapshot.fixture(path).body.lines()
    val got = actual.lines()
    assertEquals(expected.size, got.size, "$path: row count")
    val differing = expected.indices.filter { expected[it] != got[it] }
    assertTrue(differing.isNotEmpty(), "$path matches the archive exactly: it is Drawn, not Corrected")
    for (i in differing) {
        val kept = expected[i].split(" · ")
        val ours = got[i].split(" · ").iterator()
        val subsequence = kept.all { segment -> ours.asSequence().any { it == segment } }
        assertTrue(subsequence && got[i].length > expected[i].length, "$path row $i: ${expected[i]} -> ${got[i]}")
    }
}

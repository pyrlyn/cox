package cox.cli

import cox.store.testkit.withHome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val WRITE_AND_TABLE = """
[[turn]]
text = "writing"
tool_calls = [{ name = "write", input = { path = "a.txt", content = "x" } }]

[[turn]]
text = "| file | state |\n|---|---|\n| a.txt | written |"
"""

private const val ASKS = """
[[turn]]
tool_calls = [{ name = "ask_user", input = { question = "which one?", options = ["red", "blue"] } }]

[[turn]]
text = "fine"
"""

private const val HELLO = """
[[turn]]
text = "hello"
"""

/** What the user does once the screen satisfies [ready]: types [line], or presses Ctrl+C when it is `null`. */
private class Keystroke(
    val line: String?,
    val ready: (String) -> Boolean,
)

/**
 * A terminal in its own line mode, driven by what cox printed: it shows a typed line or `^C` as a real one echoes them,
 * then hands the line to cox's standard input or the press to its interrupts.
 */
private class ScriptedTerminal(
    script: List<Keystroke>,
) : RecordingConsole(),
    Keyboard {
    private val left = ArrayDeque(script)
    private val presses = Channel<Unit>(Channel.UNLIMITED)
    val lines = Channel<String>(Channel.UNLIMITED)

    override val echoes: Boolean = true

    override fun interrupts(scope: CoroutineScope): ReceiveChannel<Unit> = presses

    override fun write(text: String) {
        super.write(text)
        val next = left.firstOrNull()?.takeIf { it.ready(raw.toString()) } ?: return
        left.removeFirst()
        val line = next.line
        if (line == null) {
            super.write("^C")
            presses.trySend(Unit)
        } else {
            super.write(line + "\n")
            lines.trySend(line)
        }
    }
}

/** `cox --plain` on a scripted session in a scratch home, as the archive's PTY test ran it. */
class PlainRunTest {
    private fun Scratch.plain(
        scenario: String,
        console: RecordingConsole,
        keyboard: Keyboard,
        stdin: suspend () -> String?,
    ): Int {
        write(Path(cwd, "scenario.toml"), scenario)
        val environment =
            mapOf(
                "COX_HOME" to home.toString(),
                "HOME" to home.toString(),
                "COX_PROVIDER" to "scripted",
                "COX_SCENARIO" to "scenario.toml",
            )
        val arguments = listOf("--plain", "--cwd", cwd.toString(), "--model", "scripted")
        return runBlockingTest {
            runCli(
                arguments,
                Host(
                    console,
                    environment,
                    cwd,
                    stdin,
                    devices = Devices(terminal = TerminalDevices(keyboard = keyboard)),
                ),
            )
        }
    }

    /** The archive's scripted turn: a write to approve, a markdown table, then Ctrl+C twice. */
    private fun Scratch.transcript(): String {
        val terminal =
            ScriptedTerminal(
                listOf(
                    Keystroke("go") { it.endsWith("you: ") },
                    Keystroke("1") { it.endsWith("[3] deny ") },
                    Keystroke(null) { "cost: " in it && it.endsWith("you: ") },
                    Keystroke(null) { "again to quit" in it && it.endsWith("you: ") },
                ),
            )
        val exit = plain(WRITE_AND_TABLE, terminal, terminal) { terminal.lines.receiveCatching().getOrNull() }
        assertEquals(EXIT_OK, exit, terminal.err.toString())
        return redact(terminal.raw.toString(), cwd)
    }

    @Test
    fun thePlainTranscriptIsTheArchives() =
        withHome { root ->
            val snapshot = PlainFixtures.files.getValue("it__plain__plain_transcript.snap")
            val expected = snapshot.split("\n---\n", limit = 2)[1]
            assertEquals(tokenRuns(expected.trimEnd()), tokenRuns(Scratch(root).transcript().trimEnd()))
        }

    /** No `CSI … H/J/K` (position, erase display, erase line) nor any other cursor movement: every byte is appended. */
    @Test
    fun thePlainSurfaceNeverMovesTheCursor() =
        withHome { root ->
            val out = Scratch(root).transcript()
            assertFalse(Regex("\u001b\\[[0-9;?]*[A-HJKSTf]").containsMatchIn(out), out)
            assertTrue("you: go" in out, out)
            assertTrue("cox: file: a.txt; state: written" in out, out)
        }

    @Test
    fun aQuestionIsNumberedAndANumberPicksItsOption() =
        withHome { root ->
            val terminal =
                ScriptedTerminal(
                    listOf(
                        Keystroke("go") { it.endsWith("you: ") },
                        Keystroke("2") { it.endsWith("answer: ") },
                        Keystroke("/quit") { "status: " in it && it.endsWith("you: ") },
                    ),
                )
            val exit = Scratch(root).plain(ASKS, terminal, terminal) { terminal.lines.receiveCatching().getOrNull() }
            val out = terminal.raw.toString()
            assertEquals(EXIT_OK, exit, terminal.err.toString())
            assertTrue("question: which one?\n  [1] red\n  [2] blue\n\u0007answer: 2\n" in out, out)
            assertTrue("result: ok, 1 line\n  blue\n" in out, out)
        }

    /** In a pipe nothing echoes, so each line read is printed after its prompt; the end of the input ends cox. */
    @Test
    fun aPipeGetsItsLinesEchoedAndCommandsAnswered() =
        withHome { root ->
            val console = RecordingConsole()
            val lines = ArrayDeque(listOf("/cost", "/rewind", "/help"))
            val exit = Scratch(root).plain(HELLO, console, Keyboard.PIPE) { lines.removeFirstOrNull() }
            val out = console.raw.toString()
            assertEquals(EXIT_OK, exit, console.err.toString())
            assertTrue(out.startsWith("\u0007you: /cost\ncost: \$0.0000 this session\n\u0007you: /rewind\n"), out)
            assertTrue("notice: /rewind needs the full TUI\n" in out, out)
            assertTrue("help: " in out && out.endsWith("\u0007you: \n"), out)
        }

    /** The input ends while an approval waits: it is denied, the turn ends, and so does cox. */
    @Test
    fun theEndOfTheInputDeniesWhatWaits() =
        withHome { root ->
            val console = RecordingConsole()
            val lines = ArrayDeque(listOf("go"))
            val scratch = Scratch(root)
            val exit = scratch.plain(WRITE_AND_TABLE, console, Keyboard.PIPE) { lines.removeFirstOrNull() }
            val out = console.raw.toString()
            assertEquals(EXIT_OK, exit, console.err.toString())
            assertTrue("approve? " in out, out)
            assertFalse(SystemFileSystem.exists(Path(scratch.cwd, "a.txt")), out)
        }
}

/**
 * The archive's redaction: temp paths and token counts vary per machine, and the context share moves whenever a tool
 * schema or the system prompt grows, so their digits are masked; everything else is compared as printed.
 */
private fun redact(
    out: String,
    work: Path,
): String {
    var text = out.replace("\r\n", "\n").replace("\u0007", "<BEL>")
    for (path in listOf(SystemFileSystem.resolve(work), work)) text = text.replace(path.toString(), "[WORK]")
    return text.lines().joinToString("\n") { line ->
        when {
            line.startsWith("cost: ") -> "cost: " + line.removePrefix("cost: ").replace(Regex("[0-9]"), "#")
            line.startsWith("status: ") -> "status: " + redactCtx(line.removePrefix("status: "))
            else -> line
        }
    }
}

private fun redactCtx(status: String): String =
    status.split(" · ").joinToString(" · ") { if (it.startsWith("ctx ")) it.replace(Regex("[0-9]"), "#") else it }

/**
 * How many digits a masked count had is the same machine-dependent fact the mask hides: cox's tool schemas and system
 * prompt are not the archive's, so the context reads `###` tokens where the archive read `####`.
 */
private fun tokenRuns(text: String): String = text.replace(Regex("#+"), "#")

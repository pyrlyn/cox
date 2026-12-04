package cox.core

import cox.protocol.Before
import cox.protocol.Change
import cox.protocol.CheckpointKind
import cox.protocol.Checkpointer
import cox.protocol.Concurrency
import cox.protocol.Config
import cox.protocol.Event
import cox.protocol.Level
import cox.protocol.PermissionsConfig
import cox.protocol.PreImage
import cox.protocol.Risk
import cox.protocol.Snapshot
import cox.protocol.Tool
import cox.protocol.ToolCx
import cox.protocol.ToolError
import cox.protocol.ToolException
import cox.protocol.ToolOutput
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A path under the test workspace, or [path] itself when it is absolute already. */
internal fun underRoot(
    root: String,
    path: String,
): String = if (path.startsWith("/")) path else "$root/$path"

internal fun bytes(text: String): Before = Before.Bytes(text.encodeToByteArray())

/** Writes and shell calls run without asking; the gate is not under test. */
internal fun allowAll(vararg more: String): Config =
    testConfig().copy(permissions = PermissionsConfig(allow = listOf("touch", "shell") + more))

/** The loop archives a pre-image before a write and compares snapshots around a shell call; no git runs here. */
class CheckpointTest {
    /** `a.rs` holds "old", nothing else exists; every snapshot is a new tree and the first diff deletes `gone.txt`. */
    private class Fake(
        private val gitMissing: Boolean = false,
    ) : Checkpointer {
        private var snapshots = 0

        override suspend fun preimages(
            roots: List<String>,
            cwd: String,
            paths: List<String>,
        ): List<PreImage> =
            paths.map { PreImage(underRoot(roots[0], it), if (it == "a.rs") bytes("old") else Before.Absent) }

        override suspend fun snapshot(roots: List<String>): Snapshot {
            if (gitMissing) throw ToolException(ToolError.Io)
            return Snapshot(listOf(roots[0] to "tree${snapshots++}"))
        }

        override suspend fun changes(
            before: Snapshot,
            after: Snapshot,
        ): List<Change> {
            val (root, tree) = before.trees[0]
            return if (tree == "tree0") listOf(Change("$root/gone.txt", deleted = true, bytes("bye"))) else emptyList()
        }

        override suspend fun restore(
            roots: List<String>,
            cwd: String,
            path: String,
            bytes: ByteArray?,
        ) = Unit
    }

    private fun checkpointFiles(events: List<Event>): List<List<Pair<String, CheckpointKind>>> =
        events.filterIsInstance<Event.Checkpoint>().map { event -> event.files.map { it.path to it.kind } }

    @Test
    fun anEditHasItsPreImage() =
        runTest {
            val opened = open(scenario("checkpoint_edit"), allowAll()) { copy(checkpointer = Fake()) }
            val events = runTurn(opened, "checkpoint_edit")
            assertEquals(
                listOf(listOf("$CWD/a.rs" to CheckpointKind.PRE), listOf("$CWD/new.rs" to CheckpointKind.CREATED)),
                checkpointFiles(events),
            )
            val rows = opened.store.checkpointList(opened.session.id)
            assertEquals(listOf(CheckpointKind.TURN, CheckpointKind.PRE, CheckpointKind.CREATED), rows.map { it.kind })
            assertTrue(rows.all { it.turn == 1 })
            assertEquals("old", opened.store.get(rows[1].archive!!).decodeToString())
            assertNull(rows[2].archive)
            // No snapshot is taken when the tool names its paths, so nothing could fail and warn.
            assertTrue(events.none { it is Event.Notice })
        }

    @Test
    fun aShellRemovalHasItsPreImage() =
        runTest {
            val opened = open(scenario("checkpoint_shell"), allowAll()) { copy(checkpointer = Fake()) }
            val events = runTurn(opened, "checkpoint_shell")
            assertEquals(listOf(listOf("$CWD/gone.txt" to CheckpointKind.DELETED)), checkpointFiles(events))
            val rows = opened.store.checkpointList(opened.session.id)
            val deleted = rows.single { it.kind == CheckpointKind.DELETED }
            assertEquals("bye", opened.store.get(deleted.archive!!).decodeToString())
            // The second shell call changed nothing: no event, no row.
            assertEquals(2, rows.size)
        }

    @Test
    fun missingGitWarnsOnceAndNeverFailsTheTurn() =
        runTest {
            val opened = open(scenario("checkpoint_shell"), allowAll()) { copy(checkpointer = Fake(gitMissing = true)) }
            val events = runTurn(opened, "checkpoint_shell")
            val warnings =
                events.filterIsInstance<Event.Notice>().filter {
                    it.level == Level.WARN && "checkpoints off" in it.text
                }
            assertEquals(1, warnings.size, "one warning for two shell calls")
            assertEquals(
                "checkpoints off for this session (io error); /rewind cannot restore files — is git installed?",
                warnings.single().text,
            )
            assertEquals(listOf(true to "ran", true to "ran"), toolResults(events))
            assertTrue(checkpointFiles(events).isEmpty())
            assertTrue(opened.store.checkpointList(opened.session.id).all { it.kind == CheckpointKind.TURN })
        }

    /** A write tool that reports how many checkpoint rows existed when it ran. */
    private class Probe(
        private val store: MemoryStore,
    ) : Tool {
        override val spec = stubSpec("touch", "counts rows at call time", Risk.WRITE, Concurrency.EXCLUSIVE)

        override fun subject(input: JsonElement): String = Touch.subject(input)

        override fun touches(input: JsonElement): List<String> = listOf(subject(input))

        override suspend fun call(
            input: JsonElement,
            cx: ToolCx,
        ): ToolOutput {
            val pre = store.checkpointList(cx.session).count { it.kind != CheckpointKind.TURN }
            return ToolOutput("rows=$pre", isError = false)
        }
    }

    @Test
    fun theCheckpointRowExistsBeforeTheWrite() =
        runTest {
            val store = MemoryStore()
            val opened =
                open(
                    scenario("checkpoint_edit"),
                    allowAll(),
                    listOf(Probe(store)),
                    store,
                ) { copy(checkpointer = Fake()) }
            val events = runTurn(opened, "checkpoint_edit")
            // The first call saw its own row; the second saw both.
            assertEquals(listOf(true to "rows=1", true to "rows=2"), toolResults(events))
        }

    /** A parallel tool that changes files without naming them, counting how many of it run at once. */
    private class ParallelUnknown : Tool {
        var active = 0
        var most = 0

        override val spec = stubSpec("unknown", "parallel tool with unknown writes", Risk.EXEC, Concurrency.PARALLEL)

        override fun subject(input: JsonElement): String = "unknown"

        override suspend fun call(
            input: JsonElement,
            cx: ToolCx,
        ): ToolOutput {
            active += 1
            most = maxOf(most, active)
            delay(WORK_MS)
            active -= 1
            return ToolOutput("done", isError = false)
        }
    }

    @Test
    fun unknownMutationsRunOneAtATimeSoSnapshotsNeverOverlap() =
        runTest {
            val tool = ParallelUnknown()
            val opened = open(scenario("checkpoint_parallel_unknown"), allowAll("unknown"), listOf(tool))
            runTurn(opened, "serialize")
            assertEquals(1, tool.most)
        }

    private companion object {
        const val WORK_MS = 20L
    }
}

package cox.core

import cox.protocol.Before
import cox.protocol.Change
import cox.protocol.CheckpointKind
import cox.protocol.Checkpointer
import cox.protocol.Event
import cox.protocol.HunkReverter
import cox.protocol.ItemKind
import cox.protocol.Level
import cox.protocol.PreImage
import cox.protocol.Role
import cox.protocol.SkipReason
import cox.protocol.SkippedFile
import cox.protocol.Snapshot
import cox.protocol.Submission
import cox.protocol.ToolError
import cox.protocol.ToolException
import cox.protocol.contentDigest
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A rewind restores pre-images through the checkpointer, cuts the conversation without editing the rollout, and
 * resume honours the marker. A hunk revert is checkpointed, confined, refused on a stale digest and undone by redo.
 */
class RewindTest {
    /** `a.rs` held "old" when the turn touched it and "now" by the time the rewind looks; every restore is kept. */
    private class Fake : Checkpointer {
        private var reads = 0
        val restores = ArrayList<Pair<String, String?>>()

        override suspend fun preimages(
            roots: List<String>,
            cwd: String,
            paths: List<String>,
        ): List<PreImage> {
            val first = reads++ == 0
            return paths.map {
                PreImage(
                    underRoot(roots[0], it),
                    if (it.endsWith("a.rs")) bytes(if (first) "old" else "now") else Before.Absent,
                )
            }
        }

        override suspend fun snapshot(roots: List<String>): Snapshot = Snapshot()

        override suspend fun changes(
            before: Snapshot,
            after: Snapshot,
        ): List<Change> = emptyList()

        override suspend fun restore(
            roots: List<String>,
            cwd: String,
            path: String,
            bytes: ByteArray?,
        ) {
            restores += path to bytes?.decodeToString()
        }
    }

    /** A workspace in a map: pre-images read it and restores write it, so what is left can be compared. */
    private class Disk : Checkpointer {
        private val files = LinkedHashMap<String, String>()

        fun set(vararg entries: Pair<String, String>) {
            files.clear()
            entries.forEach { (path, text) -> files["$CWD/$path"] = text }
        }

        fun snapshot(): Map<String, String> = files.toMap()

        // An escape is dropped, as confinement drops it; an absolute path inside the root is kept.
        override suspend fun preimages(
            roots: List<String>,
            cwd: String,
            paths: List<String>,
        ): List<PreImage> =
            paths
                .filter { !it.startsWith("..") && (!it.startsWith("/") || it.startsWith(roots[0])) }
                .map { underRoot(roots[0], it) }
                .map { path -> PreImage(path, files[path]?.let(::bytes) ?: Before.Absent) }

        override suspend fun snapshot(roots: List<String>): Snapshot = Snapshot()

        override suspend fun changes(
            before: Snapshot,
            after: Snapshot,
        ): List<Change> = emptyList()

        override suspend fun restore(
            roots: List<String>,
            cwd: String,
            path: String,
            bytes: ByteArray?,
        ) {
            if (bytes == null) files.remove(path) else files[path] = bytes.decodeToString()
        }
    }

    /** `a.rs` is over the size cap and nothing can be written back. */
    private object Stuck : Checkpointer {
        override suspend fun preimages(
            roots: List<String>,
            cwd: String,
            paths: List<String>,
        ): List<PreImage> =
            paths.map { PreImage(underRoot(roots[0], it), if (it.endsWith("a.rs")) Before.TooLarge else bytes("x")) }

        override suspend fun snapshot(roots: List<String>): Snapshot = Snapshot()

        override suspend fun changes(
            before: Snapshot,
            after: Snapshot,
        ): List<Change> = emptyList()

        override suspend fun restore(
            roots: List<String>,
            cwd: String,
            path: String,
            bytes: ByteArray?,
        ): Unit = throw ToolException(ToolError.Io)
    }

    /** Every change is one hunk, index 0: enough to drive the loop, whose job is the checks, not the diff. */
    private val oneHunk = HunkReverter { before, now, index -> before.takeIf { index == 0 && before != now } }

    private suspend fun ReceiveChannel<Event>.untilNotice(): List<Event> = until { it is Event.Notice }

    private suspend fun ReceiveChannel<Event>.notice(): String = (untilNotice().last() as Event.Notice).text

    private fun rewind(
        toTurn: Int,
        code: Boolean = true,
        conversation: Boolean = false,
    ) = Submission.Rewind(toTurn, code, conversation)

    private fun rewound(events: List<Event>): Event.Rewound = events.filterIsInstance<Event.Rewound>().single()

    @Test
    fun aCodeRewindWritesThePreImagesBack() =
        runTest {
            val fake = Fake()
            val opened = open(scenario("checkpoint_edit"), allowAll()) { copy(checkpointer = fake) }
            runTurn(opened, "edit a.rs and new.rs")
            // The old pre-image, not today's bytes, is what a rewind writes back.
            val pre = opened.store.checkpointList(opened.session.id).first { it.kind == CheckpointKind.PRE }
            assertEquals("old", opened.store.get(pre.archive!!).decodeToString())

            opened.session.submit(rewind(1))
            val done = rewound(opened.session.events.untilNotice())
            assertEquals(1, done.toTurn)
            assertEquals(listOf("$CWD/a.rs", "$CWD/new.rs"), done.restored)
            assertTrue(done.skipped.isEmpty())
            assertEquals(listOf("$CWD/a.rs" to "old", "$CWD/new.rs" to null), fake.restores)
            // The rewind's own pre-images landed under a turn of their own, so it can be undone.
            val own = opened.store.checkpointList(opened.session.id).filter { it.turn == 2 }
            assertEquals(CheckpointKind.TURN, own[0].kind)
            assertEquals(CheckpointKind.PRE, own[1].kind)
            assertEquals("$CWD/a.rs", own[1].path)
            assertNull(own[1].call)
        }

    @Test
    fun aConversationRewindOnlyAppends() =
        runTest {
            val opened = open(scenario("rewind_two"))
            runTurn(opened, "one")
            runTurn(opened, "two")
            val before =
                opened.store
                    .rolloutRead(opened.session.id)
                    .events.size

            opened.session.submit(rewind(2, code = false, conversation = true))
            val done = rewound(opened.session.events.untilNotice())
            assertEquals(2, done.toTurn)
            assertTrue(done.conversation)

            // Nothing before the marker changed; the marker is appended.
            val rollout = opened.store.rolloutRead(opened.session.id).events
            assertTrue(rollout.size > before)
            val users = rollout.filterIsInstance<Event.ItemStarted>().mapNotNull { it.kind as? ItemKind.UserMessage }
            assertEquals(listOf("one", "two"), users.map { it.text })
            val lastUser = rollout.indexOfLast { it is Event.ItemStarted && it.kind is ItemKind.UserMessage }
            assertTrue(rollout.indexOfFirst { it is Event.Rewound } > lastUser)
            // The model sees turn one only, and the next turn is T3.
            assertEquals(listOf(Role.USER, Role.ASSISTANT), opened.session.history().map { it.role })
            val next = runTurn(opened, "three")
            assertEquals(3, next.filterIsInstance<Event.TurnStarted>().single().seq)
        }

    @Test
    fun resumeAfterARewindStopsAtTheMarker() =
        runTest {
            val opened = open(scenario("rewind_two"))
            runTurn(opened, "one")
            runTurn(opened, "two")
            opened.session.submit(rewind(2, code = false, conversation = true))
            opened.session.events.untilNotice()
            runTurn(opened, "three")

            val history = History.of(opened.store.rolloutRead(opened.session.id).events)
            val users = history.messages.filter { it.role == Role.USER }.map { it.content.toString() }
            assertEquals(2, users.size, "$users")
            assertTrue("one" in users[0] && "three" in users[1], "$users")
            assertEquals(3, history.turns)
            assertEquals(listOf(TurnMark(1, 0), TurnMark(3, 2)), history.turnMarks)
        }

    /**
     * The archive counted turns from the rollout alone on resume, so the next turn took the number of the rewind's
     * own pre-images and mixed its rows with theirs.
     */
    @Test
    fun aResumedSessionNumbersTurnsPastARewindsOwnTurn() =
        runTest {
            val disk = Disk()
            disk.set("a.rs" to "old")
            val opened = open(scenario("checkpoint_edit"), allowAll()) { copy(checkpointer = disk) }
            runTurn(opened, "edit a.rs and new.rs")
            opened.session.submit(rewind(1))
            opened.session.events.notice()
            assertEquals(2, opened.store.checkpointList(opened.session.id).maxOf { it.turn })

            val resumed = Session.resume(opened.setup.copy(provider = scenario("text_only")), opened.session.id)
            val running = turn(resumed, "next")
            val started = resumed.events.until { it is Event.TurnStarted }.last() as Event.TurnStarted
            resumed.events.drain()
            running.join()
            assertEquals(3, started.seq)
        }

    @Test
    fun anUnknownTurnIsRefusedWithANotice() =
        runTest {
            val opened = open(scenario("rewind_two"))
            runTurn(opened, "one")
            opened.session.submit(rewind(5, conversation = true))
            val last =
                opened.session.events
                    .untilNotice()
                    .last() as Event.Notice
            assertEquals(Level.WARN, last.level)
            assertEquals("rewind: no turn T5; this session has T1..T1", last.text)
        }

    @Test
    fun aRewindWhileATurnRunsIsRefused() =
        runTest {
            val opened = open(scripted(SLOW_TURN), allowAll("slow"))
            val running = turn(opened.session, "wait")
            opened.session.events.until { it is Event.ToolCallRequested }
            opened.session.submit(rewind(1))
            val notice =
                opened.session.events
                    .until { it is Event.Notice }
                    .last() as Event.Notice
            assertEquals("rewind: a turn is running; interrupt it first", notice.text)
            opened.session.interrupt()
            running.join()
        }

    @Test
    fun undoThenRedoIsTheIdentity() =
        runTest {
            val disk = Disk()
            disk.set("a.rs" to "old")
            val opened = open(scenario("checkpoint_edit"), allowAll()) { copy(checkpointer = disk) }
            runTurn(opened, "edit a.rs and new.rs")
            // What the turn's tools wrote; the stub tool itself writes nothing.
            disk.set("a.rs" to "now", "new.rs" to "fresh")
            val edited = disk.snapshot()
            val events = opened.session.events

            opened.session.submit(Submission.Redo)
            assertTrue(events.notice().startsWith("redo: nothing to redo"))
            assertEquals(edited, disk.snapshot(), "a refused redo writes nothing")

            opened.session.submit(rewind(1))
            events.notice()
            assertEquals(mapOf("$CWD/a.rs" to "old"), disk.snapshot())

            opened.session.submit(Submission.Redo)
            assertTrue(events.notice().startsWith("rewound"))
            assertEquals(edited, disk.snapshot())

            opened.session.submit(Submission.Redo)
            assertTrue(events.notice().startsWith("redo: nothing to redo"))
            assertEquals(edited, disk.snapshot(), "a second redo does not undo the first")
        }

    @Test
    fun aSkippedRestoreCarriesItsReason() =
        runTest {
            val opened = open(scenario("checkpoint_edit"), allowAll()) { copy(checkpointer = Stuck) }
            runTurn(opened, "edit a.rs and new.rs")
            opened.session.submit(rewind(1))
            val events = opened.session.events.untilNotice()
            assertEquals(
                listOf(
                    SkippedFile("$CWD/a.rs", SkipReason.TooLarge),
                    SkippedFile("$CWD/new.rs", SkipReason.Failed("io error")),
                ),
                rewound(events).skipped,
            )
            assertEquals(
                "rewound to T1: 0 files restored, 1 too large to restore, 1 failed: io error",
                (events.last() as Event.Notice).text,
            )
        }

    @Test
    fun revertingAFileRestoresOnlyThatFile() =
        runTest {
            val disk = Disk()
            disk.set("a.rs" to "old")
            val opened = open(scenario("checkpoint_edit"), allowAll()) { copy(checkpointer = disk) }
            runTurn(opened, "edit a.rs and new.rs")
            disk.set("a.rs" to "now", "new.rs" to "fresh")
            val events = opened.session.events

            opened.session.submit(Submission.RevertFile("other.rs", toTurn = 1))
            assertEquals("revert: other.rs has no checkpoint from T1 on; left as it is", events.notice())
            opened.session.submit(Submission.RevertFile("a.rs", toTurn = 1))
            assertEquals("reverted a.rs to before T1", events.notice())
            assertEquals(mapOf("$CWD/a.rs" to "old", "$CWD/new.rs" to "fresh"), disk.snapshot())
        }

    /** A session whose turn changed `a.rs` from "old" to "now" and created `new.rs`, with the disk it wrote. */
    private suspend fun kotlinx.coroutines.test.TestScope.edited(): Pair<Opened, Disk> {
        val disk = Disk()
        disk.set("a.rs" to "old")
        val opened = open(scenario("checkpoint_edit"), allowAll()) { copy(checkpointer = disk, hunkReverter = oneHunk) }
        runTurn(opened, "edit a.rs and new.rs")
        disk.set("a.rs" to "now", "new.rs" to "fresh")
        return opened to disk
    }

    /** Hunk 0 of [path] as the review showed it over [shown]. */
    private fun revertHunk(
        path: String,
        shown: String,
    ) = Submission.RevertHunk(path, toTurn = 1, hunk = 0, nowDigest = contentDigest(shown.encodeToByteArray()))

    @Test
    fun aHunkRevertCheckpointsBeforeWriting() =
        runTest {
            val (opened, disk) = edited()
            opened.session.submit(revertHunk("a.rs", "now"))
            assertEquals("reverted hunk 0 of a.rs", opened.session.events.notice())
            assertEquals("old", disk.snapshot()["$CWD/a.rs"])
            // The bytes it overwrote are kept under a turn of the revert's own.
            val own = opened.store.checkpointList(opened.session.id).filter { it.turn == 2 }
            assertEquals(CheckpointKind.TURN, own[0].kind)
            assertEquals("$CWD/a.rs", own[1].path)
            assertNull(own[1].call)
            assertEquals("now", opened.store.get(own[1].archive!!).decodeToString())
        }

    @Test
    fun aHunkRevertOutsideTheWorkspaceIsRefused() =
        runTest {
            val (opened, disk) = edited()
            val before = disk.snapshot()
            opened.session.submit(revertHunk("../etc/passwd", ""))
            assertEquals(
                "revert hunk: ../etc/passwd is outside the workspace roots or cannot be read",
                opened.session.events.notice(),
            )
            assertEquals(before, disk.snapshot())
        }

    @Test
    fun aHunkRevertOnAStaleDigestIsRefused() =
        runTest {
            val (opened, disk) = edited()
            val before = disk.snapshot()
            // The review diffed bytes the file no longer holds.
            opened.session.submit(revertHunk("a.rs", "what Review saw"))
            assertEquals(
                "revert hunk: a.rs changed since Review showed it; review it again",
                opened.session.events.notice(),
            )
            assertEquals(before, disk.snapshot())
            assertTrue(
                opened.store.checkpointList(opened.session.id).all { it.turn < 2 },
                "a refusal checkpoints nothing",
            )
        }

    @Test
    fun aHunkRevertIsUndoneByRedo() =
        runTest {
            val (opened, disk) = edited()
            val before = disk.snapshot()
            opened.session.submit(revertHunk("a.rs", "now"))
            opened.session.events.notice()
            assertEquals("old", disk.snapshot()["$CWD/a.rs"])
            opened.session.submit(Submission.Redo)
            assertTrue(
                opened.session.events
                    .notice()
                    .startsWith("rewound"),
            )
            assertEquals(before, disk.snapshot())
        }

    @Test
    fun aConfinedRestoreIsOutsideTheRootsAndAnIoErrorFailed() {
        assertEquals(SkipReason.OutsideRoots, skipReason(ToolError.Confined("/etc/passwd", "/w")))
        assertEquals(SkipReason.Failed("io error"), skipReason(ToolError.Io))
    }

    @Test
    fun skippedFilesAreCountedByReason() {
        val skipped =
            listOf(
                SkippedFile("a", SkipReason.TooLarge),
                SkippedFile("b", SkipReason.OutsideRoots),
                SkippedFile("c", SkipReason.TooLarge),
                SkippedFile("d", SkipReason.Failed("io error")),
                SkippedFile("e", SkipReason.Failed("other")),
            )
        assertEquals(
            listOf("2 too large to restore", "1 outside the workspace roots", "2 failed: io error"),
            skipCounts(skipped),
        )
        assertTrue(skipCounts(emptyList()).isEmpty())
    }

    private companion object {
        /** One answer that calls the tool that never returns. */
        const val SLOW_TURN = """{"turn": [{"text": "waiting", "tool_calls": [{"name": "slow", "input": {}}]}]}"""
    }
}

package cox.core

import cox.protocol.CheckpointFile
import cox.protocol.CheckpointKind
import cox.protocol.Event
import cox.protocol.ItemId
import cox.protocol.ItemKind
import cox.protocol.Job
import cox.protocol.ModelId
import cox.protocol.Tier
import cox.protocol.TurnId
import kotlin.test.Test
import kotlin.test.assertEquals

private const val SECOND_TURN = 2
private const val SECOND_TURN_AT = 2
private const val TWO_FILES = 2

/** What a resumed surface's rewind timeline is built from: every main turn's start and the files it checkpointed. */
class TurnMarksTest {
    private fun turn(
        id: TurnId,
        seq: Int,
        job: Job = Job.Main,
    ): Event.TurnStarted = Event.TurnStarted(id, seq, job, Tier.CODE, ModelId("m"))

    private fun said(text: String): List<Event> {
        val item = ItemId.new()
        return listOf(Event.ItemStarted(item, ItemKind.UserMessage(text, emptyList())), Event.ItemDone(item))
    }

    private fun replied(text: String): List<Event> {
        val item = ItemId.new()
        return listOf(Event.ItemStarted(item, ItemKind.AssistantMessage(text)), Event.ItemDone(item))
    }

    private fun checkpoint(
        turn: TurnId,
        vararg paths: String,
    ): Event = Event.Checkpoint(turn, files = paths.map { CheckpointFile(it, CheckpointKind.PRE) })

    @Test
    fun eachMainTurnCountsTheFilesItCheckpointedAndOtherJobsCountNothing() {
        val (one, two, side) = listOf(TurnId.new(), TurnId.new(), TurnId.new())
        val events =
            listOf(turn(one, 1)) + said("one") + checkpoint(one, "/w/a", "/w/b") + replied("ok") +
                turn(side, 0, Job.Title) + checkpoint(side, "/w/c") +
                turn(two, SECOND_TURN) + said("two") + checkpoint(two, "/w/a") + checkpoint(two, "/w/d")
        val history = History.of(events)
        assertEquals(
            listOf(TurnMark(1, 0, files = TWO_FILES), TurnMark(SECOND_TURN, SECOND_TURN_AT, files = TWO_FILES)),
            history.turnMarks,
        )
    }

    @Test
    fun aCutTurnTakesItsCountWithIt() {
        val (one, two) = listOf(TurnId.new(), TurnId.new())
        val cut = Event.Rewound(SECOND_TURN, code = false, conversation = true, emptyList(), emptyList())
        val events =
            listOf(turn(one, 1)) + said("one") + replied("ok") + turn(two, SECOND_TURN) + said("two") + cut +
                checkpoint(two, "/w/late")
        assertEquals(listOf(TurnMark(1, 0)), History.of(events).turnMarks)
    }
}

package cox.pluginhost

import cox.pluginapi.Effects
import cox.pluginapi.EventBatch
import cox.pluginapi.NoticeLevel
import cox.pluginapi.PluginNotice
import cox.protocol.Event
import cox.protocol.Job
import cox.protocol.Level
import cox.protocol.ModelId
import cox.protocol.Tier
import cox.protocol.TurnId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** The session's event tap (the archive's `events.rs` tests). */
class PluginTapTest {
    @Test
    fun aFullRingDropsTheOldestAndCountsTheDrops() {
        var ring = PluginTap.Ring()
        repeat(PluginTap.RING + 2) { ring = ring.push(it.toULong(), JsonPrimitive(it)) }

        val (empty, batch) = ring.take()

        assertEquals(PluginTap.RING, batch?.events?.size)
        assertEquals(2uL, batch?.firstSeq)
        assertEquals(2uL, batch?.dropped)
        assertEquals(null, empty.take().second, "a take leaves nothing behind")
    }

    @Test
    fun aPluginGetsOnlyTheKindsItAskedForAndWasGranted() {
        val kinds =
            PluginTap.subscriptions(
                subscribe = listOf("turn_started", "tool_call_done", "notice"),
                granted = setOf("events:turn_started", "events:notice", "kv", "decide:route"),
            )

        assertEquals(setOf("turn_started", "notice"), kinds)
    }

    @Test
    fun beforeStartAnOfferOnlyFoldsTheContext() =
        runBlocking<Unit> {
            val context = SessionContext()
            val batches = ArrayList<EventBatch>()
            val drained = ArrayList<List<Pair<Level, String>>>()
            val tap = PluginTap(context, { listOf(Level.INFO to "queued") }, { drained += it })
            tap.attach(
                "p",
                Consumer {
                    batches += it
                    Effects()
                },
                HostEnv("p"),
                setOf("turn_started"),
                {},
            )

            tap.offer(1, turnStarted())

            assertEquals(
                "code",
                context
                    .snapshot()
                    .jsonObject["tier"]
                    ?.jsonPrimitive
                    ?.content,
            )
            assertTrue(batches.isEmpty())
            assertTrue(drained.isEmpty())
            tap.close()
        }

    @Test
    fun aSubscribedEventReachesThePluginScrubbedAndItsEffectsComeBack() =
        runBlocking<Unit> {
            val env = HostEnv("p")
            val batches = ArrayList<EventBatch>()
            val redraws = ArrayList<String>()
            val consumer =
                Consumer {
                    batches += it
                    Effects(redraw = true, notices = listOf(PluginNotice(NoticeLevel.Info, "seen")))
                }
            // The session drains nothing here, so the notice stays queued where the test reads it.
            val tap = PluginTap(SessionContext(), { emptyList() }, {})
            tap.attach("p", consumer, env, setOf("notice"), { redraws += it })
            tap.start()

            tap.offer(SEQ, Event.Notice(Level.INFO, "key sk-ant-api03-abcdefghijklmnopqrstuvwx"))
            tap.offer(SEQ + 1, turnStarted())
            withContext(Dispatchers.Default) {
                withTimeout(WAIT) { while (redraws.isEmpty()) delay(POLL) }
            }

            val batch = batches.single()
            assertEquals(SEQ.toULong(), batch.firstSeq)
            val text =
                batch.events
                    .single()
                    .jsonObject
                    .getValue("text")
                    .jsonPrimitive.content
            assertTrue("sk-ant" !in text, "a plugin sees the event as the rollout would after redaction")
            assertEquals(listOf("p"), redraws)
            assertEquals(listOf(Level.INFO to "seen"), env.takeNotices())
            tap.close()
        }

    @Test
    fun noticesAreDrainedAfterEachEventButNeverAfterANotice() =
        runBlocking<Unit> {
            val drained = ArrayList<List<Pair<Level, String>>>()
            val tap = PluginTap(SessionContext(), { listOf(Level.WARN to "queued") }, { drained += it })
            tap.start()

            tap.offer(1, Event.Notice(Level.INFO, "a notice"))
            tap.offer(2, turnStarted())

            assertEquals(listOf(listOf(Level.WARN to "queued")), drained)
            tap.close()
        }

    private fun turnStarted(): Event =
        Event.TurnStarted(TurnId.new(), 1, Job.Main, Tier.CODE, ModelId("claude-sonnet-5"))

    private companion object {
        const val SEQ = 7L
        val WAIT = 5.seconds
        val POLL = 10.milliseconds
    }
}

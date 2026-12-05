package cox.cli

import cox.store.testkit.withHome
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.TimeSource

/**
 * Jev's call-out when api.typesafe.ai fails or the user's `[providers.typesafe]` table reshapes it (the archive's
 * `plugins_jev.rs`): every failure fails open, so the scripted `write` still runs.
 */
class JevFailureRunTest {
    @Test
    fun a401IsOneNoticeAndTheCallFailsOpen() =
        withHome { root ->
            Typesafe("401 Unauthorized", "bad key").use { server ->
                val rig = JevRig(root, server, JevRig.writes("a.txt"))
                rig.run()

                assertEquals(1, server.requests.size, "a 401 is not retried")
                val notice = rig.notices().single()
                assertTrue("decision skipped" in notice && "401" in notice, notice)
                assertTrue(rig.wrote("a.txt"), "fail open: the write still runs")
                assertTrue(rig.jevRows().isEmpty())
            }
        }

    @Test
    fun a529IsRetriedMaxRetriesTimes() =
        withHome { root ->
            Typesafe("529 Overloaded", "{}").use { server ->
                val rig = JevRig(root, server, JevRig.writes("a.txt"))
                rig.run()

                // `[providers.typesafe] max_retries = 2`: the first try and two more.
                assertEquals(3, server.requests.size)
                assertEquals(1, rig.notices().count { "decision skipped" in it }, "${rig.notices()}")
                assertTrue(rig.wrote("a.txt"))
            }
        }

    @Test
    fun threeFailuresTurnTheDecideExportOff() =
        withHome { root ->
            Typesafe("401 Unauthorized", "").use { server ->
                val rig = JevRig(root, server, JevRig.writes("a.txt", "b.txt", "c.txt", "d.txt"))
                rig.run()

                assertEquals(3, server.requests.size, "the fourth is never asked")
                val notices = rig.notices()
                assertEquals(1, notices.count { "decision skipped" in it }, "$notices")
                assertTrue(notices.any { "cox_decide disabled for this session after 3 failures" in it }, "$notices")
                assertTrue(listOf("a.txt", "b.txt", "c.txt", "d.txt").all(rig::wrote))
            }
        }

    @Test
    fun theTypesafeTableOverridesThePluginsKeyTimeoutAndRetries() =
        withHome { root ->
            // The reply outlives `timeout_s`, so the call ends on the table's deadline; `max_retries = 0` sends one.
            Typesafe.risk(items = 1, high = false, inputTokens = 10, delayMs = 4_000).use { server ->
                val table = "api_key_env = \"JEV_TABLE_KEY\"\ntimeout_s = 1\nmax_retries = 0\n"
                val rig = JevRig(root, server, JevRig.writes("a.txt"), table = table)
                val started = TimeSource.Monotonic.markNow()
                rig.run()

                val request = server.requests.single()
                assertEquals(listOf("Bearer $JEV_TABLE_KEY"), request.header("authorization"))
                assertTrue(started.elapsedNow().inWholeSeconds < 4, "${started.elapsedNow()}")
                assertEquals(1, rig.notices().count { "decision skipped" in it }, "${rig.notices()}")
                assertTrue(rig.wrote("a.txt"), "fail open: the write still runs")
                assertTrue(JEV_TABLE_KEY !in rig.rolloutText())
            }
        }
}

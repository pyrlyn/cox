package cox.cli

import cox.protocol.Decision
import cox.protocol.Event
import cox.protocol.ProviderId
import cox.protocol.Risk
import cox.protocol.StopReason
import cox.store.testkit.withHome
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The jev fixture as a provider section and as the `risk` advisor, end to end and offline (the archive's
 * `plugins_jev.rs`): the real command line installs the committed package into a scratch home,
 * `[providers.typesafe] base_url` points it at a server on 127.0.0.1, and a scripted `write` in `auto` mode asks the
 * `risk` point, which Jev answers through a call-out on its own `typesafe` section.
 */
class JevRiskRunTest {
    @Test
    fun aJevRequestCarriesTheBearerTheHostAddsAndNeverTheKeyInItsBody() =
        withHome { root ->
            Typesafe.risk(items = 1, high = false, inputTokens = 10).use { server ->
                val rig = JevRig(root, server, JevRig.writes("a.txt"))
                val ran = rig.run()

                assertEquals(1, server.requests.size, "${ran.exit} ${ran.out} ${ran.err} ${rig.rolloutText()}")
                val request = server.requests.single()
                assertEquals("POST /v1/systemone HTTP/1.1", request.line, rig.notices().toString())
                assertEquals(listOf("Bearer $JEV_KEY"), request.header("authorization"))
                val body = request.json()
                assertEquals("jev-1.13.0", body.getValue("model").jsonPrimitive.content)
                val item =
                    body
                        .getValue("state")
                        .jsonObject
                        .getValue("items")
                        .jsonArray[0]
                        .jsonObject
                assertEquals("write", item.getValue("tool").jsonPrimitive.content)
                val severity =
                    body
                        .getValue("questions")
                        .jsonObject
                        .getValue("0.severity")
                        .jsonObject
                assertEquals("score", severity.getValue("type").jsonPrimitive.content)
                // The guest built the body; only the host's header carries the key.
                assertTrue(JEV_KEY !in request.body, request.body)
                assertTrue(JEV_KEY !in rig.rolloutText())
                // Low answers are no advice: raise or nothing.
                assertTrue(rig.events().none { it is Event.Advised }, rig.rolloutText())
                assertTrue(rig.wrote("a.txt"))
            }
        }

    @Test
    fun aJevCallWritesAUsageRowPricedByThePluginsOwnModelRow() =
        withHome { root ->
            Typesafe.risk(items = 1, high = false, inputTokens = 1_000_000).use { server ->
                val rig = JevRig(root, server, JevRig.writes("a.txt"))
                rig.run()

                val row = rig.jevRows().single()
                assertEquals(ProviderId.Plugin("typesafe"), row.provider)
                assertEquals("jev-1.13.0", row.model.value)
                assertEquals(1_000_000, row.usage.inputTokens)
                // $0.042 per million comes from the plugin's own `[[models]]` row: no built-in row prices jev-1.13.0.
                assertTrue(abs(row.usage.costUsd - 0.042) < 1e-9, "$row")
            }
        }

    @Test
    fun aJevCallOverTheBudgetStopsTheSessionAndTheStaticPickStands() =
        withHome { root ->
            // $8.40 against the default $5 session cap. Every batch follows a main call that passes the same gate, so
            // no second question is asked over the cap: the session stops on its budget instead.
            Typesafe.risk(items = 1, high = false, inputTokens = 200_000_000).use { server ->
                val rig = JevRig(root, server, JevRig.writes("a.txt", "b.txt"))
                rig.run()

                assertEquals(1, server.requests.size)
                assertEquals(1, rig.jevRows().size)
                assertTrue(rig.notices().none { "decision skipped" in it }, "${rig.notices()}")
                val stops = rig.events().filterIsInstance<Event.TurnDone>().map { it.stop }
                assertEquals(listOf<StopReason>(StopReason.Budget), stops, rig.rolloutText())
                assertTrue(rig.wrote("a.txt"), "the static pick stands")
                assertTrue(!rig.wrote("b.txt"), "no batch runs past the cap")
            }
        }

    @Test
    fun aHighRiskAnswerAsksAndHeadlessDenies() =
        withHome { root ->
            Typesafe.risk(items = 1, high = true, inputTokens = 10).use { server ->
                // A one-second driver deadline, so the raised call's ask is denied without stalling the test.
                val rig = JevRig(root, server, JevRig.writes("a.txt"), permissions = "\n[hooks]\ntimeout_s = 1\n")
                rig.run("--approve", "on-failure")

                assertEquals(1, server.requests.size)
                val events = rig.events()
                val asked = events.filterIsInstance<Event.ApprovalRequired>().single()
                assertEquals(Risk.DESTRUCTIVE, asked.call.risk)
                assertIs<Decision.Deny>(events.filterIsInstance<Event.ApprovalDecided>().single().decision)
                val advised = events.filterIsInstance<Event.Advised>().single()
                assertEquals("jev" to true, advised.plugin to advised.applied)
                assertTrue("external 0.90" in advised.advice.note.orEmpty(), "the probabilities: ${advised.advice}")
                assertTrue(!rig.wrote("a.txt"))
            }
        }

    @Test
    fun aLowRiskAnswerLeavesTheCallAllowed() =
        withHome { root ->
            Typesafe.risk(items = 1, high = false, inputTokens = 10).use { server ->
                val rig = JevRig(root, server, JevRig.writes("a.txt"), permissions = "\n[hooks]\ntimeout_s = 1\n")
                rig.run("--approve", "on-failure")

                assertEquals(1, server.requests.size)
                val events = rig.events()
                assertTrue(events.none { it is Event.ApprovalRequired || it is Event.Advised }, rig.rolloutText())
                assertEquals(1, events.count { it is Event.ToolCallDone })
                assertTrue(rig.wrote("a.txt"))
            }
        }

    @Test
    fun aLateRiskAnswerLeavesTheCallAllowedWithANotice() =
        withHome { root ->
            Typesafe.risk(items = 1, high = true, inputTokens = 10, delayMs = 2_000).use { server ->
                val decide = "risk = \"jev\"\nrisk_ms = 200\n"
                val rig = JevRig(root, server, JevRig.writes("a.txt"), decide = decide)
                rig.run()

                val events = rig.events()
                assertTrue(events.none { it is Event.ApprovalRequired || it is Event.Advised }, rig.rolloutText())
                val late = "plugin jev gave no risk advice within 200 ms; the classifier's risk stands"
                assertEquals(1, events.filterIsInstance<Event.Notice>().count { it.text == late }, rig.rolloutText())
                assertTrue(rig.wrote("a.txt"))
            }
        }

    @Test
    fun oneJevRequestPerToolBatch() =
        withHome { root ->
            Typesafe.risk(items = 3, high = false, inputTokens = 10).use { server ->
                val rig = JevRig(root, server, JevRig.batch("a.txt", "b.txt", "c.txt"))
                rig.run()

                val body = server.requests.single().json()
                val items =
                    body
                        .getValue("state")
                        .jsonObject
                        .getValue("items")
                        .jsonArray
                assertEquals(3, items.size, "$body")
                assertEquals(
                    "b.txt",
                    items[1]
                        .jsonObject
                        .getValue("subject")
                        .jsonPrimitive.content
                        .substringAfterLast('/'),
                )
                assertEquals(12, body.getValue("questions").jsonObject.size, "$body")
                assertEquals(3, rig.events().count { it is Event.ToolCallDone })
            }
        }
}

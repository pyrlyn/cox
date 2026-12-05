package cox.cli

import cox.pluginapi.DecidePoint
import cox.protocol.Event
import cox.protocol.Job
import cox.protocol.Tier
import cox.store.testkit.withHome
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The jev fixture as the `route` advisor and in `cox plugin list`, end to end and offline (the archive's
 * `plugins_jev.rs`): one user turn that writes a file and stops, two scripted provider calls and one `route` question.
 */
class JevRouteRunTest {
    @Test
    fun cheapAtHighConfidenceMovesBothCallsOfTheTurnDown() =
        withHome { root ->
            Typesafe.route("cheap", 0.9, 0.1).use { server ->
                val rig = JevRig(root, server, JevRig.writes("a.txt"), decide = JevRig.ROUTE)
                rig.run()

                val tiers = mainTiers(rig)
                assertTrue(tiers.size >= 2 && tiers.all { it == Tier.CHEAP }, "$tiers ${rig.rolloutText()}")
                val advised = rig.events().filterIsInstance<Event.Advised>().single()
                assertEquals(DecidePoint.Route, advised.point)
                assertEquals("jev" to true, advised.plugin to advised.applied)
                val body = server.requests.single().json()
                assertEquals(
                    "write them",
                    body
                        .getValue("state")
                        .jsonObject
                        .getValue("prompt")
                        .jsonPrimitive.content,
                )
                val questions = body.getValue("questions").jsonObject
                assertEquals(
                    "choice",
                    questions
                        .getValue("tier")
                        .jsonObject
                        .getValue("type")
                        .jsonPrimitive.content,
                )
                assertEquals(
                    "noul",
                    questions
                        .getValue("wants_depth")
                        .jsonObject
                        .getValue("type")
                        .jsonPrimitive.content,
                )
            }
        }

    @Test
    fun belowJevsConfidenceGateTheTurnStaysOnCode() =
        withHome { root ->
            Typesafe.route("cheap", 0.7, 0.1).use { server ->
                val rig = JevRig(root, server, JevRig.writes("a.txt"), decide = JevRig.ROUTE)
                rig.run()

                val tiers = mainTiers(rig)
                assertTrue(tiers.isNotEmpty() && tiers.all { it == Tier.CODE }, "$tiers ${rig.rolloutText()}")
            }
        }

    @Test
    fun thinkIsIgnoredAndTheStaticPickRuns() =
        withHome { root ->
            Typesafe.route("think", 0.95, 0.0).use { server ->
                val rig = JevRig(root, server, JevRig.writes("a.txt"), decide = JevRig.ROUTE)
                rig.run()

                val tiers = mainTiers(rig)
                assertTrue(tiers.isNotEmpty() && tiers.all { it == Tier.CODE }, "$tiers ${rig.rolloutText()}")
                assertTrue(rig.events().none { it is Event.Advised }, rig.rolloutText())
            }
        }

    @Test
    fun pluginListShowsTheProviderAndModelContributions() =
        withHome { root ->
            Typesafe.route("cheap", 0.9, 0.1).use { server ->
                val rig = JevRig(root, server, "")
                val row = rig.scratch.listJson().row()

                assertEquals("jev", row.text("id"))
                assertEquals(JsonArray(listOf(JsonPrimitive("typesafe"))), row.getValue("providers"))
                assertEquals(
                    JsonArray(listOf(JsonPrimitive("jev-1.13.0"), JsonPrimitive("jev-latest"))),
                    row.getValue("models"),
                )
                assertTrue(server.requests.isEmpty())
            }
        }

    private fun mainTiers(rig: JevRig): List<Tier> = rig.rows().filter { it.job == Job.Main }.map { it.tier }
}

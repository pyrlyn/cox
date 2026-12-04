package cox.cli

import cox.protocol.Effort
import cox.protocol.Job
import cox.protocol.ModelId
import cox.protocol.ProviderId
import cox.protocol.SessionId
import cox.protocol.SessionRow
import cox.protocol.Tier
import cox.protocol.Usage
import cox.protocol.UsageRow
import cox.store.SqliteStore
import cox.store.testkit.withHome
import cox.store.testkit.withStore
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** `cox sessions` as the command line reads it, against a store in a scratch home. */
class SessionsCommandTest {
    private fun row(
        id: SessionId,
        title: String? = null,
        parent: SessionId? = null,
    ) = SessionRow(id, "", "/tmp/work", "work", title, parent, "")

    private suspend fun SqliteStore.seed(vararg sessions: SessionRow) = sessions.forEach { sessionCreate(it) }

    @Test
    fun anEmptyStoreHasNoSessions() =
        withHome { root ->
            val ran = Scratch(root).cox("sessions")
            assertEquals(EXIT_OK, ran.exit, "${ran.err}")
            assertEquals(listOf("No sessions found"), ran.out)
        }

    @Test
    fun theListShowsAForkUnderItsParentAndHonoursTheLimit() =
        withHome { root ->
            val scratch = Scratch(root)
            val (parent, fork, other) = List(3) { SessionId.new() }
            withStore(scratch.home) {
                it.seed(row(parent, "auth work"), row(fork, parent = parent), row(other))
            }
            val ran = scratch.cox("sessions")
            assertEquals(EXIT_OK, ran.exit, "${ran.err}")
            assertTrue(ran.out[0].startsWith("ID".padEnd(30) + " TITLE"), ran.out[0])
            assertEquals("-".repeat(104), ran.out[1])
            assertEquals(HEADER_LINES + 3, ran.out.size, "${ran.out}")
            assertTrue(ran.out.any { it.startsWith("└ ${fork.value}") }, "${ran.out}")
            assertTrue(ran.out.any { "auth work" in it }, "${ran.out}")
            assertEquals(HEADER_LINES + 1, scratch.cox("sessions", "--limit", "1").out.size)
        }

    /** Ported from `sessions_grep_finds_a_scripted_run`, with the index filled directly: no run exists yet. */
    @Test
    fun grepListsTheSessionsWhoseTextMatchesWithTheirHits() =
        withHome { root ->
            val scratch = Scratch(root)
            val (hit, miss) = List(2) { SessionId.new() }
            withStore(scratch.home) { store ->
                store.seed(row(hit, "auth"), row(miss))
                store.rolloutIndex(hit, 1, "the auth module handles login with sessions")
                store.rolloutIndex(hit, 2, "unrelated filler words here")
                store.rolloutIndex(miss, 1, "nothing to see")
            }
            val ran = scratch.cox("sessions", "--grep", "auth login")
            assertEquals(EXIT_OK, ran.exit, "${ran.err}")
            assertEquals(HEADER_LINES + 2, ran.out.size, "${ran.out}")
            assertTrue(ran.out[HEADER_LINES].startsWith(hit.value), ran.out[HEADER_LINES])
            assertTrue(ran.out.last().startsWith("  turn 1: "), ran.out.last())
        }

    @Test
    fun grepForNothingStillPrintsTheTable() =
        withHome { root ->
            val scratch = Scratch(root)
            withStore(scratch.home) { it.seed(row(SessionId.new())) }
            val ran = scratch.cox("sessions", "--grep", "no-such-term-xyz")
            assertEquals(EXIT_OK, ran.exit, "${ran.err}")
            assertEquals(HEADER_LINES, ran.out.size, "${ran.out}")
        }

    @Test
    fun oneSessionPrintsItsRecordAndWhatItCost() =
        withHome { root ->
            val scratch = Scratch(root)
            val id = SessionId.new()
            val used = SessionId.new()
            withStore(scratch.home) { store ->
                store.seed(row(id, "fix"), row(used, "paid"))
                store.usageInsert(usage(used))
            }
            val bare = scratch.cox("sessions", id.value)
            assertEquals(EXIT_OK, bare.exit, "${bare.err}")
            assertEquals("id".padEnd(12) + " ${id.value}", bare.out[0])
            assertTrue(bare.out.any { it == "turns".padEnd(12) + " 0" }, "${bare.out}")
            assertEquals(listOf("", "No usage recorded for this session"), bare.out.takeLast(2))

            val paid = scratch.cox("sessions", used.value)
            assertTrue(paid.out.any { it.startsWith("PROVIDER") && it.endsWith(" COST") }, "${paid.out}")
            assertTrue(paid.out.last().startsWith("anthropic".padEnd(12) + " claude-sonnet-5"), paid.out.last())
            assertTrue(paid.out.last().endsWith(" $0.0100"), paid.out.last())
        }

    @Test
    fun jsonCarriesTheRowsAndTheHits() =
        withHome { root ->
            val scratch = Scratch(root)
            val id = SessionId.new()
            withStore(scratch.home) {
                it.seed(row(id))
                it.rolloutIndex(id, 2, "needle in a haystack")
            }
            val listed = Json.parseToJsonElement(scratch.cox("sessions", "--json").out.joinToString("\n")).jsonObject
            assertEquals(listOf("sessions", "hits"), listed.keys.toList())
            val first =
                listed
                    .getValue("sessions")
                    .jsonArray
                    .single()
                    .jsonObject
            assertEquals(id.value, first.getValue("id").jsonPrimitive.content)
            assertEquals("untitled", first.getValue("title").jsonPrimitive.content)
            assertEquals(0, first.getValue("depth").jsonPrimitive.int)

            val grepped = scratch.cox("sessions", "--grep", "needle", "--json").out.joinToString("\n")
            val grep = Json.parseToJsonElement(grepped)
            val hit =
                grep.jsonObject
                    .getValue("hits")
                    .jsonArray
                    .single()
                    .jsonObject
            assertEquals(2, hit.getValue("turn").jsonPrimitive.int)
            assertEquals(id.value, hit.getValue("session_id").jsonPrimitive.content)

            val detail = Json.parseToJsonElement(scratch.cox("sessions", id.value, "--json").out.joinToString("\n"))
            assertEquals(
                0,
                detail.jsonObject
                    .getValue("by_model")
                    .jsonArray.size,
            )
        }

    @Test
    fun badInputFailsTheWayTheArchiveDid() =
        withHome { root ->
            val scratch = Scratch(root)
            val unknown = scratch.cox("sessions", SessionId.new().value)
            assertEquals(EXIT_FAILURE, unknown.exit)
            assertTrue(unknown.err.single().startsWith("Error: "), "${unknown.err}")
            assertEquals(listOf("Error: invalid session id 'x'"), scratch.cox("sessions", "x").err)

            val id = SessionId.new().value
            val usage =
                mapOf(
                    listOf(id, "--grep", "q") to "error: the argument '[ID]' cannot be used with '--grep <QUERY>'",
                    listOf("--limit", "many") to "error: invalid value 'many' for '--limit <N>'",
                    listOf("--limit") to "error: a value is required for '--limit <N>' but none was supplied",
                )
            for ((arguments, message) in usage) {
                val ran = scratch.cox(listOf("sessions") + arguments)
                assertEquals(EXIT_USAGE, ran.exit, "$arguments")
                assertTrue(ran.err.first().startsWith(message), "$arguments: ${ran.err}")
            }
        }

    private companion object {
        /** The column heads and the rule under them. */
        const val HEADER_LINES = 2
    }

    private fun usage(session: SessionId) =
        UsageRow(
            session,
            1,
            Job.Main,
            Tier.CODE,
            ProviderId.Anthropic,
            ModelId("claude-sonnet-5"),
            Effort.HIGH,
            Usage(100, 5, 0, 0, estimated = false, costUsd = 0.01, latencyMs = 1),
        )
}

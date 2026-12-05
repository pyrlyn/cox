package cox.session

import cox.pluginapi.CloudAgentDecl
import cox.pluginapi.CloudBackend
import cox.protocol.Config
import cox.protocol.CoreError
import cox.protocol.CoreException
import cox.protocol.Event
import cox.protocol.ExternalAgent
import cox.protocol.ItemKind
import cox.protocol.PermissionMode
import cox.protocol.SessionId
import cox.protocol.StopReason
import cox.protocol.TaskId
import cox.protocol.TaskTurn
import cox.protocol.TurnId
import cox.protocol.Usage
import cox.provider.Credentials
import cox.provider.testkit.FakeReply
import cox.provider.testkit.FakeTransport
import cox.store.SqliteStore
import cox.store.cloudRuns
import cox.store.testkit.withHome
import cox.store.testkit.withStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.io.files.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

/** A repository whose `origin` is [origin], on `main`, whose `HEAD` is on `origin` only when [pushed]. */
private class FakeRepo(
    private val origin: String?,
    private val pushed: Boolean = true,
) : GitRead {
    override suspend fun git(
        cwd: String,
        args: List<String>,
    ): String? =
        when (args.take(2)) {
            listOf("remote", "get-url") -> origin?.let { "$it\n" }
            listOf("rev-parse", "--verify") -> "0123456789abcdef0123\n"
            listOf("symbolic-ref", "--short") -> "main\n"
            listOf("for-each-ref", "--contains") -> if (pushed) "refs/remotes/origin/main\n" else ""
            else -> null
        }
}

class CloudAgentsTest {
    private val decl = CloudAgentDecl("cursor-cloud", CloudBackend.Cursor)
    private val key = Credentials({ if (it == "CURSOR_API_KEY") "test-cursor-key" else null }, { null })

    private fun config(vararg allow: String): Config =
        Config().let {
            val deny = it.permissions.deny + "CloudAgent(acme/secret)"
            it.copy(permissions = it.permissions.copy(allow = allow.toList(), deny = deny))
        }

    private fun drivers(
        store: Pair<SqliteStore, Path>,
        wire: FakeTransport,
        repo: GitRead,
        config: Config = config("CloudAgent(acme/widgets)"),
        credentials: Credentials = key,
    ): Pair<List<ExternalAgent>, List<String>> {
        val (db, home) = store
        val site = CloudSite(SessionId.new(), Places("/work", home), db.cloudRuns(), repo, wire, credentials)
        return cloudDrivers(listOf(decl), config, site)
    }

    private suspend fun task(
        driver: ExternalAgent,
        events: MutableList<Event> = ArrayList(),
        turn: TurnId = TurnId.new(),
    ): Usage? = driver.taskTurn(TaskTurn(TaskId.new(), PermissionMode.AUTO), turn, "work", { events += it })

    private fun fixture(name: String): FakeReply = FakeReply.body(CloudRunFixtures.files.getValue(name))

    @Test
    fun aRecordedRunIsTheTasksAnswerWithItsTokensAndItsRow() =
        withHome { home ->
            withStore(home) { store ->
                val wire = FakeTransport(fixture("create_agent.json"), fixture("stream.sse"), fixture("usage.json"))
                val repo = FakeRepo("https://user:ghp_secret@github.com/acme/widgets.git")
                val driver = drivers(store to home, wire, repo).first.single()
                val events = ArrayList<Event>()
                val turn = TurnId.new()

                val usage = task(driver, events, turn)

                val answer = events.filterIsInstance<Event.ItemStarted>().single().kind
                assertEquals(ItemKind.AssistantMessage("The race is in the retry loop."), answer, "thinking left out")
                assertEquals(Event.TurnDone(turn, StopReason.EndTurn), events.last())
                val tokens =
                    usage?.let { listOf(it.inputTokens, it.outputTokens, it.cacheReadTokens, it.cacheWriteTokens) }
                assertEquals(listOf(120, 45, 60, 30), tokens, "the run's own entry, not the agent's total")
                assertEquals(0.0, usage?.costUsd)
                val (create, stream, report) = wire.calls
                assertEquals("https://api.cursor.com/v1/agents", create.url)
                val repos =
                    Json
                        .parseToJsonElement(create.body.orEmpty())
                        .jsonObject
                        .getValue("repos")
                        .jsonArray
                val sent = repos.single().jsonObject
                assertEquals("https://github.com/acme/widgets", sent.getValue("url").jsonPrimitive.content)
                assertEquals("main", sent.getValue("startingRef").jsonPrimitive.content)
                assertFalse("ghp_secret" in create.body.orEmpty())
                assertEquals("https://api.cursor.com/v1/agents/bc-e2e/runs/run-e2e/stream", stream.url)
                assertEquals("https://api.cursor.com/v1/agents/bc-e2e/usage", report.url)
                val row = store.cloudRuns().get("cursor", "run-e2e")
                assertEquals("FINISHED", row?.status)
                assertEquals(true, row?.terminal)
                assertEquals("acme/widgets", row?.repository)
                assertEquals(true, row?.usageRecorded, "the usage is claimed once")
            }
        }

    @Test
    fun anUnpushedHeadIsSaidInTheAnswerAndAnAgentsEscapesAreDropped() =
        withHome { home ->
            withStore(home) { store ->
                val stream =
                    "event: assistant\ndata: {\"text\":\"Hello \\u001b[31mworld\"}\n\n" +
                        "event: result\ndata: {\"runId\":\"run-e2e\",\"status\":\"FINISHED\"}\n\n"
                val wire = FakeTransport(fixture("create_agent.json"), FakeReply.body(stream), FakeReply.error(401))
                val driver = drivers(store to home, wire, FakeRepo("git@github.com:acme/widgets.git", pushed = false))
                val events = ArrayList<Event>()

                val usage = task(driver.first.single(), events)

                val kind = events.filterIsInstance<Event.ItemStarted>().single().kind
                val text = (kind as ItemKind.AssistantMessage).text
                assertTrue(text.startsWith("Warning: local HEAD 0123456789ab is not on origin"), text)
                assertTrue("Hello" in text && "world" in text && '\u001b' !in text, text)
                assertNull(usage, "a usage read that failed is left for a resume")
                assertEquals(false, store.cloudRuns().get("cursor", "run-e2e")?.usageRecorded)
            }
        }

    @Test
    fun aRemoteThatIsNotGithubIsRefusedBeforeAnyRequest() =
        withHome { home ->
            withStore(home) { store ->
                val wire = FakeTransport()
                val driver = drivers(store to home, wire, FakeRepo("https://gitlab.com/acme/widgets.git"))

                val refused = assertFailsWith<CoreException> { task(driver.first.single()) }

                val error = assertIs<CoreError.ExternalAgentRefused>(refused.error)
                assertTrue("GitHub" in error.message, error.message)
                assertEquals(emptyList(), wire.calls)
            }
        }

    @Test
    fun aDenyAndAnUnansweredAskBothStopTheRunBeforeAnyRequest() =
        withHome { home ->
            withStore(home) { store ->
                val wire = FakeTransport()
                val secret = drivers(store to home, wire, FakeRepo("https://github.com/acme/secret.git"), config())
                val widgets = drivers(store to home, wire, FakeRepo("https://github.com/acme/widgets", false), config())

                val denied = assertFailsWith<CoreException> { task(secret.first.single()) }.message.orEmpty()
                val asked = assertFailsWith<CoreException> { task(widgets.first.single()) }.message.orEmpty()

                assertTrue("CloudAgent(acme/secret)" in denied, denied)
                assertTrue("Run a cloud agent on acme/widgets?" in asked, asked)
                assertTrue("Starting ref: main" in asked, asked)
                assertTrue("is not on origin" in asked, asked)
                assertTrue("`CloudAgent(acme/widgets)` in your own config's `permissions.allow`" in asked, asked)
                assertEquals(emptyList(), wire.calls)
            }
        }

    @Test
    fun aTurnOutsideATaskIsRefused() =
        withHome { home ->
            withStore(home) { store ->
                val wire = FakeTransport()
                val driver = drivers(store to home, wire, FakeRepo("https://github.com/acme/widgets")).first.single()

                val refused = assertFailsWith<CoreException> { driver.turn(TurnId.new(), "work") {} }

                assertEquals(
                    CoreError.ExternalAgentRefused("cursor-cloud", "a cloud agent runs only as a background task"),
                    refused.error,
                )
                assertTrue(driver.backgroundOnly)
                assertEquals("cursor:auto", driver.ledgerModel)
                assertEquals(emptyList(), wire.calls)
            }
        }

    @Test
    fun cancellingTheTaskCancelsTheRunOnTheBackend() =
        withHome { home ->
            withStore(home) { store ->
                val running = "event: status\ndata: {\"status\":\"RUNNING\"}\n\n".encodeToByteArray()
                val stalled = FakeReply(chunks = listOf(running), hangs = true)
                val wire = FakeTransport(fixture("create_agent.json"), stalled, FakeReply.body("""{"id":"run-e2e"}"""))
                val driver = drivers(store to home, wire, FakeRepo("git@github.com:acme/widgets.git")).first.single()

                coroutineScope {
                    val turn = async { task(driver) }
                    // The store works on its own thread: wait in real time until the run is being streamed.
                    repeat(POLLS) { if (wire.calls.size < 2) withContext(Dispatchers.Default) { delay(POLL) } }
                    turn.cancel()
                    turn.join()
                }

                val cancel = wire.calls.last()
                assertEquals("https://api.cursor.com/v1/agents/bc-e2e/runs/run-e2e/cancel", cancel.url)
                assertEquals("POST", cancel.method)
                val row = store.cloudRuns().get("cursor", "run-e2e")
                assertEquals("CANCELLED", row?.status)
                assertEquals(true, row?.terminal)
            }
        }

    @Test
    fun anEntryWithoutItsKeyIsLeftOutWithAWarning() =
        withHome { home ->
            withStore(home) { store ->
                val none = Credentials.NONE
                val (drivers, leftOut) = drivers(store to home, FakeTransport(), FakeRepo(null), credentials = none)

                assertEquals(emptyList(), drivers)
                assertEquals(listOf("cloud agent cursor-cloud left out: CURSOR_API_KEY is not set"), leftOut)
            }
        }

    private companion object {
        const val POLLS = 500
        val POLL = 10.milliseconds
    }

    @Test
    fun onlyTheOwnerAndTheRepositoryOfAGithubRemoteLeave() {
        for (raw in listOf(
            "https://user:ghp_secret@github.com/acme/widgets.git",
            "https://x-access-token:p@ss@GitHub.com:443/acme/widgets/?token=1#frag",
            "ssh://git@github.com/acme/widgets.git",
            "git@github.com:acme/widgets.git",
            "http://github.com/acme/widgets",
        )) {
            assertEquals(Remote("acme/widgets", "https://github.com/acme/widgets"), parseGithub(raw), raw)
        }
        for (raw in listOf(
            "https://gitlab.com/acme/widgets.git",
            "https://github.com.evil.test/acme/widgets",
            "https://evil.test/github.com/acme/widgets",
            "git@bitbucket.org:acme/widgets.git",
            "file:///srv/acme/widgets",
            "/srv/acme/widgets",
            "https://github.com/acme/widgets/tree/main",
        )) {
            assertNull(parseGithub(raw), raw)
        }
    }
}

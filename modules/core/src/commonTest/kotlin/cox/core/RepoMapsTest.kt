package cox.core

import cox.protocol.Archive
import cox.protocol.ArchiveId
import cox.protocol.ArchivePut
import cox.protocol.CallId
import cox.protocol.Config
import cox.protocol.ContextConfig
import cox.protocol.Event
import cox.protocol.Job
import cox.protocol.PermissionMode
import cox.protocol.PermissionsConfig
import cox.protocol.ProviderEvent
import cox.protocol.RepoMapReason
import cox.protocol.RepoMapper
import cox.protocol.SlashCommand
import cox.protocol.StoreError
import cox.protocol.StoreException
import cox.protocol.Submission
import cox.protocol.Workspace
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val INSTRUCTIONS = 2
private const val BUDGET = 100
private const val MANY = 6

// Long enough to pass as a summary too.
private val ANSWER = "ok ".repeat(200)

/**
 * Offers two files and lists those it may open. The first line numbers the drawing, so a map drawn anew differs
 * unless [frozen], which stands for a tree that did not change.
 */
private class FakeMapper(
    private val frozen: Boolean = false,
) : RepoMapper {
    var drawn = 0
    val asked = ArrayList<Pair<Workspace, Int>>()

    override suspend fun map(
        workspace: Workspace,
        budgetBytes: Int,
        admits: (path: String) -> Boolean,
    ): String {
        asked += workspace to budgetBytes
        drawn += 1
        val files = listOf("src/lib.rs", "secrets/key.txt").filter(admits)
        return (listOf("v${if (frozen) 1 else drawn}") + files).joinToString("") { "$it\n" }
    }
}

/** When the repo map is drawn, kept, read back and replaced (the archive's `repomap.rs`). */
class RepoMapsTest {
    private val model = Staged(*Array(MANY) { { say(ANSWER) } })
    private val on = testConfig().copy(context = ContextConfig(keepTurns = 1, repomapBudgetTokens = BUDGET))

    private suspend fun opened(
        mapper: RepoMapper?,
        config: Config = on,
        tweak: SessionSetup.() -> SessionSetup = { this },
    ): Opened = open(model, config) { copy(repoMapper = mapper).tweak() }

    private suspend fun TestScope.turns(
        opened: Opened,
        vararg texts: String,
    ) = texts.forEach { runTurn(opened, it) }

    private fun instructions(): List<String> =
        model.requests.filter { it.job == Job.Main }.map { it.system[INSTRUCTIONS].text }

    private suspend fun recorded(opened: Opened): List<Event> = opened.store.rolloutRead(opened.session.id).events

    private suspend fun built(opened: Opened): List<RepoMapReason> =
        recorded(opened).filterIsInstance<Event.RepoMapBuilt>().map { it.reason }

    private suspend fun command(
        opened: Opened,
        vararg args: String,
    ): String {
        opened.session.submit(Submission.Command(SlashCommand("repomap", args.toList())))
        return recorded(opened).filterIsInstance<Event.Notice>().last().text
    }

    private fun map(
        version: Int,
        vararg files: String = arrayOf("src/lib.rs", "secrets/key.txt"),
    ): String = "\n<repo_map>\nv$version\n${files.joinToString("\n")}\n</repo_map>"

    @Test
    fun theMapIsDrawnOnceAndEndsTheInstructionsBlock() =
        runTest {
            val mapper = FakeMapper()
            val opened = opened(mapper) { copy(stable = Stable("rules", "skills", "facts")) }
            turns(opened, "one", "two")

            assertEquals(listOf(Workspace(CWD, listOf(CWD)) to BUDGET * 4), mapper.asked)
            val (first, second) = instructions()
            assertTrue(first.endsWith("\nrules\nskills\nfacts${map(1)}"), first)
            assertEquals(first, second)
            val event = recorded(opened).filterIsInstance<Event.RepoMapBuilt>().single()
            val text = opened.store.get(event.archive).decodeToString()
            assertEquals("v1\nsrc/lib.rs\nsecrets/key.txt\n", text)
            assertEquals(text.length.toLong(), event.bytes)
            assertEquals(RepoMapReason.SESSION_START, event.reason)
        }

    @Test
    fun withoutABudgetNothingIsDrawn() =
        runTest {
            val mapper = FakeMapper()
            val opened = opened(mapper, testConfig())
            turns(opened, "one")
            assertEquals(0, ContextConfig().repomapBudgetTokens)
            assertEquals(0, mapper.drawn)
            assertEquals(emptyList(), built(opened))
            assertFalse("repo_map" in instructions().single())
            assertContains(command(opened), "the repo map is off")
            assertContains(command(opened, "refresh"), "the repo map is off")
        }

    @Test
    fun aFileARuleDeniesOrAsksAboutIsLeftOut() =
        runTest {
            val rule = listOf("Read(secrets/**)")
            val rules =
                listOf(
                    PermissionsConfig(deny = rule),
                    PermissionsConfig(ask = rule),
                    PermissionsConfig(deny = listOf("Read($CWD/secrets/**)")),
                    PermissionsConfig(deny = rule, mode = PermissionMode.BYPASS),
                )
            for (permissions in rules) turns(opened(FakeMapper(), on.copy(permissions = permissions)), "one")
            for (text in instructions()) assertTrue(text.endsWith(map(1, "src/lib.rs")), text)
        }

    @Test
    fun aResumedSessionAndAForkSendTheArchivedMap() =
        runTest {
            val mapper = FakeMapper()
            val opened = opened(mapper)
            turns(opened, "one")
            val resumed = Session.resume(opened.setup, opened.session.id)
            turns(Opened(resumed, opened.store, opened.setup), "two")
            val fork = Session.child(opened.setup, opened.session.id, Lineage.fork(recorded(opened)))
            turns(Opened(fork, opened.store, opened.setup), "three")

            assertEquals(1, mapper.drawn)
            assertEquals(1, instructions().distinct().size)
            assertEquals(listOf(RepoMapReason.SESSION_START), built(opened))
        }

    @Test
    fun aMapSwitchedOffStaysOffWhenTheSessionIsResumed() =
        runTest {
            val opened = opened(FakeMapper())
            turns(opened, "one")
            val setup = opened.setup.copy(config = testConfig())
            turns(Opened(Session.resume(setup, opened.session.id), opened.store, setup), "two")
            assertFalse("repo_map" in instructions().last())
        }

    @Test
    fun aMapMissingFromTheArchiveIsNotDrawnAgain() =
        runTest {
            val mapper = FakeMapper()
            val opened = opened(mapper)
            turns(opened, "one")
            val setup = opened.setup.copy(archive = MemoryStore())
            val resumed = Opened(Session.resume(setup, opened.session.id), opened.store, setup)
            turns(resumed, "two", "three")
            assertEquals(1, mapper.drawn)
            assertFalse("repo_map" in instructions().last())
            val notices = recorded(opened).filterIsInstance<Event.Notice>().map { it.text }
            assertEquals(1, notices.count { "is not in the archive" in it }, "$notices")
        }

    @Test
    fun refreshReplacesTheMapAndSaysThatTheCacheStartsAnew() =
        runTest {
            val opened = opened(FakeMapper())
            assertContains(command(opened), "no repo map yet")
            turns(opened, "one")
            val archive =
                recorded(opened)
                    .filterIsInstance<Event.RepoMapBuilt>()
                    .single()
                    .archive.value
            assertContains(command(opened), "repo map: 30 bytes in the system prompt; `cox expand $archive`")
            assertContains(command(opened, "refresh"), "refreshed")
            turns(opened, "two")
            assertEquals(listOf(RepoMapReason.SESSION_START, RepoMapReason.REFRESH), built(opened))
            assertTrue(instructions().last().endsWith(map(2)), instructions().last())
            assertContains(command(opened, "rebuild"), "unknown /repomap argument `rebuild`")
        }

    @Test
    fun refreshOfAnUnchangedTreeKeepsTheCachedBytes() =
        runTest {
            val mapper = FakeMapper(frozen = true)
            val opened = opened(mapper)
            turns(opened, "one")
            // Reopened first, so that the comparison is with the archived map.
            val resumed = Opened(Session.resume(opened.setup, opened.session.id), opened.store, opened.setup)
            assertContains(command(resumed, "refresh"), "unchanged")
            turns(resumed, "two")
            assertEquals(2, mapper.drawn)
            assertEquals(listOf(RepoMapReason.SESSION_START), built(opened))
            assertEquals(1, instructions().distinct().size)
        }

    @Test
    fun refreshWaitsForTheTurnThatRuns() =
        runTest {
            val entered = CompletableDeferred<Unit>()
            val stuck =
                Staged({
                    entered.complete(Unit)
                    awaitCancellation()
                })
            val mapper = FakeMapper()
            val opened = open(stuck, on) { copy(repoMapper = mapper) }
            val running = turn(opened.session, "one")
            entered.await()
            assertContains(command(opened, "refresh"), "a turn is running")
            opened.session.interrupt()
            running.join()
            assertEquals(1, mapper.drawn)
        }

    @Test
    fun aCompactionDrawsTheMapAnew() =
        runTest {
            val opened = opened(FakeMapper())
            turns(opened, "one", "two")
            opened.session.submit(Submission.Compact(null))
            turns(opened, "three")
            assertEquals(listOf(RepoMapReason.SESSION_START, RepoMapReason.COMPACTION), built(opened))
            val versions = instructions().map { it.substringAfter("<repo_map>\n").substringBefore("\n") }
            assertEquals(listOf("v1", "v1", "v2"), versions)
        }

    @Test
    fun anInterruptStopsTheDrawingAndTheNextTurnTriesAgain() =
        runTest {
            val entered = CompletableDeferred<Unit>()
            var calls = 0
            val mapper =
                RepoMapper { _, _, _ ->
                    calls += 1
                    if (calls > 1) return@RepoMapper "drawn\n"
                    entered.complete(Unit)
                    awaitCancellation()
                }
            val opened = opened(mapper)
            val running = launch { opened.session.submit(userTurn("one")) }
            entered.await()
            opened.session.interrupt()
            running.join()
            assertEquals(0, model.requests.size)
            opened.session.events.drain()
            turns(opened, "two")
            assertTrue(instructions().single().endsWith("\n<repo_map>\ndrawn\n</repo_map>"))
        }

    @Test
    fun aMapThatCannotBeArchivedIsNotSent() =
        runTest {
            val full =
                object : Archive {
                    override suspend fun put(put: ArchivePut): ArchiveId = throw StoreException(StoreError.NotFound)

                    override suspend fun get(id: ArchiveId): ByteArray = throw StoreException(StoreError.NotFound)
                }
            val mapper = FakeMapper()
            val opened = opened(mapper) { copy(archive = full) }
            turns(opened, "one", "two")
            assertEquals(1, mapper.drawn)
            assertEquals(emptyList(), built(opened))
            assertFalse("repo_map" in instructions().last())
        }

    @Test
    fun aSubagentGetsNoMap() =
        runTest {
            val task = """{"preset":"scout","task":"look"}"""
            val provider =
                Staged(
                    {
                        emit(ProviderEvent.ToolUseStart(CallId.new(), "agent"))
                        emit(ProviderEvent.ToolUseInputDelta(task))
                        emit(ProviderEvent.ToolUseEnd)
                        emit(usage())
                    },
                    { say("found") },
                    { say("done") },
                )
            val mapper = FakeMapper()
            val scout = SubagentPreset("scout", "Looks around.", "You are a scout.", tools = listOf("echo"))
            val opened = open(provider, on, STUB_TOOLS + AgentTool(listOf(scout))) { copy(repoMapper = mapper) }
            turns(opened, "one")
            assertEquals(1, mapper.drawn)
            assertEquals(
                listOf(true, false, true),
                provider.requests.map { "repo_map" in it.system[INSTRUCTIONS].text },
            )
        }
}

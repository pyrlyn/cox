package cox.session

import cox.protocol.Config
import cox.protocol.ContextConfig
import cox.protocol.Provider
import cox.protocol.ProviderEvent
import cox.protocol.Request
import cox.protocol.SlashCommand
import cox.protocol.Submission
import cox.provider.Credentials
import cox.provider.testkit.FakeTransport
import cox.provider.testkit.Scenario
import cox.provider.testkit.Scripted
import cox.sandbox.testkit.FakeConfinedFiles
import cox.sandbox.testkit.FakeHost
import cox.sandbox.testkit.FakeTree
import cox.store.testkit.withHome
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.io.files.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

private const val WORK = "/work"
private const val BUDGET = 100
private const val INSTRUCTIONS_BLOCK = 2
private const val ANSWERS = """{"turn":[{"text":"one"},{"text":"two"}]}"""

private class Sent(
    private val inner: Provider = Scripted(Scenario.parse(ANSWERS)),
) : Provider by inner {
    val maps = ArrayList<String>()

    override fun stream(request: Request): Flow<ProviderEvent> {
        maps += request.system[INSTRUCTIONS_BLOCK].text.substringAfter("\n<repo_map>\n", missingDelimiterValue = "")
        return inner.stream(request)
    }
}

/** The repo map as an assembled session wires it: the machine's files and git, the config key, the real store. */
class RepoMapSessionTest {
    private val tree = FakeTree().file("$WORK/a.rs", "pub fn a() {}\n").file("$WORK/z.rs", "pub fn z() {}\n")
    private val git = GitRead { _, args -> if ("log" in args) "z.rs\u0000" else "" }

    private suspend fun run(
        home: Path,
        budget: Int,
        origin: Origin? = null,
        use: suspend (Opened) -> Unit,
    ): List<String> {
        val sent = Sent()
        val machine =
            Machine(FakeTransport(), parser = null, FakeHost.MAC, FakeConfinedFiles(tree), shell = null, git = git)
        val config = Config(context = ContextConfig(repomapBudgetTokens = budget))
        coroutineScope {
            val spec = SessionSpec(config, Places(WORK, home), origin = origin, standIns = StandIns(provider = sent))
            val opened = openSession(spec, machine, Credentials({ null }, { null }), this)
            val reader = launch { opened.session.events.consumeEach {} }
            use(opened)
            opened.close()
            reader.join()
        }
        return sent.maps
    }

    private suspend fun Opened.say(text: String) =
        session.submit(Submission.UserTurn(text, emptyList(), confirmThink = false))

    @Test
    fun theMapOutlivesAnEditAndTheProcessUntilItIsRefreshed() =
        withHome { home ->
            val first = "z.rs\n  1-1: pub fn z() {}\na.rs\n  1-1: pub fn a() {}\n</repo_map>"
            var origin: Origin? = null
            val live =
                run(home, BUDGET) {
                    it.say("one")
                    tree.file("$WORK/b.rs", "")
                    it.say("two")
                    origin = Origin.Resume(it.session.id)
                }
            assertEquals(listOf(first, first), live)

            val resumed =
                run(home, BUDGET, origin) {
                    it.say("three")
                    it.session.submit(Submission.Command(SlashCommand("repomap", listOf("refresh"))))
                    it.say("four")
                }
            assertEquals(listOf(first, first.replace("</repo_map>", "b.rs\n</repo_map>")), resumed)
        }

    @Test
    fun theDefaultConfigSendsNoMap() =
        withHome { home ->
            val maps = run(home, Config().context.repomapBudgetTokens) { it.say("one") }
            assertFalse("a.rs" in maps.single())
        }
}

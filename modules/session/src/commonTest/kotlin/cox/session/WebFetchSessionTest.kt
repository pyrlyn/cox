package cox.session

import cox.protocol.Config
import cox.protocol.Decision
import cox.protocol.Event
import cox.protocol.Submission
import cox.protocol.ToolResult
import cox.provider.Credentials
import cox.provider.testkit.FakeTransport
import cox.provider.testkit.Scenario
import cox.provider.testkit.Scripted
import cox.sandbox.testkit.FakeHost
import cox.store.testkit.withHome
import cox.tools.web.IpAddress
import cox.tools.web.WebClient
import cox.tools.web.WebReply
import cox.tools.web.WebRequest
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.io.files.Path
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

private const val FIRST = "https://site.test/a"
private const val SECOND = "https://other.test/x"
private const val FETCH_BOTH =
    """{"turn":[{"tool_calls":[{"name":"web_fetch","input":{"url":"$FIRST"}}]},""" +
        """{"tool_calls":[{"name":"web_fetch","input":{"url":"$SECOND"}}]},{"text":"done"}]}"""

/** [FIRST] sends the caller on to [SECOND], which has the page. */
private class TwoSites : WebClient {
    val asked = ArrayList<String>()

    override suspend fun resolve(host: String): List<IpAddress> = listOfNotNull(IpAddress.parse("93.184.215.14"))

    override suspend fun <T> get(
        request: WebRequest,
        read: suspend (WebReply) -> T,
    ): T {
        asked += request.url
        val reply =
            if (request.url == FIRST) {
                WebReply(302, mapOf("location" to SECOND), flowOf())
            } else {
                WebReply(200, emptyMap(), flowOf("the page".encodeToByteArray()))
            }
        return read(reply)
    }
}

/** `web_fetch` in a whole session: which fetches the person is asked about. */
class WebFetchSessionTest {
    private class Ran(
        val approvals: List<String>,
        val results: List<ToolResult>,
    )

    /** The turn that fetches both pages, with [answer] to every approval and [allow] as the allow rules. */
    private suspend fun run(
        home: Path,
        web: WebClient?,
        allow: List<String> = emptyList(),
        answer: (String) -> Decision = { Decision.Allow },
    ): Ran {
        val machine = Machine(FakeTransport(), null, FakeHost.MAC, files = null, shell = null, web = web)
        val config = Config().let { it.copy(permissions = it.permissions.copy(allow = allow)) }
        val places = Places(Path(home, "project").toString(), Path(home, "cox"), userHome = null)
        val approvals = ArrayList<String>()
        val results = ArrayList<ToolResult>()
        coroutineScope {
            val provider = Scripted(Scenario.parse(FETCH_BOTH))
            val spec = SessionSpec(config, places, standIns = StandIns(provider = provider))
            val opened = openSession(spec, machine, Credentials({ null }, { null }), this)
            launch {
                for (event in opened.session.events) {
                    if (event is Event.ToolCallDone) results += event.result
                    if (event is Event.ApprovalRequired) {
                        approvals += event.call.subject
                        opened.session.submit(Submission.Approve(event.call.id, answer(event.call.subject)))
                    }
                }
            }
            opened.session.submit(Submission.UserTurn("read it", emptyList(), confirmThink = false))
            opened.close()
        }
        return Ran(approvals, results)
    }

    @Test
    fun theSiteARedirectLeadsToIsAskedForOnItsOwn() =
        withHome { home ->
            val web = TwoSites()
            val ran = run(home, web)
            assertEquals(listOf(FIRST, SECOND), ran.approvals)
            assertContains(ran.results.first().visible, SECOND)
            assertContains(ran.results.last().visible, "the page")
        }

    @Test
    fun aRuleForOneHostDoesNotReachTheHostItRedirectsTo() =
        withHome { home ->
            val web = TwoSites()
            val ran = run(home, web, allow = listOf("WebFetch(domain:site.test)")) { Decision.Deny("no") }
            assertEquals(listOf(SECOND), ran.approvals)
            assertFalse(ran.results.last().ok)
            assertEquals(listOf(FIRST), web.asked)
        }

    @Test
    fun aMachineWithoutAWebClientHasNoWebFetch() =
        withHome { home ->
            val ran = run(home, web = null)
            assertEquals(emptyList(), ran.approvals)
            assertContains(ran.results.first().visible, "unknown tool web_fetch")
        }
}

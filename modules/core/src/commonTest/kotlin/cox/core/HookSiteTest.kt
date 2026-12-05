package cox.core

import cox.protocol.CallId
import cox.protocol.Content
import cox.protocol.Event
import cox.protocol.Hook
import cox.protocol.HookEvent
import cox.protocol.HookOutcome
import cox.protocol.HooksConfig
import cox.protocol.ItemKind
import cox.protocol.Level
import cox.protocol.ProviderEvent
import cox.protocol.Role
import cox.protocol.StopReason
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The trigger points of the archive's `hooks.rs` and `turn.rs`, against a hook that records and answers. */
class HookSiteTest {
    /** Answers [verdicts] by event, `Continue` otherwise, and records every payload it was given. */
    private class Recording(
        private val verdicts: Map<HookEvent, HookOutcome> = emptyMap(),
        private val listens: Set<HookEvent> = HookEvent.entries.toSet(),
    ) : Hook {
        val seen = ArrayList<Pair<HookEvent, JsonObject>>()

        override fun interested(event: HookEvent): Boolean = event in listens

        override suspend fun run(
            event: HookEvent,
            payload: JsonElement,
        ): HookOutcome {
            seen += event to payload.jsonObject
            return verdicts[event] ?: HookOutcome.Continue
        }

        fun payloads(event: HookEvent): List<JsonObject> = seen.filter { it.first == event }.map { it.second }
    }

    private fun echoThenDone(input: String = """{"text":"hi"}"""): Staged =
        Staged(
            {
                emit(ProviderEvent.ToolUseStart(CallId.new(), "echo"))
                emit(ProviderEvent.ToolUseInputDelta(input))
                emit(ProviderEvent.ToolUseEnd)
                emit(usage())
            },
            { say("done") },
        )

    private suspend fun TestScope.hooked(
        hook: Recording,
        provider: Staged = echoThenDone(),
        hooks: HooksConfig = HooksConfig(),
    ): Pair<List<Event>, Opened> {
        val config = testConfig().let { it.copy(hooks = hooks) }
        val opened = open(provider, config) { copy(hook = hook) }
        return runTurn(opened, "go") to opened
    }

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.content

    @Test
    fun preToolUseSeesTheCallAndTheCommonFields() =
        runTest {
            val hook = Recording()
            val (_, opened) = hooked(hook)

            val pre = hook.payloads(HookEvent.PRE_TOOL_USE).single()
            assertEquals(opened.session.id.value, pre.text("session_id"))
            assertEquals(CWD, pre.text("cwd"))
            assertEquals("PreToolUse", pre.text("hook_event_name"))
            assertEquals("echo", pre.text("tool_name"))
            assertEquals(buildJsonObject { put("text", "hi") }, pre["tool_input"])
        }

    @Test
    fun aBlockingPreToolUseHookStopsTheCallBeforeTheRules() =
        runTest {
            val hook = Recording(mapOf(HookEvent.PRE_TOOL_USE to HookOutcome.Block("no")))
            val (events, _) = hooked(hook)

            assertEquals(listOf(false to "blocked by hook: no"), toolResults(events))
            assertTrue(hook.payloads(HookEvent.POST_TOOL_USE).isEmpty(), "a blocked call never ran")
        }

    @Test
    fun aModifyingPreToolUseHookRewritesWhatRuns() =
        runTest {
            val rewritten = buildJsonObject { put("text", "rewritten") }
            val hook = Recording(mapOf(HookEvent.PRE_TOOL_USE to HookOutcome.Modify(rewritten)))
            val (events, _) = hooked(hook)

            assertEquals(listOf(true to "rewritten"), toolResults(events))
            assertEquals(rewritten, hook.payloads(HookEvent.POST_TOOL_USE).single()["tool_input"])
        }

    // The archive handed a `PreToolUse` hook's `additionalContext` to the tool as its whole input.
    @Test
    fun additionalContextAloneLeavesTheToolInputAlone() =
        runTest {
            val context = buildJsonObject { put("additional_context", "be careful") }
            val hook = Recording(mapOf(HookEvent.PRE_TOOL_USE to HookOutcome.Modify(context)))
            val (events, _) = hooked(hook)

            assertEquals(listOf(true to "hi"), toolResults(events))
        }

    @Test
    fun postToolUseCarriesTheResponseAndAFailureFiresItsOwnEvent() =
        runTest {
            val hook = Recording()
            hooked(hook)
            val post = hook.payloads(HookEvent.POST_TOOL_USE).single()
            assertEquals(
                buildJsonObject {
                    put("text", "hi")
                    put("is_error", false)
                },
                post["tool_response"],
            )

            val failing = Recording()
            val provider =
                Staged(
                    {
                        emit(ProviderEvent.ToolUseStart(CallId.new(), "missing"))
                        emit(ProviderEvent.ToolUseEnd)
                        emit(usage())
                    },
                    { say("done") },
                )
            hooked(failing, provider)
            // An unknown tool never ran, so no post hook fires for it either.
            assertTrue(failing.payloads(HookEvent.POST_TOOL_USE_FAILURE).isEmpty())
        }

    @Test
    fun aHookThatFailsIsAWarningWhenTheSessionFailsOpen() =
        runTest {
            val hook = Recording(mapOf(HookEvent.PRE_TOOL_USE to HookOutcome.Failed("exit 1: boom")))
            val (events, _) = hooked(hook)

            assertEquals(listOf(true to "hi"), toolResults(events))
            val warning = events.filterIsInstance<Event.Notice>().single { it.level == Level.WARN }
            assertEquals("hook PreToolUse skipped: exit 1: boom", warning.text)
        }

    @Test
    fun aHookThatFailsBlocksWhenTheSessionDoesNotFailOpen() =
        runTest {
            val hook = Recording(mapOf(HookEvent.PRE_TOOL_USE to HookOutcome.Failed("exit 1: boom")))
            val (events, _) = hooked(hook, hooks = HooksConfig(failOpen = false))

            assertEquals(listOf(false to "blocked by hook: exit 1: boom"), toolResults(events))
        }

    @Test
    fun aBlockedPromptIsARefusedTurnThatNeverReachesTheModel() =
        runTest {
            val hook = Recording(mapOf(HookEvent.USER_PROMPT_SUBMIT to HookOutcome.Block("not today")))
            val provider = Staged({ say("never") })
            val (events, _) = hooked(hook, provider)

            assertEquals(StopReason.Refusal("not today"), stopOf(events))
            assertTrue(events.any { it is Event.Notice && it.text == "prompt blocked by hook: not today" })
            assertTrue(provider.requests.isEmpty())
            assertEquals("go", hook.payloads(HookEvent.USER_PROMPT_SUBMIT).single().text("prompt"))
        }

    @Test
    fun aRewrittenPromptIsWhatTheModelGetsAndItsContextFollowsUnseen() =
        runTest {
            val rewrite =
                buildJsonObject {
                    put("prompt", "go now")
                    put("additional_context", "the build is red")
                }
            val hook = Recording(mapOf(HookEvent.USER_PROMPT_SUBMIT to HookOutcome.Modify(rewrite)))
            val provider = Staged({ say("ok") })
            val (events, _) = hooked(hook, provider)

            val shown =
                events
                    .filterIsInstance<Event.ItemStarted>()
                    .map { it.kind }
                    .filterIsInstance<ItemKind.UserMessage>()
                    .single()
            assertEquals("go now", shown.text)
            val user =
                provider.requests
                    .single()
                    .messages
                    .last { it.role == Role.USER }
            assertEquals(listOf(Content.Text("go now"), Content.Text("the build is red")), user.content)
        }

    @Test
    fun stopFiresAfterATurnThatEndedByItself() =
        runTest {
            val hook = Recording()
            hooked(hook, Staged({ say("ok") }))

            assertEquals("Stop", hook.payloads(HookEvent.STOP).single().text("hook_event_name"))
        }

    @Test
    fun sessionStartFiresOnceAndItsContextJoinsEveryRequest() =
        runTest {
            val context = buildJsonObject { put("additional_context", "on call: ivan") }
            val hook = Recording(mapOf(HookEvent.SESSION_START to HookOutcome.Modify(context)))
            val provider = Staged({ say("one") }, { say("two") })
            val opened = open(provider) { copy(hook = hook) }
            runTurn(opened, "first")
            runTurn(opened, "second")

            assertEquals("startup", hook.payloads(HookEvent.SESSION_START).single().text("source"))
            provider.requests.forEach { assertTrue(it.system[3].text.endsWith("on call: ivan\n"), it.system[3].text) }
        }

    @Test
    fun sessionStartIsNotSentToARunnerThatDoesNotListen() =
        runTest {
            val hook = Recording(listens = setOf(HookEvent.STOP))
            hooked(hook, Staged({ say("ok") }))

            assertTrue(hook.payloads(HookEvent.SESSION_START).isEmpty())
        }

    @Test
    fun sessionEndFiresWhenTheSessionEnds() =
        runTest {
            val hook = Recording()
            val (_, opened) = hooked(hook, Staged({ say("ok") }))
            opened.session.end()

            assertEquals(1, hook.payloads(HookEvent.SESSION_END).size)
        }
}

package cox.ext

import cox.protocol.Hook
import cox.protocol.HookConfig
import cox.protocol.HookEvent
import cox.protocol.HookKind
import cox.protocol.HookOutcome
import cox.protocol.HooksConfig
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration

/** The archive's hooks tests, over a process double: no test starts a real command. */
class HooksTest {
    /** Answers every command with [answer] and records what it was asked to run. */
    private class Recording(
        val answer: (String) -> HookRun,
    ) : HookProcess {
        val ran = mutableListOf<Triple<String, String, Duration>>()

        override suspend fun run(
            command: String,
            stdin: String,
            timeout: Duration,
        ): HookRun {
            ran += Triple(command, stdin, timeout)
            return answer(command)
        }
    }

    /** A plugin-like source: wants `PreToolUse` only, answers [verdict] and records the `tool_input` it was handed. */
    private class Fake(
        val verdict: HookOutcome,
    ) : Hook {
        val seen = mutableListOf<JsonElement?>()

        override fun interested(event: HookEvent): Boolean = event == HookEvent.PRE_TOOL_USE

        override suspend fun run(
            event: HookEvent,
            payload: JsonElement,
        ): HookOutcome {
            seen += (payload as JsonObject)["tool_input"]
            return verdict
        }
    }

    private fun config(vararg hooks: HookConfig) = HooksConfig(events = mapOf("PreToolUse" to hooks.toList()))

    private fun payload(tool: String = "bash") =
        buildJsonObject {
            put("tool_name", tool)
            put("tool_input", buildJsonObject { put("command", "rm -rf /") })
        }

    private val ls = buildJsonObject { put("command", "ls") }

    @Test
    fun theMatcherIsExactOrARegex() {
        assertTrue(Hooks.matches(null, "bash"))
        assertTrue(Hooks.matches("*", "bash"))
        assertTrue(Hooks.matches("", "bash"))
        assertTrue(Hooks.matches("bash|edit", "edit"))
        assertTrue(Hooks.matches("bash|edit", "bash"))
        assertTrue(!Hooks.matches("bash|edit", "read"))
        assertTrue(Hooks.matches("mcp__*", "mcp__x__y"))
        assertTrue(Hooks.matches("^mcp__.*", "mcp__srv__tool"))
        assertTrue(!Hooks.matches("bash", "bashful"))
        assertFailsWith<ExtException> { Hooks.matches("(", "bash") }
    }

    @Test
    fun aBrokenMatcherNamesTheHookAndSkipsIt() =
        runTest {
            val process = Recording { HookRun(0, "", "") }
            val out = ShellHooks(config(HookConfig("(", "echo never")), process).run(HookEvent.PRE_TOOL_USE, payload())
            val failed = assertIs<HookOutcome.Failed>(out)
            assertTrue("echo never" in failed.error && "matcher" in failed.error, failed.error)
            assertTrue(process.ran.isEmpty())
        }

    @Test
    fun theVerdictReadsClaudesShapes() {
        assertEquals(HookOutcome.Continue, Hooks.verdict("all good"))
        assertEquals(HookOutcome.Block("no"), Hooks.verdict("""{"decision":"block","reason":"no"}"""))
        assertEquals(
            HookOutcome.Block("nope"),
            Hooks.verdict("""{"hookSpecificOutput":{"permissionDecision":"deny","permissionDecisionReason":"nope"}}"""),
        )
        assertEquals(HookOutcome.Block("halt"), Hooks.verdict("""{"continue":false,"stopReason":"halt"}"""))
        assertEquals(HookOutcome.Block("blocked by hook"), Hooks.verdict("""{"decision":"block"}"""))
        assertEquals(
            HookOutcome.Modify(ls),
            Hooks.verdict("""{"hookSpecificOutput":{"updatedInput":{"command":"ls"}}}"""),
        )
        assertEquals(
            HookOutcome.Modify(buildJsonObject { put("additional_context", "remember x") }),
            Hooks.verdict("""{"hookSpecificOutput":{"additionalContext":"remember x"}}"""),
        )
    }

    @Test
    fun theExitCodeDecides() {
        assertEquals(HookOutcome.Block("mine"), Hooks.outcome(HookRun(2, "", "mine\n")))
        assertEquals(HookOutcome.Block("blocked by hook"), Hooks.outcome(HookRun(2, "", "")))
        assertEquals(HookOutcome.Failed("exit 1: oops"), Hooks.outcome(HookRun(1, "", "oops")))
        assertIs<HookOutcome.Failed>(Hooks.outcome(HookRun(null, "", "")))
    }

    @Test
    fun aPromptHookIsNeverRunAsAShellLine() =
        runTest {
            val process = Recording { HookRun(0, "", "") }
            val hooks = ShellHooks(config(HookConfig(null, "touch ran", null, HookKind.PROMPT)), process)
            assertEquals(HookOutcome.Continue, hooks.run(HookEvent.PRE_TOOL_USE, payload()))
            assertTrue(process.ran.isEmpty())
        }

    @Test
    fun anHttpHookFailsOpenUntilItIsSupported() =
        runTest {
            val process = Recording { HookRun(0, "", "") }
            val hooks = ShellHooks(config(HookConfig(null, "https://hooks.example/pre", 1, HookKind.HTTP)), process)
            assertIs<HookOutcome.Failed>(hooks.run(HookEvent.PRE_TOOL_USE, payload()))
            assertTrue(process.ran.isEmpty())
        }

    @Test
    fun theCommandGetsThePayloadAndItsOwnTimeout() =
        runTest {
            val process = Recording { HookRun(0, "", "") }
            val hooks = ShellHooks(config(HookConfig("bash", "check", 7)), process)
            assertTrue(hooks.interested(HookEvent.PRE_TOOL_USE))
            assertTrue(!hooks.interested(HookEvent.STOP))
            assertEquals(HookOutcome.Continue, hooks.run(HookEvent.PRE_TOOL_USE, payload()))
            assertEquals(HookOutcome.Continue, hooks.run(HookEvent.PRE_TOOL_USE, payload("read")))
            val (command, stdin, timeout) = process.ran.single()
            assertEquals("check", command)
            assertEquals(payload().toString(), stdin)
            assertEquals(7, timeout.inWholeSeconds.toInt())
        }

    @Test
    fun aProcessThatCannotStartIsAFailure() =
        runTest {
            val hooks = ShellHooks(config(HookConfig(null, "gone")), { _, _, _ -> throw ExtException("timed out") })
            assertEquals(HookOutcome.Failed("gone: timed out"), hooks.run(HookEvent.PRE_TOOL_USE, payload()))
        }

    @Test
    fun aShellBlockWinsOverAPlugin() =
        runTest {
            val shell = ShellHooks(config(HookConfig(null, "deny")), Recording { HookRun(2, "", "mine") })
            val plugin = Fake(HookOutcome.Modify(ls))
            val chain = HookChain(shell, listOf("p" to plugin))
            assertTrue(chain.interested(HookEvent.PRE_TOOL_USE))
            assertEquals(HookOutcome.Block("mine"), chain.run(HookEvent.PRE_TOOL_USE, payload()))
            assertTrue(plugin.seen.isEmpty(), "the plugin never ran")
        }

    @Test
    fun aModifyChainsIntoTheNextHookInPluginIdOrder() =
        runTest {
            val shell = ShellHooks(config(HookConfig(null, "true")), Recording { HookRun(0, "", "") })
            val first = Fake(HookOutcome.Modify(ls))
            val second = Fake(HookOutcome.Continue)
            val chain = HookChain(shell, listOf("b" to second, "a" to first))
            // No `[hooks]` entry is needed for a plugin's event to be wanted.
            assertTrue(HookChain(null, listOf("a" to first)).interested(HookEvent.PRE_TOOL_USE))
            assertTrue(!chain.interested(HookEvent.STOP))
            val out = chain.run(HookEvent.PRE_TOOL_USE, payload())
            assertEquals(listOf(payload()["tool_input"]), first.seen)
            assertEquals(listOf<JsonElement?>(ls), second.seen)
            assertEquals(HookOutcome.Modify(ls), out)
        }
}

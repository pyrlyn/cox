package cox.pluginhost

import cox.protocol.CoreError
import cox.protocol.CoxJson
import cox.protocol.Effort
import cox.protocol.Job
import cox.protocol.ModelId
import cox.protocol.ProviderEvent
import cox.protocol.Request
import cox.protocol.SystemBlock
import cox.protocol.Thinking
import cox.protocol.Tier
import cox.protocol.ToolResult
import kotlinx.serialization.json.JsonElement
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The archive's `cox_model_call` and `cox_invoke_tool` tests, over fakes of the seams the adapters (K7d) fill. */
class CallFunctionsTest {
    /** Records the tier it was called at and answers one text delta, or fails with [failure]. */
    private class FakeCaller(
        val failure: CoreError? = null,
    ) : ModelCaller {
        var tier: Tier? = null

        override suspend fun call(
            pluginId: String,
            tier: Tier,
            request: Request,
        ): List<ProviderEvent> {
            this.tier = tier
            failure?.let { throw CoreFailure(it) }
            return listOf(ProviderEvent.TextDelta("ok"))
        }

        override suspend fun callOwn(
            pluginId: String,
            section: String,
            model: String,
            request: Request,
        ): List<ProviderEvent> = error("cox_model_call never reaches a plugin's own section")
    }

    /** Records every call, so a refusal can prove nothing reached it, and answers [result]. */
    private class FakeInvoker(
        val result: ToolResult? = null,
    ) : ToolInvoker {
        val names = mutableListOf<String>()

        override suspend fun invoke(
            pluginId: String,
            name: String,
            input: JsonElement,
        ): ToolResult {
            names += name
            return result ?: throw CoreFailure(CoreError.Interrupted)
        }
    }

    private fun env(
        models: ModelCaller? = null,
        tools: ToolInvoker? = null,
        vararg granted: String,
    ) = HostEnv("t", granted = granted.toSet(), services = HostServices(tools = tools, models = models))

    private fun modelCall(tier: String): String {
        val request =
            Request(
                tier = Tier.CHEAP,
                job = Job.Main,
                model = ModelId(""),
                system = listOf(SystemBlock("you are a plugin's own prompt", cache = false)),
                tools = emptyList(),
                messages = emptyList(),
                effort = Effort.LOW,
                maxTokens = 64,
                thinking = Thinking.OFF,
                cacheBreakpoints = emptyList(),
                stopSequences = emptyList(),
            )
        return """{"tier":"$tier","request":${CoxJson.encodeToString(Request.serializer(), request)}}"""
    }

    @Test
    fun aModelCallNeedsItsGrantAndIsRefusedInARender() {
        val caller = FakeCaller()

        assertEquals(
            Replies.notGranted("model:cheap"),
            env(caller).reply("cox_model_call", "cox_command", modelCall("cheap")),
        )
        assertEquals(
            Replies.NOT_IN_THIS_CONTEXT,
            env(caller, null, "model:cheap").reply("cox_model_call", "cox_render", modelCall("cheap")),
        )
        assertEquals(null, caller.tier)
    }

    @Test
    fun aModelCallIsClampedToTheGrantAndRoundTrips() {
        val cheap = FakeCaller()
        val code = FakeCaller()

        assertTrue(
            env(
                cheap,
                null,
                "model:cheap",
            ).reply("cox_model_call", "cox_command", modelCall("code")).startsWith("""{"Ok":["""),
        )
        assertEquals(
            """{"Ok":[{"text":"ok","type":"text_delta"}]}""",
            env(code, null, "model:code").reply("cox_model_call", "cox_command", modelCall("code")),
        )
        assertEquals(Tier.CHEAP, cheap.tier)
        assertEquals(Tier.CODE, code.tier)
    }

    @Test
    fun aModelCallKeepsABudgetRefusalAndNamesEveryOtherFailure() {
        val spent = FakeCaller(CoreError.Budget(spent = 2.0, cap = 1.0))
        val own = """{"own_provider":{"name":"p","model":"m"},"request":{}}"""

        assertEquals(
            """{"Err":{"kind":"budget"}}""",
            env(spent, null, "model:code").reply("cox_model_call", "cox_command", modelCall("code")),
        )
        assertEquals(
            Replies.failed(CoreError.Interrupted.describe()),
            env(
                FakeCaller(CoreError.Interrupted),
                null,
                "model:code",
            ).reply("cox_model_call", "cox_command", modelCall("code")),
        )
        assertEquals(
            Replies.NOT_IN_THIS_CONTEXT,
            env(spent, null, "model:code").reply("cox_model_call", "cox_command", own),
        )
        assertTrue(
            env(spent, null, "model:code")
                .reply("cox_model_call", "cox_command", """{"tier":"cheap","request":{}}""")
                .startsWith("""{"Err":{"kind":"failed","message":"bad request: """),
        )
        assertEquals(
            Replies.failed("model calls are not available in this cox"),
            env(null, null, "model:code").reply("cox_model_call", "cox_command", modelCall("code")),
        )
    }

    @Test
    fun aToolIsInvokedOnlyFromExportsTheLoopNeverWaitsOn() {
        val invoker = FakeInvoker()
        val env = env(null, invoker, "invoke:probe")

        for (export in listOf("cox_hook", "cox_render", "cox_decide", "cox_provider_stream")) {
            assertEquals(Replies.NOT_IN_THIS_CONTEXT, env.reply("cox_invoke_tool", export, PROBE), export)
        }
        assertEquals(
            Replies.notGranted("invoke:bash"),
            env.reply("cox_invoke_tool", "cox_command", """{"name":"bash","input":{"command":"true"}}"""),
        )
        assertTrue(invoker.names.isEmpty())
    }

    @Test
    fun anInvokeThatWouldWaitOnItsOwnWorkerIsRefused() {
        val invoker = FakeInvoker()
        val own = env(null, invoker, "invoke:wasm__t__echo")
        val hooked = env(null, invoker, "hooks:PreToolUse", "invoke:probe")

        assertEquals(
            Replies.failed("a plugin cannot invoke its own tool"),
            own.reply("cox_invoke_tool", "cox_tool_call", """{"name":"wasm__t__echo","input":{}}"""),
        )
        assertEquals(
            Replies.failed("a plugin that holds hooks cannot invoke tools"),
            hooked.reply("cox_invoke_tool", "cox_command", PROBE),
        )
        assertTrue(invoker.names.isEmpty())
    }

    @Test
    fun anInvokedToolAnswersAsAToolOutput() {
        val result = ToolResult(ok = false, visible = "denied by rule", bytes = 14, durationMs = 1)
        val invoker = FakeInvoker(result)

        assertEquals(
            """{"Ok":{"diff":null,"is_error":true,"structured":null,"text":"denied by rule"}}""",
            env(null, invoker, "invoke:probe").reply("cox_invoke_tool", "cox_key", PROBE),
        )
        assertEquals(
            Replies.failed(CoreError.Interrupted.describe()),
            env(null, FakeInvoker(), "invoke:probe").reply("cox_invoke_tool", "cox_on_event", PROBE),
        )
        assertEquals(
            Replies.failed("tool calls are not available in this cox"),
            env(null, null, "invoke:probe").reply("cox_invoke_tool", "cox_command", PROBE),
        )
        assertEquals(listOf("probe"), invoker.names)
    }

    private companion object {
        const val PROBE = """{"name":"probe","input":{}}"""
    }
}

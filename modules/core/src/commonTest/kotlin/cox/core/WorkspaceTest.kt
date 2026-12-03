package cox.core

import cox.protocol.CallId
import cox.protocol.Concurrency
import cox.protocol.Config
import cox.protocol.CoreConfig
import cox.protocol.ProviderEvent
import cox.protocol.Risk
import cox.protocol.SandboxConfig
import cox.protocol.SandboxMode
import cox.protocol.Tool
import cox.protocol.ToolCx
import cox.protocol.ToolOutput
import cox.protocol.Workspace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlin.test.Test
import kotlin.test.assertEquals

/** What a tool call is told about where it may reach. */
class WorkspaceTest {
    private class Seen : Tool {
        var workspace: Workspace? = null

        override val spec = stubSpec("seen", "records its workspace", Risk.READ_ONLY, Concurrency.PARALLEL)

        override fun subject(input: JsonElement): String = "seen"

        override suspend fun call(
            input: JsonElement,
            cx: ToolCx,
        ): ToolOutput {
            workspace = cx.workspace
            return ToolOutput("ok", isError = false)
        }
    }

    private fun callsSeen(): Staged =
        Staged(
            {
                emit(ProviderEvent.ToolUseStart(CallId.new(), "seen"))
                emit(ProviderEvent.ToolUseInputDelta("{}"))
                emit(ProviderEvent.ToolUseEnd)
                emit(usage())
            },
            { say("done") },
        )

    private suspend fun CoroutineScope.workspaceUnder(config: Config): Workspace? {
        val seen = Seen()
        runTurn(open(callsSeen(), config, tools = listOf(seen)), "look")
        return seen.workspace
    }

    @Test
    fun aSessionWithoutConfiguredRootsIsConfinedToItsWorkingDirectory() =
        runTest {
            val workspace = workspaceUnder(testConfig().copy(core = CoreConfig()))

            assertEquals(listOf(CWD), workspace?.roots, "no roots would refuse every path, or mean no guard at all")
            assertEquals(listOf(CWD), workspace?.writableRoots)
            assertEquals(CWD, workspace?.cwd)
        }

    @Test
    fun aCallIsToldTheConfiguredRootsAndSandbox() =
        runTest {
            val config =
                testConfig().copy(
                    core = CoreConfig(workspaceRoots = listOf("/repo", "/shared")),
                    sandbox = SandboxConfig(mode = SandboxMode.READ_ONLY, network = true),
                )

            val workspace = workspaceUnder(config)

            assertEquals(listOf("/repo", "/shared"), workspace?.roots)
            assertEquals(SandboxMode.READ_ONLY, workspace?.sandbox?.mode)
            assertEquals(true, workspace?.sandbox?.network)
        }
}

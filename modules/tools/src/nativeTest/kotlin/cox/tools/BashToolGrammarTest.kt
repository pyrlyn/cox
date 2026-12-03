package cox.tools

import cox.protocol.Risk
import cox.protocol.Segments
import cox.sandbox.Sandbox
import cox.sandbox.testkit.FakeCommandRunner
import cox.sandbox.testkit.FakeHost
import cox.sandbox.testkit.FakeRun
import cox.sandbox.testkit.FakeTree
import cox.syntax.TreeSitterParser
import cox.tools.shell.ShellClassifier
import cox.tools.shell.ShellHost
import cox.tools.shell.ShellLookup
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals

private object NoShells : ShellLookup {
    override fun isFile(path: String): Boolean = false

    override fun onPath(name: String): String? = null
}

private fun bash(command: String): JsonObject = JsonObject(mapOf("command" to JsonPrimitive(command)))

/** What `bash` tells the permission engine about a line, over the real bash grammar. */
class BashToolGrammarTest {
    @Test
    fun bashRiskComesFromTheCommandLine() =
        runTest {
            val tool =
                BashTool(
                    ShellClassifier(TreeSitterParser),
                    Sandbox(FakeHost.MAC, FakeTree()),
                    FakeCommandRunner { FakeRun() },
                    BashHost(ShellHost.UNIX, NoShells, emptyMap()),
                    backgroundScope,
                )

            assertEquals(Risk.READ_ONLY, tool.risk(bash("ls")))
            assertEquals(Risk.DESTRUCTIVE, tool.risk(bash("rm -rf x")))
            assertEquals(Risk.EXEC, tool.risk(JsonObject(emptyMap())))
            assertEquals("ls", tool.subject(bash("ls")))
            assertEquals(Segments(listOf("git status", "rm -rf x")), tool.segments(bash("git status && rm -rf x")))
        }
}

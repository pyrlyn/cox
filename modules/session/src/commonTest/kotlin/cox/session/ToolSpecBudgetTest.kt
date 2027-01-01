package cox.session

import cox.memory.memoryHome
import cox.protocol.ToolSpec
import cox.provider.testkit.FakeTransport
import cox.sandbox.testkit.FakeCommandRunner
import cox.sandbox.testkit.FakeConfinedFiles
import cox.sandbox.testkit.FakeHost
import cox.sandbox.testkit.FakeRun
import cox.sandbox.testkit.FakeTree
import cox.store.SqliteStore
import cox.store.testkit.withHome
import cox.tools.BashHost
import cox.tools.shell.ShellHost
import kotlinx.coroutines.coroutineScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val WORK = "/work"

/** What the built-in tools cost: every request of a session pays for the specs that are not deferred. */
class ToolSpecBudgetTest {
    /** The bytes of [spec] the model is sent: its description and its schema. */
    private fun cost(spec: ToolSpec): Int = (spec.description + spec.inputSchema.toString()).encodeToByteArray().size

    @Test
    fun theSpecsEveryRequestCarriesStayInsideTheirByteBudget() =
        withHome { home ->
            val tree = FakeTree().dir(WORK)
            val bash = BashHost(ShellHost.UNIX, NoShells, emptyMap())
            val machine =
                Machine(
                    http = FakeTransport(),
                    parser = null,
                    host = FakeHost.MAC,
                    files = FakeConfinedFiles(tree),
                    shell = ShellParts(FakeCommandRunner { FakeRun() }, tree, bash),
                )
            val store = SqliteStore.open(home)
            val specs =
                coroutineScope {
                    builtinTools(machine, ToolSources(null, store, memoryHome(home, WORK), this)).map { it.spec }
                }
            store.close()

            assertEquals(specs.map { it.name }.distinct(), specs.map { it.name }, "a tool is offered twice")
            val sent = specs.filterNot { it.deferred }.associate { it.name to cost(it) }
            assertTrue(sent.values.sum() <= SPEC_BUDGET, "${sent.values.sum()} bytes, budget $SPEC_BUDGET: $sent")
            for (spec in specs.filter { it.name in LONGEST }) {
                assertTrue(spec.description.length <= DESCRIPTION_LIMIT, "${spec.name}: ${spec.description.length}")
            }
        }

    private companion object {
        const val SPEC_BUDGET = 9_200
        const val DESCRIPTION_LIMIT = 600
        val LONGEST = setOf("read", "edit", "bash")
    }
}

package cox.session

import cox.protocol.CallId
import cox.protocol.Config
import cox.protocol.CoreConfig
import cox.protocol.PermissionsConfig
import cox.protocol.Risk
import cox.protocol.ToolCall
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.io.files.Path
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val SERVED = "/served"

private fun call(
    name: String,
    risk: Risk,
    subject: String,
) = ToolCall(CallId.new(), name, JsonObject(emptyMap()), risk, subject)

/** What `cox mcp` serves and how it gates, from the archive's `mcp_cmd.rs`. */
class ServeTest {
    private val tree = FakeTree().dir(SERVED)

    private val machine =
        Machine(
            http = FakeTransport(),
            parser = null,
            host = FakeHost.MAC,
            files = FakeConfinedFiles(tree),
            shell = ShellParts(FakeCommandRunner { FakeRun() }, tree, BashHost(ShellHost.UNIX, NoShells, emptyMap())),
        )

    @Test
    fun theDefaultSelectionReadsAndWritesAreOptInBashOnlyByName() =
        withHome { home ->
            val store = SqliteStore.open(home)
            val detached = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val places = Places(SERVED, home)

                fun names(selected: List<String>) =
                    servedTools(machine, store, places, detached, selected).map { it.spec.name }
                assertEquals(READ_ONLY_SERVED, names(READ_ONLY_SERVED))
                val withWrite = names(READ_ONLY_SERVED + WRITE_SERVED)
                assertEquals(READ_ONLY_SERVED.size + WRITE_SERVED.size, withWrite.size)
                assertTrue("apply_patch" in withWrite && "bash" !in withWrite, "$withWrite")
                assertEquals(listOf("bash", "read").sorted(), names(listOf("bash", "read", "no_such_tool")).sorted())
            } finally {
                detached.cancel()
                store.close()
            }
        }

    @Test
    fun theNeverPolicyRunsReadsAndRefusesWhatWouldAsk() {
        val places = Places(SERVED, Path(SERVED))
        val gate = neverGate(Config(), places)
        assertNull(gate.check(call("read", Risk.READ_ONLY, "$SERVED/a.txt")))
        val write = gate.check(call("edit", Risk.WRITE, "$SERVED/a.txt"))
        assertNotNull(write, "a write would ask, and nobody is there to answer")
        val denyRead = Config(permissions = PermissionsConfig(deny = listOf("Read($SERVED/secret)")))
        assertEquals(
            "denied by rule Read($SERVED/secret)",
            neverGate(denyRead, places).check(call("read", Risk.READ_ONLY, "$SERVED/secret")),
        )
    }

    @Test
    fun servedCallsRunInTheConfiguredRootsElseTheDirectoryItself() =
        withHome { home ->
            val store = SqliteStore.open(home)
            try {
                val places = Places(SERVED, home, projectRoot = "/repo")
                assertEquals(listOf(SERVED), servedCx(Config(), places, store).workspace.roots)
                val rooted = Config(core = CoreConfig(workspaceRoots = listOf("/a", "/b")))
                assertEquals(listOf("/a", "/b"), servedCx(rooted, places, store).workspace.writableRoots)
            } finally {
                store.close()
            }
        }
}

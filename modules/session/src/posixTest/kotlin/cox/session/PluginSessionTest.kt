package cox.session

import cox.pluginhost.LINK_DIGEST
import cox.pluginhost.MANIFEST_FILE
import cox.pluginhost.capabilityList
import cox.pluginhost.linkPackage
import cox.pluginhost.loadManifest
import cox.pluginhost.pluginDir
import cox.pluginhost.writeGrant
import cox.protocol.Config
import cox.protocol.Event
import cox.protocol.GrantScope
import cox.protocol.HookConfig
import cox.protocol.Level
import cox.protocol.SandboxMode
import cox.protocol.Submission
import cox.provider.Credentials
import cox.provider.HttpTransport
import cox.provider.testkit.FakeReply
import cox.provider.testkit.FakeTransport
import cox.provider.testkit.Scenario
import cox.provider.testkit.Scripted
import cox.store.SqliteStore
import cox.store.plugins
import cox.store.testkit.withHome
import fs.canonicalize
import fs.createDirAll
import fs.joinPath
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import platform.posix.getenv
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

/**
 * Granted plugins and the user's hook commands in a real session over a scratch home: the committed fixture plugins
 * run on kwa, and a hook command runs under the host's own sandbox.
 */
class PluginSessionTest {
    private fun results(events: List<Event>): List<Pair<Boolean, String>> =
        events.filterIsInstance<Event.ToolCallDone>().map { it.result.ok to it.result.visible }

    @Test
    fun theExamplePluginsHookCountsAFailedToolCallInItsKv() =
        withHome { home ->
            install(home, "example", fixture("example"))

            val (opened, _) = run(home, READ_MISSING, rig = Rig(surface = SessionSpec.TUI))

            assertEquals(emptyList(), opened.warnings)
            assertEquals("1", kv(home, "example", "failures"))
            // Its status segment and `/example:reset` are granted, so the terminal is told about them.
            val declared =
                opened.pluginUi
                    ?.declares()
                    .orEmpty()
                    .single()
            assertEquals("example" to listOf("reset"), declared.plugin to declared.commands.map { it.name })
            assertTrue(declared.slots.isNotEmpty(), "$declared")
        }

    @Test
    fun theGoExampleRunsUnderWasiAndCountsTheSame() =
        withHome { home ->
            install(home, "example-go", fixture("example-go"))

            val (opened, _) = run(home, READ_MISSING)

            assertEquals(emptyList(), opened.warnings)
            assertEquals("1", kv(home, "example-go", "failures"))
            // Headless draws nothing, so the same grants declare nothing there.
            assertEquals(emptyList(), opened.pluginUi?.declares().orEmpty())
        }

    @Test
    fun aPluginThatIsNotGrantedDoesNotLoadAndSaysHowToLoadIt() =
        withHome { home ->
            linkPackage(pluginDir(home.toString(), "example"), fixture("example"))

            val (opened, _) = run(home, READ_MISSING)

            val warning = opened.warnings.single()
            assertTrue(warning.startsWith("plugin example is not loaded: it asks for "), warning)
            assertTrue(warning.endsWith("and needs approval; run `cox plugin enable example`"), warning)
            assertEquals(null, kv(home, "example", "failures"))
            // The terminal can ask instead: a yes is stored under the link's digest, for the user.
            val ask = opened.grantAsks.single()
            assertEquals(Triple("example", GrantScope.User, LINK_DIGEST), Triple(ask.plugin.id, ask.scope, ask.digest))
            assertEquals(capabilityList(ask.manifest), ask.added)
        }

    @Test
    fun aGrantedPluginToolRunsAsAModelsCallWouldAndStreamsItsLines() =
        withHome { home ->
            val dir = Path(home, "demo-package")
            createDirAll(dir)
            write(Path(dir, MANIFEST_FILE), DEMO_MANIFEST.encodeToByteArray())
            write(Path(dir, "plugin.wasm"), TOOL_GUEST.hexToByteArray())
            install(home, "demo", dir.toString())

            val (opened, events) = run(home, CALL_ECHO)

            assertEquals(emptyList(), opened.warnings)
            assertEquals(listOf(true to "done"), results(events))
            assertTrue(events.any { it is Event.ToolCallOutput && it.delta == "halfway" }, "$events")
        }

    @Test
    fun theExamplePluginCountsTurnsFromTheEventTap() =
        withHome { home ->
            install(home, "example", fixture("example"))

            coroutineScope {
                val spec =
                    SessionSpec(Config(), Places(work(home), home), standIns = StandIns(Scripted(Scenario.parse(TEXT))))
                val opened = openSession(spec, machine(), Credentials.NONE, this)
                opened.session.submit(Submission.UserTurn("go", emptyList(), confirmThink = false))
                // The tap hands the batch to the plugin off the turn's path, so the count lands a moment later.
                val turns = eventually { kv(home, "example", "turns") }
                opened.close()

                assertEquals("1", turns)
            }
        }

    @Test
    fun aSectionThePluginServesAnswersAMainTurnWithTheKeyAddedByTheHost() =
        withHome { home ->
            install(home, "jev", fixture("jev"))
            val wire = FakeTransport(FakeReply.body(JEV_REPLY))
            val config = Config().let { it.copy(tiers = it.tiers.copy(code = it.tiers.code.copy(provider = TYPESAFE))) }
            val key = Credentials({ if (it == "TYPESAFE_API_KEY") TEST_KEY else null }, { null })

            coroutineScope {
                val spec = SessionSpec(config, Places(work(home), home))
                val opened = openSession(spec, machine(http = wire), key, this)
                val seen = ArrayList<Event>()
                launch { for (event in opened.session.events) seen += event }
                opened.session.submit(Submission.UserTurn("go", emptyList(), confirmThink = false))
                // Queued by the guest inside the call, emitted after the next event.
                val warned = eventually { seen.filterIsInstance<Event.Notice>().find { "decision model" in it.text } }
                opened.close()

                assertEquals(emptyList(), opened.warnings)
                val call = wire.calls.single()
                assertEquals("https://api.typesafe.ai/v1/systemone", call.url)
                assertEquals("Bearer $TEST_KEY", call.headers.single { it.name == "authorization" }.value)
                assertEquals(JEV_REPLY, seen.filterIsInstance<Event.TextDelta>().joinToString("") { it.text })
                assertEquals(Level.WARN, warned?.level)
            }
        }

    @Test
    fun aUsersHookCommandBlocksACallUnderTheSandbox() =
        withHome { home ->
            val hook = HookConfig(command = "echo not here >&2; exit 2")
            val config = Config().let { it.copy(hooks = it.hooks.copy(events = mapOf("PreToolUse" to listOf(hook)))) }
            val sandboxed = config.copy(sandbox = config.sandbox.copy(mode = SandboxMode.WORKSPACE_WRITE))

            val (_, events) = run(home, READ_MISSING, sandboxed, Rig(machine(shell = true)))

            val notices = events.filterIsInstance<Event.Notice>().map { it.text }
            assertEquals(listOf(false to "blocked by hook: not here"), results(events), "$notices")
        }

    private companion object {
        const val READ_MISSING =
            """{"turn":[{"tool_calls":[{"name":"read","input":{"path":"missing.txt"}}]},{"text":"ok"}]}"""

        const val TYPESAFE = "typesafe"
        const val TEST_KEY = "test-typesafe-key"
        const val JEV_REPLY = """{"model":"jev-latest","answer":"ok"}"""

        const val CALL_ECHO = """{"turn":[{"tool_calls":[{"name":"wasm__demo__echo","input":{}}]},{"text":"ok"}]}"""

        const val DEMO_MANIFEST =
            "api = 1\nid = \"demo\"\nversion = \"0.1.0\"\nname = \"Demo\"\nwasm = \"plugin.wasm\"\n\n" +
                "[capabilities]\ntools = [\"echo\"]\n"

        /**
         * `cox_init` declares one read-only tool, `echo`; `cox_tool_call` writes one `cox_output` line and answers
         * `{"text":"done"}`. Compiled with `wasm-tools parse` 1.263.0, then `wasm-tools strip --all`, from:
         *
         * ```wat
         * (module
         *   (import "extism:host/env" "alloc" (func $alloc (param i64) (result i64)))
         *   (import "extism:host/env" "store_u8" (func $store (param i64 i32)))
         *   (import "extism:host/env" "output_set" (func $output_set (param i64 i64)))
         *   (import "cox:host/v1" "cox_output" (func $cox_output (param i64) (result i64)))
         *   (memory (export "memory") 1)
         *   (data (i32.const 0) "<init><line><answer>")
         *   (func $block (param $from i64) (param $n i64) (result i64) (local $off i64) (local $i i64)
         *     (local.set $off (call $alloc (local.get $n)))
         *     (block $done (loop $copy
         *       (br_if $done (i64.ge_u (local.get $i) (local.get $n)))
         *       (call $store (i64.add (local.get $off) (local.get $i))
         *         (i32.load8_u (i32.wrap_i64 (i64.add (local.get $from) (local.get $i)))))
         *       (local.set $i (i64.add (local.get $i) (i64.const 1)))
         *       (br $copy)))
         *     (local.get $off))
         *   (func (export "cox_init") (result i32)
         *     (call $output_set (call $block (i64.const 0) (i64.const 72)) (i64.const 72))
         *     (i32.const 0))
         *   (func (export "cox_tool_call") (result i32)
         *     (drop (call $cox_output (call $block (i64.const 72) (i64.const 9))))
         *     (call $output_set (call $block (i64.const 81) (i64.const 15)) (i64.const 15))
         *     (i32.const 0)))
         * ```
         *
         * where the data is `{"tools":[{"name":"echo","description":"Says done","risk":"read_only"}]}`, `"halfway"`
         * and `{"text":"done"}`.
         */
        const val TOOL_GUEST =
            "0061736d01000000011a0560017e017e60027e7f0060027e7e0060027e7e017e6000017f026a040f65787469736d3a686f73" +
                "742f656e7605616c6c6f6300000f65787469736d3a686f73742f656e760873746f72655f753800010f65787469736d3a686f" +
                "73742f656e760a6f75747075745f73657400020b636f783a686f73742f76310a636f785f6f75747075740000030403030404" +
                "0503010001072503066d656d6f7279020008636f785f696e697400050d636f785f746f6f6c5f63616c6c00060a5f03320102" +
                "7e20011000210202400340200320015a0d01200220037c200020037ca72d00001001200342017c21030c000b0b20020b1000" +
                "420042c800100442c800100241000b190042c8004209100410031a42d100420f1004420f100241000b0b66010041000b607b" +
                "22746f6f6c73223a5b7b226e616d65223a226563686f222c226465736372697074696f6e223a225361797320646f6e65222c" +
                "227269736b223a22726561645f6f6e6c79227d5d7d2268616c66776179227b2274657874223a22646f6e65227d"
    }
}

/** A granted plugin's external agents in a real session over a scratch home, with nothing on `PATH`. */
class PluginAgentsSessionTest {
    @Test
    fun aPluginsExternalAgentNeverRunsBareWhereNoSandboxCanWrapIt() =
        withHome { home ->
            install(home, "cursor", fixture("cursor"))

            val (opened, _) = run(home, TEXT, rig = Rig(machine(shell = false)))

            val skipped = "plugin cursor: external agent cursor skipped: cannot run under the sandbox: "
            assertEquals(listOf(skipped + "no sandbox backend on this host"), opened.warnings)
            assertEquals(emptyList(), opened.session.externalAgents)
        }

    @Test
    fun aPluginsExternalAgentWhoseCliIsMissingIsLeftOutWithAWarning() =
        withHome { home ->
            install(home, "cursor", fixture("cursor"))
            // The user's own choice to run unsandboxed is the one way an agent's CLI starts bare.
            val bare = Config().let { it.copy(sandbox = it.sandbox.copy(mode = SandboxMode.DANGER_FULL_ACCESS)) }

            val (opened, _) = run(home, TEXT, bare, Rig(machine(shell = false)))

            val leftOut = "external agent cursor (plugin cursor) left out: `agent` is not on PATH"
            assertEquals(listOf(leftOut), opened.warnings)
            assertEquals(emptyList(), opened.session.externalAgents)
        }

    @Test
    fun aPluginsCloudAgentWithoutItsKeyIsLeftOutWithAWarning() =
        withHome { home ->
            install(home, "cursor-cloud", fixture("cursor-cloud"))

            val (opened, _) = run(home, TEXT)

            assertEquals(listOf("cloud agent cursor-cloud left out: CURSOR_API_KEY is not set"), opened.warnings)
            assertEquals(emptyList(), opened.session.externalAgents)
        }

    @Test
    fun aPluginsCloudAgentWithItsKeyIsABackgroundOnlyAgent() =
        withHome { home ->
            install(home, "cursor-cloud", fixture("cursor-cloud"))
            val key = Credentials({ if (it == "CURSOR_API_KEY") "test-cursor-key" else null }, { null })

            val (opened, _) = run(home, TEXT, rig = Rig(credentials = key))

            assertEquals(emptyList(), opened.warnings)
            val agent = opened.session.externalAgents.single()
            assertEquals("cursor-cloud", agent.name)
            assertTrue(agent.backgroundOnly)
        }
}

private const val TEXT = """{"turn":[{"text":"ok"}]}"""

// Only the parts these tests need: nothing reads the real homes, and the provider is scripted.
private fun machine(
    shell: Boolean = false,
    http: HttpTransport? = null,
): Machine =
    hostMachine().let {
        val plugins =
            hostPlugins().let { p ->
                PluginParts(p.discover, p.module, p.mounts, p.loader, http ?: p.http, p.agents)
            }
        Machine(it.http, null, it.host, it.files, it.shell.takeIf { shell }, HomeParts(plugins = plugins))
    }

/** How [run] opens its session, past the config: the machine, the keys it sees and the surface it runs on. */
private class Rig(
    val machine: Machine = machine(),
    val credentials: Credentials = Credentials.NONE,
    val surface: String = SessionSpec.HEADLESS,
)

private suspend fun run(
    home: Path,
    scenario: String,
    config: Config = Config(),
    rig: Rig = Rig(),
): Pair<Opened, List<Event>> =
    coroutineScope {
        val spec =
            SessionSpec(
                config = config,
                places = Places(work(home), home),
                surface = rig.surface,
                standIns = StandIns(provider = Scripted(Scenario.parse(scenario))),
            )
        val opened = openSession(spec, rig.machine, rig.credentials, this)
        val seen = ArrayList<Event>()
        launch { for (event in opened.session.events) seen += event }
        opened.session.submit(Submission.UserTurn("go", emptyList(), confirmThink = false))
        opened.close()
        opened to seen
    }

private const val FIXTURES = "COX_PLUGIN_FIXTURES"

@OptIn(ExperimentalForeignApi::class)
private fun fixture(id: String): String =
    joinPath(getenv(FIXTURES)?.toKString() ?: error("$FIXTURES is not set"), id).toString()

// Links [dir] as user plugin [id] and grants what its manifest asks, as `cox plugin link` and `enable` would.
private suspend fun install(
    home: Path,
    id: String,
    dir: String,
) {
    linkPackage(pluginDir(home.toString(), id), dir)
    val manifest = loadManifest(dir, id).manifest
    val store = SqliteStore.open(home)
    try {
        val source =
            buildJsonObject {
                put("kind", "link")
                put("path", dir)
            }
        store.plugins().writeGrant(id, GrantScope.User, LINK_DIGEST, capabilityList(manifest), source)
    } finally {
        store.close()
    }
}

// Polls [read] until it answers, for what a plugin does off the session's own path. The wait is real time, as the
// plugin's pump runs outside the test's virtual clock; [read] runs on the test's own thread.
private suspend fun <T : Any> eventually(read: suspend () -> T?): T? {
    repeat(POLLS) {
        read()?.let { return it }
        withContext(Dispatchers.Default) { delay(POLL) }
    }
    return read()
}

private const val POLLS = 500
private val POLL = 20.milliseconds

private fun work(home: Path): String {
    val dir = Path(home, "work")
    createDirAll(dir)
    return canonicalize(dir).toString()
}

private suspend fun kv(
    home: Path,
    id: String,
    key: String,
): String? {
    val store = SqliteStore.open(home)
    return try {
        store.plugins().kvGet(id, key)?.decodeToString()
    } finally {
        store.close()
    }
}

private fun write(
    path: Path,
    bytes: ByteArray,
) {
    SystemFileSystem.sink(path).buffered().use { it.write(bytes) }
}

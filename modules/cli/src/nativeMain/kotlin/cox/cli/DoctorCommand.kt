package cox.cli

import cli.CommandBuilder
import cox.config.LoadedConfig
import cox.protocol.StoreError
import cox.protocol.StoreException
import cox.provider.Credentials
import cox.session.CheckResult
import cox.session.McpServers
import cox.session.checkApiKeys
import cox.session.checkMcpAuth
import cox.session.checkMcpSandbox
import cox.session.checkSandbox
import cox.session.hostMachine
import cox.store.SqliteStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import kotlinx.io.IOException
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.writeString
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import process.Command
import process.ProcessException
import process.runBounded
import kotlin.time.Duration.Companion.seconds

internal const val DOCTOR = "doctor"

internal fun CommandBuilder.doctorCommand() {
    subcommand(DOCTOR) { doc("Report why cox will or will not work on this machine.") }
}

/**
 * `cox doctor`: the archive's checks whose subsystems this build has, in its order. The rest print nothing until
 * they exist (docs/design/k5-surfaces.md). Exit 1 when any row fails.
 */
internal suspend fun runDoctor(
    json: Boolean,
    loaded: LoadedConfig,
    place: RunPlace,
): Int {
    val config = loaded.config
    val host = place.host
    val environment = host.environment
    val machine = hostMachine()
    val mcp = place.mcpHost()
    val servers = McpServers(config, place.places(), machine, mcp).discovered().servers
    val ui = terminalUiRows(loaded, place)
    val rows =
        listOfNotNull(
            homeWritable(place.home, environment),
            database(place.home),
            // Provider keys come from the environment only in this build, as `cox run` reads them.
            checkApiKeys(config, Credentials({ environment[it] }, { null })),
            checkSandbox(machine.host, config),
            git(),
            terminal(environment, ui.details),
            CheckResult.ok("voice", "not built in this cox"),
            ui.keybindings,
            checkMcpSandbox(servers),
        ) + pluginRows(place, config) +
            servers.filterValues { it.url != null }.keys.sorted().map {
                checkMcpAuth(it, mcp.secrets, mcp.platform.clock())
            }
    if (json) {
        host.console.out(PRETTY.encodeToString(JsonArray.serializer(), JsonArray(rows.map(::row))))
    } else {
        rows.forEach { human(it, host.console) }
    }
    return if (rows.any { it.status == CheckResult.FAIL }) EXIT_FAILURE else EXIT_OK
}

private const val HOME_ROW = "COX_HOME writable"
private const val GIT_TIMEOUT_S = 10
private const val GIT_OUTPUT = 4L * 1024

@OptIn(ExperimentalSerializationApi::class)
private val PRETTY =
    Json {
        prettyPrint = true
        prettyPrintIndent = "  "
    }

private fun row(result: CheckResult) =
    buildJsonObject {
        put("check", JsonPrimitive(result.check))
        put("status", JsonPrimitive(result.status))
        put("detail", JsonPrimitive(result.detail))
        put("fix", JsonPrimitive(result.fix))
    }

/** One row as the human output prints it: the status line, then a `fix:` line unless it passed. */
internal fun human(
    result: CheckResult,
    console: Console,
) {
    val mark =
        when (result.status) {
            CheckResult.OK -> "✓"
            CheckResult.WARN -> "⚠"
            CheckResult.FAIL -> "✗"
            else -> "?"
        }
    console.out("${result.check}: $mark ${result.detail}")
    if (result.fix.isNotEmpty() && result.status != CheckResult.OK) console.out("  fix: ${result.fix}")
}

private fun homeWritable(
    home: Path,
    environment: Map<String, String>,
): CheckResult {
    val named = environment["COX_HOME"] ?: "~/.cox"
    val probe = Path(home, ".cox_write_test")
    return try {
        SystemFileSystem.createDirectories(home)
        SystemFileSystem.sink(probe).buffered().use { it.writeString("test") }
        SystemFileSystem.delete(probe, mustExist = false)
        CheckResult.ok(HOME_ROW, home.toString())
    } catch (e: IOException) {
        CheckResult.fail(HOME_ROW, "cannot write to $home: ${e.message}", "ensure $named is writable")
    }
}

/**
 * A newer schema gets its own fix: the file is sound and a newer cox still uses it, so "remove cox.db" would throw
 * away that cox's sessions and ledger.
 */
private suspend fun database(home: Path): CheckResult =
    try {
        SqliteStore.open(home).close()
        CheckResult.ok("db", "database opens and schema is valid")
    } catch (e: StoreException) {
        val newer = e.error as? StoreError.SchemaNewer
        if (newer != null) {
            CheckResult.fail(
                "db",
                "cox.db schema ${newer.db} is newer than this cox (${newer.binary}); a newer cox wrote it",
                "update this cox (e.g. `brew upgrade cox`, or the app's own update) or run the newer one; keep cox.db",
            )
        } else {
            CheckResult.fail("db", "cannot open database: ${e.message}", "remove ${Path(home, "cox.db")} and retry")
        }
    }

private suspend fun git(): CheckResult {
    val missing = CheckResult.fail("git", "git not found on PATH", "install git from https://git-scm.com/")
    return withContext(Dispatchers.IO) {
        try {
            val ran = Command("git", listOf("--version")).runBounded(GIT_TIMEOUT_S.seconds, GIT_OUTPUT)
            if (ran.status.success) CheckResult.ok("git", ran.stdout.decodeToString().trim()) else missing
        } catch (_: ProcessException) {
            missing
        }
    }
}

/** `TERM` and the colour, then what the terminal UI adds ([details]: the size, the theme, the capabilities). */
private fun terminal(
    environment: Map<String, String>,
    details: List<String>,
): CheckResult {
    val term =
        environment["TERM"]
            ?: return CheckResult.warn("terminal", "TERM not set", "set TERM=xterm-256color or your terminal's type")
    val colour = if (environment["COLORTERM"] != null) "true colour detected" else "true colour unknown"
    return CheckResult.ok("terminal", (listOf("TERM=$term", colour) + details).joinToString(", "))
}

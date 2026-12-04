package cox.cli

import cli.Matches
import cox.config.LoadedConfig
import cox.config.findGitRoot
import cox.config.parseToml
import cox.mcp.KeyringSecrets
import cox.mcp.Prompt
import cox.protocol.ApprovalPolicy
import cox.protocol.Config
import cox.protocol.CoxJson
import cox.protocol.Provider
import cox.protocol.ProviderError
import cox.protocol.ProviderException
import cox.protocol.SessionId
import cox.protocol.StoreException
import cox.protocol.Submission
import cox.protocol.Tier
import cox.provider.Credentials
import cox.provider.testkit.Scenario
import cox.provider.testkit.Scripted
import cox.sanitize.sanitize
import cox.sanitize.scrub
import cox.session.McpHost
import cox.session.Opened
import cox.session.Places
import cox.session.SessionException
import cox.session.SessionSpec
import cox.session.StandIns
import cox.session.hostMachine
import cox.session.openSession
import cox.store.SqliteStore
import cox.store.latestSessionFor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.io.IOException
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readString
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlin.time.Duration.Companion.seconds

/** Where one `cox run` runs: the folder of the line (after `--cwd`), the cox home, and the host it reads from. */
internal class RunPlace(
    val cwd: Path,
    val home: Path,
    val host: Host,
) {
    /** The places of a session in [folder]: the canonical folder, the cox home, the user's home and the checkout. */
    fun places(folder: Path = cwd): Places {
        val resolved = SystemFileSystem.resolve(folder)
        return Places(
            cwd = resolved.toString(),
            home = home,
            userHome = userHome(host.environment),
            projectRoot = findGitRoot(resolved)?.toString(),
        )
    }

    /** MCP as this line reaches it: tokens in the keyring, and [login] where a person can open a URL. */
    fun mcpHost(login: Prompt? = null): McpHost {
        val devices = host.devices
        return McpHost(devices.mcp(host.environment), KeyringSecrets(devices.keyring), devices.opener, login)
    }
}

/**
 * `cox run -p <prompt>`: one user turn on a new or resumed session, printed as [OutputFormat] says, exiting with
 * the turn's own code (0 done, 1 error, 2 denied, 3 budget, 4 interrupted).
 */
internal suspend fun runHeadless(
    matches: Matches,
    loaded: LoadedConfig,
    place: RunPlace,
): Int {
    val console = place.host.console
    // Where a detached `bash` keeps running; it ends with the run.
    val context = currentCoroutineContext()
    val detached = CoroutineScope(context + SupervisorJob(context[Job]))
    return try {
        // Both are refused before a session opens, so a mistyped line costs nothing.
        val prompt = prompt(matches, place.host) ?: throw Refused(NO_LISTING)
        val asked = Asked(prompt, format(matches), answerSchema(matches, place.cwd))
        val opened = open(matches, loaded, place, detached)
        // A server that did not start or could not be sandboxed: the run goes on without it.
        opened.warnings.forEach { console.err("cox: warning: ${sanitize(scrub(it))}") }
        val outcome =
            try {
                turn(opened, matches, loaded, place.host, asked)
            } finally {
                opened.close()
            }
        print(outcome, asked.format, console)
        outcome.exitCode()
    } catch (e: Refused) {
        fail(e.message.orEmpty(), console)
    } catch (e: SessionException) {
        fail(e.error.message, console)
    } catch (e: ProviderException) {
        fail(e.message.orEmpty(), console)
    } catch (e: StoreException) {
        fail(e.message.orEmpty(), console)
    } finally {
        detached.cancel()
    }
}

// The archive's `cox run` without a prompt listed the sessions to resume; that listing comes with `cox sessions`.
private const val NO_LISTING = "`cox run` needs a prompt (-p or --prompt-stdin); the resume listing is not built yet"

private class Asked(
    val prompt: String,
    val format: OutputFormat,
    val schema: AnswerSchema?,
)

private fun format(matches: Matches): OutputFormat {
    val wire = matches.value("output_format") ?: OutputFormat.TEXT.wire
    return OutputFormat.of(wire) ?: throw Refused("unknown --output-format `$wire` (text | json | stream-json)")
}

private suspend fun prompt(
    matches: Matches,
    host: Host,
): String? = if (matches.flag("prompt_stdin")) promptLine(host.stdin()) else matches.value("prompt")

private suspend fun open(
    matches: Matches,
    loaded: LoadedConfig,
    place: RunPlace,
    detached: CoroutineScope,
): Opened {
    val environment = place.host.environment
    val places = place.places()
    // Headless defaults to `never`: nobody is there to answer an ask.
    val config = if (matches.value("approve") == null) loaded.config.never() else loaded.config
    val spec =
        SessionSpec(
            config = config,
            places = places,
            answer = matches.value("answer"),
            resume = resumed(matches, place.home, Path(places.cwd)),
            standIns =
                StandIns(
                    provider = double(environment, place.host.cwd),
                    sidecar = processSidecar(environment, place.home),
                ),
        )
    // Provider keys still come from the environment only; the keyring holds MCP tokens so far.
    val credentials = Credentials({ environment[it] }, { null })
    // Headless: no login prompt, so a server that wants one is a warning and the run goes on.
    return openSession(
        spec,
        hostMachine(),
        credentials,
        detached,
        place.mcpHost(),
    )
}

private suspend fun turn(
    opened: Opened,
    matches: Matches,
    loaded: LoadedConfig,
    host: Host,
    asked: Asked,
): Outcome {
    val session = opened.session
    val deep = matches.flag("deep")
    // Only a flag is think consent: `--deep`, or `--mode architect` like it.
    val confirmThink = deep || matches.value("mode") == ARCHITECT
    if (deep) session.submit(Submission.SwitchModel(Tier.THINK))
    // With any policy but `never` a driver answers asks on stdin, within `hooks.timeout_s`.
    val timeout =
        if (opened.config.permissions.approval == ApprovalPolicy.NEVER) null else hooksTimeoutS(loaded).seconds
    val approver = Approver(timeout) { host.stdin() }
    val output = Output(asked.format, host.console)
    val outcome = drive(session, Submission.UserTurn(asked.prompt, emptyList(), confirmThink), approver, output)
    asked.schema?.hold(outcome) { retry ->
        drive(session, Submission.UserTurn(retry, emptyList(), confirmThink), approver, output, outcome)
    }
    return outcome
}

private fun print(
    outcome: Outcome,
    format: OutputFormat,
    console: Console,
) {
    when (format) {
        OutputFormat.TEXT -> console.out(outcome.result)
        OutputFormat.JSON -> console.out(outcome.summary().toString())
        OutputFormat.STREAM_JSON -> console.out(outcome.resultLine().toString())
    }
    if (outcome.schemaErrors.isNotEmpty()) {
        console.err("Error: the answer does not match --json-schema after one retry:")
        outcome.schemaErrors.forEach { console.err("- $it") }
    }
}

private const val ARCHITECT = "architect"
private const val HOOKS_TIMEOUT_S = 120

private fun Config.never(): Config = copy(permissions = permissions.copy(approval = ApprovalPolicy.NEVER))

// `hooks` is not in the protocol's config yet; the effective tree has it with its default.
private fun hooksTimeoutS(loaded: LoadedConfig): Int =
    ((loaded.tree["hooks"] as? JsonObject)?.get("timeout_s") as? JsonPrimitive)?.intOrNull ?: HOOKS_TIMEOUT_S

/** The session `--continue` or `--resume` names; `null` starts a new one. */
private suspend fun resumed(
    matches: Matches,
    home: Path,
    cwd: Path,
): SessionId? {
    val text = matches.value("resume")
    return when {
        text != null -> runCatching { SessionId(text) }.getOrNull() ?: throw Refused("invalid session id '$text'")
        matches.flag("continue") -> latest(home, cwd)
        else -> null
    }
}

private suspend fun latest(
    home: Path,
    cwd: Path,
): SessionId {
    val store = SqliteStore.open(home)
    return try {
        store.latestSessionFor(cwd.toString())
    } finally {
        store.close()
    }
}

package cox.cli

import cli.Matches
import cox.config.LoadedConfig
import cox.config.findGitRoot
import cox.config.parseToml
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
import cox.session.Opened
import cox.session.Places
import cox.session.SessionException
import cox.session.SessionSpec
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
)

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
    val prompt = prompt(matches, place.host) ?: return fail(NO_LISTING, console)
    val wire = matches.value("output_format") ?: OutputFormat.TEXT.wire
    val format =
        OutputFormat.of(wire) ?: return fail("unknown --output-format `$wire` (text | json | stream-json)", console)
    // Where a detached `bash` keeps running; it ends with the run.
    val context = currentCoroutineContext()
    val detached = CoroutineScope(context + SupervisorJob(context[Job]))
    return try {
        val opened = open(matches, loaded, place, detached)
        val outcome =
            try {
                turn(opened, matches, loaded, place.host, format, prompt)
            } finally {
                opened.close()
            }
        print(outcome, format, console)
        outcome.exitCode()
    } catch (e: RunRefused) {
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
    val cwd = SystemFileSystem.resolve(place.cwd)
    // Headless defaults to `never`: nobody is there to answer an ask.
    val config = if (matches.value("approve") == null) loaded.config.never() else loaded.config
    val spec =
        SessionSpec(
            config = config,
            places =
                Places(
                    cwd = cwd.toString(),
                    home = place.home,
                    userHome = (environment["HOME"] ?: environment["USERPROFILE"])?.takeIf { it.isNotEmpty() },
                    projectRoot = findGitRoot(cwd)?.toString(),
                ),
            answer = matches.value("answer"),
            resume = resumed(matches, place.home, cwd),
            provider = double(environment, place.host.cwd),
        )
    // The keyring is not wired into this build yet: keys come from the environment only.
    val credentials = Credentials({ environment[it] }, { null })
    return openSession(spec, hostMachine(), credentials, detached)
}

private suspend fun turn(
    opened: Opened,
    matches: Matches,
    loaded: LoadedConfig,
    host: Host,
    format: OutputFormat,
    prompt: String,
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
    return drive(session, Submission.UserTurn(prompt, emptyList(), confirmThink), format, approver, host.console)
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
    matches.value("resume")?.let { text ->
        return runCatching { SessionId(text) }.getOrNull()
            ?: throw RunRefused("invalid session id '$text'")
    }
    if (!matches.flag("continue")) return null
    val store = SqliteStore.open(home)
    return try {
        store.latestSessionFor(cwd.toString())
    } finally {
        store.close()
    }
}

/**
 * `COX_PROVIDER=scripted` answers every call from the scenario `COX_SCENARIO` names, a path from where cox started;
 * nothing is sent anywhere. The archive's end-to-end tests run on it.
 */
private fun double(
    environment: Map<String, String>,
    started: Path,
): Provider? {
    val name = environment["COX_PROVIDER"].orEmpty()
    return when {
        name.isEmpty() -> null
        name.equals(SCRIPTED, ignoreCase = true) -> Scripted(scenario(environment["COX_SCENARIO"], started))
        else -> throw ProviderException(ProviderError.Unsupported("COX_PROVIDER=$name"))
    }
}

private const val SCRIPTED = "scripted"

private fun scenario(
    name: String?,
    started: Path,
): Scenario {
    name ?: throw ProviderException(ProviderError.BadRequest("COX_SCENARIO is required when COX_PROVIDER=scripted"))
    val path = if (Path(name).isAbsolute) Path(name) else Path(started, name)
    return try {
        val text = SystemFileSystem.source(path).buffered().use { it.readString() }
        CoxJson.decodeFromJsonElement(Scenario.serializer(), parseToml(text, path.toString()))
    } catch (e: IOException) {
        throw ProviderException(ProviderError.BadRequest("cannot read COX_SCENARIO $path: ${e.message}"), e)
    } catch (e: SerializationException) {
        throw ProviderException(ProviderError.BadRequest("COX_SCENARIO $path: ${e.message}"), e)
    }
}

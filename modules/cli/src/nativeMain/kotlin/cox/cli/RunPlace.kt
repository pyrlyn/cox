package cox.cli

import cli.Matches
import cox.config.LoadedConfig
import cox.config.findGitRoot
import cox.config.findMainCheckout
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
import cox.provider.Credentials
import cox.provider.testkit.Scenario
import cox.provider.testkit.Scripted
import cox.session.McpHost
import cox.session.Opened
import cox.session.Origin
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

/** Where one `cox run` runs: the folder of the line (after `--cwd`), the cox home, and the host it reads from. */
internal class RunPlace(
    val cwd: Path,
    val home: Path,
    val host: Host,
) {
    /**
     * The places of a session in [folder]: the canonical folder, the cox home, the user's home, the checkout and the
     * main checkout its worktrees share.
     */
    fun places(folder: Path = cwd): Places {
        val resolved = SystemFileSystem.resolve(folder)
        return Places(
            cwd = resolved.toString(),
            home = home,
            userHome = userHome(host.environment),
            projectRoot = findGitRoot(resolved)?.toString(),
            project = findMainCheckout(resolved)?.toString(),
        )
    }

    /** MCP as this line reaches it: tokens in the keyring, and [login] where a person can open a URL. */
    fun mcpHost(login: Prompt? = null): McpHost {
        val devices = host.devices
        return McpHost(
            devices.mcp.platform(host.environment),
            KeyringSecrets(devices.mcp.keyring),
            devices.mcp.opener,
            login,
        )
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
    return guarded(console) { detached ->
        // Both are refused before a session opens, so a mistyped line costs nothing.
        val prompt = prompt(matches, place.host) ?: throw Refused(NO_LISTING)
        val asked = asked(prompt, matches, place.cwd)
        headless(open(matches, loaded, place, detached), asked, console, place.host.stdin)
    }
}

// The archive's `cox run` without a prompt listed the sessions to resume; that listing comes with `cox sessions`.
private const val NO_LISTING = "`cox run` needs a prompt (-p or --prompt-stdin); the resume listing is not built yet"

private fun asked(
    prompt: String,
    matches: Matches,
    cwd: Path,
): Asked {
    val deep = matches.flag("deep")
    return Asked(
        prompt = prompt,
        format = outputFormat(matches.value("output_format")),
        schema = answerSchema(matches, cwd),
        deep = deep,
        // Only a flag is think consent: `--deep`, or `--mode architect` like it.
        confirmThink = deep || matches.value("mode") == ARCHITECT,
    )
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
    // Headless defaults to `never`: nobody is there to answer an ask.
    val config = if (matches.value("approve") == null) loaded.config.never() else loaded.config
    val resume = resumed(matches, place.home, Path(place.places().cwd))
    // Headless: no login prompt, so a server that wants one is a warning and the run goes on.
    return place.open(config, matches.value("answer"), resume?.let(Origin::Resume), detached)
}

private const val ARCHITECT = "architect"

private fun Config.never(): Config = copy(permissions = permissions.copy(approval = ApprovalPolicy.NEVER))

/** The session `--continue` or `--resume` names; `null` starts a new one. */
internal suspend fun resumed(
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

package cox.session

import cox.core.Permission
import cox.core.PermissionConfigException
import cox.core.StreamJsonMapper
import cox.jsonrpc.Pipe
import cox.jsonrpc.PipeLines
import cox.pluginapi.AgentMode
import cox.pluginhost.ExternalAgentCommand
import cox.pluginhost.ExternalAgentException
import cox.protocol.ApprovalPolicy
import cox.protocol.CHILD_ENV_ALLOWLIST
import cox.protocol.Config
import cox.protocol.CoreError
import cox.protocol.CoreException
import cox.protocol.Event
import cox.protocol.ExternalAgent
import cox.protocol.PermissionMode
import cox.protocol.SandboxMode
import cox.protocol.Segments
import cox.protocol.TurnId
import cox.protocol.Usage
import cox.provider.Credentials
import cox.sandbox.Backend
import cox.sandbox.Sandbox
import cox.sandbox.SandboxScope
import cox.sanitize.sanitize
import cox.syntax.SyntaxParser
import cox.tools.shell.ShellClassifier
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One started external agent: its stdin and stdout, and what it last wrote to stderr. Closing it kills its tree. */
public interface AgentProcess : Pipe {
    /** The last bytes the agent wrote to stderr, as text, to explain a failed run. */
    public fun stderrTail(): String
}

/** Starts an external agent's wrapped argv in a directory with exactly the environment given. */
public fun interface AgentSpawner {
    /** Throws [ExternalAgentException] when the program cannot be started. */
    public fun spawn(
        argv: List<String>,
        cwd: String,
        env: Map<String, String>,
    ): AgentProcess
}

/**
 * How one granted entry's CLI is started for a turn: its wrapped argv plus what the driver adds, in the session's
 * directory, with the child allowlist of the environment and the key from `key_env` only, so cox's own provider keys
 * stay behind. Shared by the stream-json driver here and the ACP driver in `:acp`, so an agent starts one way.
 */
public class AgentLaunch(
    private val command: ExternalAgentCommand,
    private val key: String,
    private val cwd: String,
    environment: Map<String, String>,
    private val spawner: AgentSpawner,
) {
    private val env = CHILD_ENV_ALLOWLIST.mapNotNull { name -> environment[name]?.let { name to it } }.toMap()

    /** The dispatch name. */
    public val name: String get() = command.name

    /** Starts the agent with [extra] after its own arguments; a start that fails is the agent's error. */
    public fun start(extra: List<String> = emptyList()): AgentProcess =
        try {
            spawner.spawn(command.argv + extra, cwd, env + (command.keyEnv to key))
        } catch (failed: ExternalAgentException) {
            throw failure("cannot start: ${failed.message}", failed)
        }

    /** The agent's own failure, [message] made terminal-safe; never a provider error, so it is never retried. */
    public fun failure(
        message: String,
        cause: Throwable? = null,
    ): CoreException = CoreException(CoreError.ExternalAgent(name, sanitize(message)), cause)
}

/**
 * What the ACP client decides with on an external agent's behalf: the rules the session's own engine compiled from,
 * its mode and approval policy, and the sandbox the agent runs under. Only what the agent asks cox for meets it; the
 * agent's own tool calls run inside its sandboxed process.
 */
public class AcpHost(
    public val permission: Permission,
    public val mode: PermissionMode,
    public val approval: ApprovalPolicy,
    public val sandbox: SandboxMode,
    /** The session's directory, which the agent works in and a relative location reads against. */
    public val cwd: String,
    /** The simple commands of a command line, as `bash` splits it for the engine; `null` judges the line whole. */
    public val segments: (String) -> Segments?,
)

/** Builds the driver of an `acp` external agent. The client lives in `:acp`, which depends on this module. */
public fun interface AcpAgents {
    public fun driver(
        launch: AgentLaunch,
        host: AcpHost,
    ): ExternalAgent
}

/** What [externalDrivers] needs from the machine and the session around it. */
internal class AgentHost(
    /** The session's directory, which agents run in, and the user's home, which `~/` in a rule stands for. */
    val places: Places,
    /** This process's environment: `PATH` for a bare program, and the child allowlist. */
    val environment: Map<String, String>,
    val parts: AgentParts,
    val credentials: Credentials,
    val acp: AcpAgents?,
    /** The parse tree the shell classifier splits a command line with; `null` leaves every line opaque. */
    val parser: SyntaxParser?,
)

/**
 * One driver per granted `[[external_agents]]` entry whose CLI and key are both there, and one warning per entry left
 * out: a bare program on no `PATH` directory, a key that is not set, or an `acp` entry on a surface with no ACP
 * client. The key is looked up as a provider's is, the entry's `key_env` and then the keyring under its name.
 */
internal fun externalDrivers(
    agents: List<ExternalAgentCommand>,
    config: Config,
    host: AgentHost,
): Pair<List<ExternalAgent>, List<String>> {
    // No agents, no rules to compile: a rule that does not parse is the main turn's error, not an agent's.
    if (agents.isEmpty()) return emptyList<ExternalAgent>() to emptyList()
    return try {
        drivers(agents, acpHost(config, host), host)
    } catch (bad: PermissionConfigException) {
        emptyList<ExternalAgent>() to listOf("external agents left out: ${bad.error.describe()}")
    }
}

private fun acpHost(
    config: Config,
    host: AgentHost,
): AcpHost {
    val cwd = host.places.cwd
    return AcpHost(
        Permission.compile(config.permissions, host.places.userHome, cwd),
        config.permissions.mode,
        config.permissions.approval,
        config.sandbox.mode,
        cwd,
        ShellClassifier(host.parser)::segments,
    )
}

private fun drivers(
    agents: List<ExternalAgentCommand>,
    acp: AcpHost,
    host: AgentHost,
): Pair<List<ExternalAgent>, List<String>> {
    val drivers = ArrayList<ExternalAgent>()
    val leftOut = ArrayList<String>()
    for (agent in agents) {
        val left = "external agent ${agent.name} (${agent.origin}) left out"
        val missing = agent.missingCli(host.environment[PATH], host.parts.files)
        val key = host.credentials.find(agent.keyEnv, agent.name)
        val launch = key?.let { AgentLaunch(agent, it, host.places.cwd, host.environment, host.parts.spawner) }
        when {
            missing != null -> leftOut += "$left: `$missing` is not on PATH"
            launch == null -> leftOut += "$left: ${agent.keyEnv} is not set"
            agent.mode == AgentMode.StreamJson -> drivers += StreamJsonAgent(launch)
            host.acp == null -> leftOut += "$left: this surface has no ACP client"
            else -> drivers += host.acp.driver(launch, acp)
        }
    }
    return drivers to leftOut
}

private const val PATH = "PATH"

/**
 * `mode = "stream-json"`: the CLI runs once per turn with the prompt as its last argument, and each line it prints
 * goes through the core's [StreamJsonMapper]. Its `result` line ends the turn; the process is killed with everything
 * it started however the turn ends.
 */
internal class StreamJsonAgent(
    private val agent: AgentLaunch,
) : ExternalAgent {
    override val name: String get() = agent.name

    override suspend fun turn(
        turn: TurnId,
        prompt: String,
        emit: suspend (Event) -> Unit,
    ): Usage? {
        val process = agent.start(listOf(prompt))
        return coroutineScope {
            var finished = false
            // A read blocks in the kernel and does not see a cancel: closing the process is what ends it.
            val reader = launch { finished = pump(process, turn, emit) }
            try {
                reader.join()
            } finally {
                withContext(NonCancellable) { process.close() }
            }
            if (!finished) throw agent.failure("exited with no result: ${process.stderrTail().trim()}")
            // The documented stream-json lines carry no token counts, and they are never estimated.
            null
        }
    }

    // Whether the run reached its `result` line.
    private suspend fun pump(
        process: AgentProcess,
        turn: TurnId,
        emit: suspend (Event) -> Unit,
    ): Boolean {
        val lines = PipeLines(process)
        val mapper = StreamJsonMapper(turn, name)
        while (true) {
            val line = lines.next() ?: return false
            for (event in mapper.mapLine(line)) {
                emit(event)
                if (event is Event.TurnDone) return true
            }
        }
    }
}

/**
 * An external agent's program under the session's sandbox with network on, since every agent must reach its vendor's
 * API, and every file limit kept; wrapped as a stdio MCP server is. A host with no backend, and Landlock, which
 * confines in a hook an argv cannot carry, refuse it: plugin-shipped code never runs bare. Danger-full-access is the
 * user's own choice and runs it as it is.
 */
internal fun agentWrap(
    machine: Machine,
    config: Config,
): (String, List<String>) -> List<String> =
    { program, args ->
        val policy = config.sandbox.policy().copy(network = true)
        val sandbox = machine.shell?.let { Sandbox(machine.host, it.paths) }
        val roots = config.core.workspaceRoots
        val backend = sandbox?.active(policy)
        when {
            policy.mode == SandboxMode.DANGER_FULL_ACCESS -> listOf(program) + args
            sandbox == null || backend == null -> throw ExternalAgentException(NO_BACKEND)
            backend == Backend.LANDLOCK -> throw ExternalAgentException(LANDLOCK)
            else -> sandbox.programArgv(SandboxScope(policy, roots, roots), program, args)
        }
    }

private const val NO_BACKEND = "no sandbox backend on this host"
private const val LANDLOCK = "the landlock sandbox cannot wrap an agent's argv"

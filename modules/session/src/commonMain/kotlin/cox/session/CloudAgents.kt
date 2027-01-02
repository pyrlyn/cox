package cox.session

import cox.cloudagents.CloudClient
import cox.cloudagents.CloudException
import cox.cloudagents.CreateAgentRequest
import cox.cloudagents.Repo
import cox.cloudagents.RunStatus
import cox.cloudagents.StreamEvent
import cox.cloudagents.UsageResponse
import cox.core.CloudAgent
import cox.core.Outcome
import cox.core.Permission
import cox.core.PermissionConfigException
import cox.pluginapi.CloudAgentDecl
import cox.protocol.ApprovalPolicy
import cox.protocol.CallId
import cox.protocol.Config
import cox.protocol.CoreError
import cox.protocol.CoreException
import cox.protocol.Event
import cox.protocol.ExternalAgent
import cox.protocol.ItemId
import cox.protocol.ItemKind
import cox.protocol.PermissionMode
import cox.protocol.ProviderException
import cox.protocol.Risk
import cox.protocol.SandboxMode
import cox.protocol.SessionId
import cox.protocol.StopReason
import cox.protocol.StoreException
import cox.protocol.TaskId
import cox.protocol.TaskTurn
import cox.protocol.ToolCall
import cox.protocol.TurnId
import cox.protocol.Usage
import cox.provider.Credentials
import cox.provider.HttpTransport
import cox.sanitize.sanitize
import cox.store.CloudRun
import cox.store.CloudRunStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// The cloud agent drivers (archive P56): one per granted `[[cloud_agents]]` entry, an `ExternalAgent` that K8's
// dispatch runs the way a plugin's external agents run, but only as a background task. A turn sends the prompt and
// the repository's GitHub URL to the backend's hosted agent, records the run in `cloud_runs` so it outlives the
// session, and folds the run's stream into the task's answer.
//
// Guards: code leaving the machine is the permission engine's `CloudAgent(<owner>/<repo>)` decision, asked before any
// request. Only a GitHub `origin` is accepted, and the URL sent is rebuilt from the owner and the repository alone,
// so credentials, a port or a path in the configured remote never leave. The sandbox does not apply: nothing runs
// here. Every string from the backend passes the sanitizer.

/**
 * How a cloud driver and the repo map read the user's repository: `git` in [cwd] with [args], its output, or `null` on
 * failure.
 */
public fun interface GitRead {
    public suspend fun git(
        cwd: String,
        args: List<String>,
    ): String?
}

/** What [cloudDrivers] needs from the session being opened and the machine under it. */
internal class CloudSite(
    val session: SessionId,
    val places: Places,
    val runs: CloudRunStore,
    val git: GitRead,
    val http: HttpTransport,
    val credentials: Credentials,
)

/**
 * One driver per granted entry whose key resolves, and one warning per entry left out. The key is looked up as the
 * archive's client did, the entry's `key_env` and then the keyring under the backend's name.
 */
internal fun cloudDrivers(
    decls: List<CloudAgentDecl>,
    config: Config,
    site: CloudSite,
): Pair<List<ExternalAgent>, List<String>> {
    // No entries, no rules to compile: a rule that does not parse is the main turn's error, not an agent's.
    if (decls.isEmpty()) return emptyList<ExternalAgent>() to emptyList()
    return try {
        val permission = Permission.compile(config.permissions, site.places.userHome, site.places.cwd)
        each(decls, CloudJudge(permission, config.permissions.approval, config.sandbox.mode), site)
    } catch (bad: PermissionConfigException) {
        emptyList<ExternalAgent>() to listOf("cloud agents left out: ${bad.error.describe()}")
    }
}

private fun each(
    decls: List<CloudAgentDecl>,
    judge: CloudJudge,
    site: CloudSite,
): Pair<List<ExternalAgent>, List<String>> {
    val drivers = ArrayList<ExternalAgent>()
    val leftOut = ArrayList<String>()
    for (decl in decls) {
        val key = site.credentials.find(decl.keyEnv, decl.backend.wireName)
        val client = key?.let { client(site.http, it) }
        when {
            key == null -> leftOut += "cloud agent ${decl.name} left out: ${decl.keyEnv} is not set"
            client == null -> leftOut += "cloud agent ${decl.name} left out: ${decl.keyEnv} cannot be sent as a header"
            else -> drivers += CloudDriver(decl, client, judge, site)
        }
    }
    return drivers to leftOut
}

// `null` for a key that cannot be a header value; the client says so before any request.
private fun client(
    http: HttpTransport,
    key: String,
): CloudClient? =
    try {
        CloudClient(http, key)
    } catch (_: ProviderException) {
        null
    }

/** The session's rules, approval policy and sandbox mode, which decide whether code may leave the machine. */
internal class CloudJudge(
    val permission: Permission,
    val approval: ApprovalPolicy,
    val sandbox: SandboxMode,
)

/** The repository as GitHub names it, and the only URL cox sends for it. */
internal data class Remote(
    val repo: String,
    val url: String,
)

/**
 * `owner/repo` from a GitHub remote in any form git accepts (https, ssh, scp-like); `null` for any other host or
 * shape. Only the owner and the repository survive, so user info, a port, a query or a fragment cannot.
 */
internal fun parseGithub(raw: String): Remote? {
    val scheme = raw.substringBefore(SCHEME_END, missingDelimiterValue = "")
    val (authority, path) =
        when {
            raw.contains(SCHEME_END) && scheme.lowercase() !in REMOTE_SCHEMES -> null
            raw.contains(SCHEME_END) -> raw.substringAfter(SCHEME_END).split('/', limit = PARTS)
            else -> raw.split(':', limit = PARTS)
        }?.takeIf { it.size == PARTS } ?: return null
    // The last `@` ends any user info, which may itself hold an `@`.
    val host = authority.substringAfterLast('@').substringBefore(':')
    val repo =
        path
            .split('?', '#')
            .first()
            .trim('/')
            .removeSuffix(GIT_SUFFIX)
    return Remote(repo, "https://github.com/$repo").takeIf {
        host.equals(GITHUB, ignoreCase = true) && CloudAgent.isGithubRepo(repo)
    }
}

private const val SCHEME_END = "://"
private const val GITHUB = "github.com"
private const val GIT_SUFFIX = ".git"

// A remote splits into its authority and its path.
private const val PARTS = 2
private val REMOTE_SCHEMES = setOf("https", "http", "ssh", "git")

/**
 * Where the run starts: the current branch, or the commit when detached, and whether a remote-tracking ref of
 * `origin` already has `HEAD`. Read from the last fetch, so it makes no network call.
 */
internal class Head(
    val ref: String,
    private val commit: String,
    private val onRemote: Boolean,
) {
    /** Said wherever the run is read about, since the backend clones from GitHub and never sees unpushed commits. */
    fun warning(): String? =
        if (onRemote) {
            null
        } else {
            "Warning: local HEAD ${commit.take(SHORT_COMMIT)} is not on origin; the run starts from $ref as GitHub " +
                "has it, without unpushed commits."
        }

    companion object {
        private const val SHORT_COMMIT = 12

        suspend fun read(
            git: GitRead,
            cwd: String,
        ): Head? {
            val commit = git.git(cwd, listOf("rev-parse", "--verify", "HEAD"))?.trim() ?: return null
            val branch = git.git(cwd, listOf("symbolic-ref", "--short", "-q", "HEAD"))?.trim()
            val contains = listOf("for-each-ref", "--contains", "HEAD", "refs/remotes/origin")
            val onRemote = git.git(cwd, contains)?.isNotBlank() == true
            return Head(branch?.takeIf { it.isNotEmpty() } ?: commit, commit, onRemote)
        }
    }
}

/** A run refused before any request was made, which costs nothing, or one that failed after a request went out. */
private class Refused(
    message: String,
) : Exception(message)

private class Failed(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

private fun refuse(message: String): Nothing = throw Refused(message)

private suspend fun <T> cloud(call: suspend () -> T): T =
    try {
        call()
    } catch (failed: CloudException) {
        throw Failed(failed.error.describe(), failed)
    }

private suspend fun <T> runCatchingCloud(call: suspend () -> T): T? =
    try {
        call()
    } catch (_: CloudException) {
        null
    }

private suspend fun <T> stored(call: suspend () -> T): T? =
    try {
        call()
    } catch (_: StoreException) {
        null
    }

/** One granted `[[cloud_agents]]` entry: always a background task, never a turn of the main loop. */
internal class CloudDriver(
    private val decl: CloudAgentDecl,
    private val client: CloudClient,
    private val judge: CloudJudge,
    private val site: CloudSite,
) : ExternalAgent {
    private val backend = decl.backend.wireName

    override val name: String get() = decl.name

    override val backgroundOnly: Boolean get() = true

    /** The model the entry asked for, or `<backend>:auto` when the backend picked, since it reports none. */
    override val ledgerModel: String get() = decl.model ?: "$backend:auto"

    // Outside a task there is no row to record the run against, so this is refused before any request.
    override suspend fun turn(
        turn: TurnId,
        prompt: String,
        emit: suspend (Event) -> Unit,
    ): Usage? = taskTurn(TaskTurn(null, PermissionMode.DEFAULT), turn, prompt, emit)

    override suspend fun taskTurn(
        context: TaskTurn,
        turn: TurnId,
        prompt: String,
        emit: suspend (Event) -> Unit,
    ): Usage? =
        try {
            startAndFollow(admit(context), turn, prompt, emit)
        } catch (refused: Refused) {
            throw CoreException(CoreError.ExternalAgentRefused(name, sanitize(refused.message.orEmpty())), refused)
        } catch (failed: Failed) {
            throw CoreException(CoreError.ExternalAgent(name, sanitize(failed.message.orEmpty())), failed)
        }

    private data class Admitted(
        val task: TaskId,
        val remote: Remote,
        val head: Head,
    )

    // Every check made before a request; a refusal here costs nothing, so it leaves no ledger row.
    private suspend fun admit(context: TaskTurn): Admitted {
        val task = context.task ?: refuse("a cloud agent runs only as a background task")
        val origin = site.git.git(site.places.cwd, listOf("remote", "get-url", "origin"))
        val remote =
            parseGithub(origin?.trim() ?: refuse("the repository has no `origin` remote"))
                ?: refuse("a cloud agent needs a GitHub `origin` remote; other hosts are refused")
        val head = Head.read(site.git, site.places.cwd) ?: refuse("the repository has no commit to start from")
        approve(remote, head, context.mode)
        return Admitted(task, remote, head)
    }

    /**
     * The engine's verdict on sending this repository away. A background task has no route to the approval prompt
     * yet, so an ask is refused with the approval text and the rule that would allow it.
     */
    private fun approve(
        remote: Remote,
        head: Head,
        mode: PermissionMode,
    ) {
        val input =
            buildJsonObject {
                put("remote", remote.url)
                put("ref", head.ref)
            }
        val call = ToolCall(CallId.new(), CloudAgent.NAME, input, Risk.EXEC, remote.repo, null)
        when (val outcome = judge.permission.decide(call, mode, judge.approval, judge.sandbox, emptyList())) {
            is Outcome.Allow -> Unit
            is Outcome.Deny -> refuse(outcome.reason)
            is Outcome.Ask -> refuse(askRefused(call, remote, head))
        }
    }

    private fun askRefused(
        call: ToolCall,
        remote: Remote,
        head: Head,
    ): String =
        CloudAgent.approvalText(call) + head.warning()?.let { "\n$it" }.orEmpty() +
            "\nA background task cannot ask for approval yet; allow it with `CloudAgent(${remote.repo})` in your " +
            "own config's `permissions.allow`."

    private suspend fun startAndFollow(
        admitted: Admitted,
        turn: TurnId,
        prompt: String,
        emit: suspend (Event) -> Unit,
    ): Usage? {
        val (task, remote, head) = admitted
        val request = CreateAgentRequest.of(prompt, Repo(remote.url, head.ref), decl.model)
        val created = cloud { client.createAgent(request) }
        val (agent, run) = created.agent.id to created.run.id
        val row =
            CloudRun(
                backend,
                run,
                site.session,
                task,
                agent,
                remote.repo,
                decl.model,
                created.run.status.wire,
                created.run.status.isTerminal,
            )
        try {
            site.runs.insert(row)
        } catch (failed: StoreException) {
            // A billed run with no row would outlive every trace of it.
            runCatchingCloud { client.cancelRun(agent, run) }
            throw Failed("could not record run $run, so it was cancelled: ${failed.error}", failed)
        }
        // A stream that failed leaves the usage unclaimed for a resume.
        val answer = follow(agent, run)
        // The caller writes the ledger row from what the turn returns.
        val usage = settle(agent, run)
        val text = head.warning()?.let { "$it\n\n$answer" } ?: answer
        val item = ItemId.new()
        emit(Event.ItemStarted(item, ItemKind.AssistantMessage(sanitize(text))))
        emit(Event.ItemDone(item))
        emit(Event.TurnDone(turn, StopReason.EndTurn))
        return usage
    }

    /**
     * The run's assistant text; a cancelled turn cancels the run too. Ends at `done`, the `result` event, a terminal
     * status or the end of the stream.
     */
    private suspend fun follow(
        agent: String,
        run: String,
    ): String {
        val reading = Reading(run)
        try {
            cloud { client.streamRun(agent, run).takeWhile { reading.goesOn(it) }.collect() }
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) {
                runCatchingCloud { client.cancelRun(agent, run) }
                record(run, RunStatus.CANCELLED)
            }
            throw cancelled
        }
        return reading.answer()
    }

    /** What a run's stream said so far. */
    private inner class Reading(
        private val run: String,
    ) {
        private val text = StringBuilder()
        private var result: String? = null
        private var failed: String? = null

        // Whether the stream goes on after [event].
        suspend fun goesOn(event: StreamEvent): Boolean =
            when (event) {
                is StreamEvent.Assistant -> {
                    text.append(event.text)
                    true
                }

                is StreamEvent.Status -> {
                    record(run, event.status)
                    !event.status.isTerminal
                }

                is StreamEvent.Result -> {
                    record(run, event.result.status)
                    result = event.result.text
                    false
                }

                is StreamEvent.Failure -> {
                    failed = event.message
                    true
                }

                StreamEvent.Done -> {
                    false
                }

                else -> {
                    true
                }
            }

        // The streamed text, else the result's; a run that failed with neither is the agent's error.
        fun answer(): String {
            val answer = text.toString().ifBlank { result.orEmpty() }
            val error = failed
            return when {
                answer.isNotBlank() -> answer
                error != null -> throw Failed("run $run failed: $error")
                else -> "run $run ended with no text"
            }
        }
    }

    /**
     * The run's tokens, for the one caller that wins the usage claim. `null` while the row has not ended (a later
     * resume follows the run to its end), when the read fails (a later resume retries), and for every later caller.
     */
    private suspend fun settle(
        agent: String,
        run: String,
    ): Usage? {
        val row = stored { site.runs.get(backend, run) }
        val owed = row != null && row.terminal && !row.usageRecorded
        val report = if (owed) runCatchingCloud { client.usage(agent) } else null
        val won = report != null && stored { site.runs.markUsageRecorded(backend, run) } == true
        return report?.takeIf { won }?.let { runUsage(it, run) }
    }

    // A status write that fails leaves the row behind, not the run: the answer does not depend on it.
    private suspend fun record(
        run: String,
        status: RunStatus,
    ) {
        stored { site.runs.setStatus(backend, run, status.wire, status.isTerminal) }
    }
}

/**
 * One run's tokens out of the agent's usage: its own entry, or the agent's total, which is the same thing for the
 * one run cox starts per agent. Cursor reports no price, so the row costs `$0` here and is billed by Cursor.
 */
internal fun runUsage(
    report: UsageResponse,
    run: String,
): Usage {
    val tokens = report.runs.firstOrNull { it.id == run }?.usage ?: report.totalUsage
    return Usage(
        inputTokens = count(tokens.inputTokens),
        outputTokens = count(tokens.outputTokens),
        cacheReadTokens = count(tokens.cacheReadTokens),
        cacheWriteTokens = count(tokens.cacheWriteTokens),
        estimated = false,
        costUsd = 0.0,
        latencyMs = 0,
    )
}

// Saturates rather than wraps.
private fun count(tokens: Long): Int = tokens.coerceIn(0, Int.MAX_VALUE.toLong()).toInt()

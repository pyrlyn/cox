package cox.protocol

import kotlinx.serialization.Serializable

/**
 * What a request is for. Every job is pinned to one tier in config.
 *
 * On the wire a job is a single string: a bare tag (`"main"`, `"compact"`, ...) or `plugin:<id>` for the
 * plugin that made the call. [Plugin] carries a payload, so the ledger and the rollout read the same string
 * through one hand-written serializer instead of a tagged object.
 */
@Serializable(with = JobSerializer::class)
public sealed interface Job {
    /** The main coding turn. */
    public data object Main : Job

    /** A deep plan. */
    public data object Plan : Job

    /** Compaction summary. */
    public data object Compact : Job

    /** Session title generation. */
    public data object Title : Job

    /** Tool-result or transcript summarisation. */
    public data object Summarize : Job

    /** Commit message generation. */
    public data object Commit : Job

    /** Memory extraction. */
    public data object Memory : Job

    /** An explore subagent. */
    public data object Explore : Job

    /** A background shell or HTTP subagent. */
    public data object Shell : Job

    /** A custom subagent definition: its own tier or model decides the tier, not this job. */
    public data object Agent : Job

    /** A hook-driven model call. */
    public data object Hook : Job

    /**
     * A plugin's own model call: the router runs it at or below the plugin's granted tier, never the deepest,
     * and the ledger row's job tag is `plugin:<id>`. No job config entry names it.
     */
    public data class Plugin(
        public val id: String,
    ) : Job
}

private val JOB_TAGS: List<Pair<String, Job>> =
    listOf(
        "main" to Job.Main,
        "plan" to Job.Plan,
        "compact" to Job.Compact,
        "title" to Job.Title,
        "summarize" to Job.Summarize,
        "commit" to Job.Commit,
        "memory" to Job.Memory,
        "explore" to Job.Explore,
        "shell" to Job.Shell,
        "agent" to Job.Agent,
        "hook" to Job.Hook,
    )

internal object JobSerializer : PluginTagSerializer<Job>(
    serialName = "cox.protocol.Job",
    fixed = JOB_TAGS,
    plugin = { Job.Plugin(it) },
    pluginIdOf = { (it as? Job.Plugin)?.id },
)

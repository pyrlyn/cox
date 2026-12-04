package cox.cli

import cox.protocol.ProviderId
import cox.protocol.UsageRow
import cox.store.SessionInfo
import cox.store.TreeRow
import cox.store.tag
import kotlinx.io.IOException
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readString

/** What an untitled session is listed as. */
private const val UNTITLED = "untitled"

/** How the `.git` file of a linked worktree starts. */
private const val GITDIR = "gitdir:"

/** One listed session for people and `--json`. */
internal data class Row(
    val id: String,
    val title: String,
    val cwd: String,
    /** Coarse age: `now`, `12m`, `5h`, `3d`, or a date. */
    val age: String,
    val turns: Long,
    val costUsd: Double,
    /** `0` for a root; a fork or handoff sits one deeper than its parent. `--grep` results are flat. */
    val depth: Int,
    /** `cwd` is a linked git worktree (`cox --worktree`), shown with `⧉` before the directory. */
    val worktree: Boolean,
)

/** What one `(provider, model, effort)` combination cost and consumed. */
internal data class ModelTotal(
    val provider: String,
    val model: String,
    /** The effort tag, or `-` for a call recorded before effort was stored. */
    val effort: String,
    val calls: Long,
    val inputTokens: Long,
    val outputTokens: Long,
    val cacheReadTokens: Long,
    val cacheWriteTokens: Long,
    val costUsd: Double,
)

/** One session's stored record: the `sessions` row plus what the ledger says about the calls it paid for. */
internal data class Detail(
    val id: String,
    val title: String,
    val cwd: String,
    /** RFC 3339 timestamp of `session_create`. */
    val startedAt: String,
    /** RFC 3339 timestamp of the last finished turn: a session cox is still running has no other end. */
    val endedAt: String,
    /** Whole seconds between the two, or `null` if either does not parse. */
    val durationSecs: Long?,
    val turns: Long,
    val costUsd: Double,
    val byModel: List<ModelTotal>,
)

/** Joins a session row with its ledger rows; pure, so tests pin the shape. */
internal fun detailOf(
    info: SessionInfo,
    usage: List<UsageRow>,
): Detail {
    val groups =
        usage
            .groupBy { Triple(tag(ProviderId.serializer(), it.provider), it.model.value, effortTag(it.effort)) }
            .entries
            .sortedWith(compareBy({ it.key.first }, { it.key.second }, { it.key.third }))
            .map { (key, calls) ->
                ModelTotal(
                    provider = key.first,
                    model = key.second,
                    effort = key.third,
                    calls = calls.size.toLong(),
                    inputTokens = calls.sumOf { it.usage.inputTokens.toLong() },
                    outputTokens = calls.sumOf { it.usage.outputTokens.toLong() },
                    cacheReadTokens = calls.sumOf { it.usage.cacheReadTokens.toLong() },
                    cacheWriteTokens = calls.sumOf { it.usage.cacheWriteTokens.toLong() },
                    costUsd = calls.sumOf { it.usage.costUsd },
                )
            }
    val end = unixOfRfc3339(info.updatedAt)
    val start = unixOfRfc3339(info.createdAt)
    return Detail(
        id = info.id,
        title = info.title ?: UNTITLED,
        cwd = info.cwd,
        startedAt = info.createdAt,
        endedAt = info.updatedAt,
        durationSecs = if (end != null && start != null) (end - start).coerceAtLeast(0) else null,
        turns = info.turns,
        costUsd = info.costUsd,
        byModel = groups,
    )
}

/** Shapes listing rows from sessions and their depths, with [nowSecs] given so tests pin time. */
internal fun listRows(
    infos: List<TreeRow>,
    nowSecs: Long,
): List<Row> =
    infos.map { (info, depth) ->
        Row(
            id = info.id,
            title = info.title ?: UNTITLED,
            cwd = info.cwd,
            age = ageOf(info.updatedAt, nowSecs),
            turns = info.turns,
            costUsd = info.costUsd,
            depth = depth,
            worktree = isLinkedWorktree(Path(info.cwd)),
        )
    }

/**
 * [dir] is a linked worktree: its `.git` is a file pointing into the main repository's `worktrees/` (a submodule's
 * `.git` file points into `modules/` instead). A directory that is gone reads as not one.
 */
internal fun isLinkedWorktree(dir: Path): Boolean {
    val git = Path(dir, ".git")
    val text =
        try {
            if (SystemFileSystem.metadataOrNull(git)?.isRegularFile == true) {
                SystemFileSystem.source(git).buffered().use { it.readString() }
            } else {
                null
            }
        } catch (_: IOException) {
            null
        }
    return text
        ?.takeIf { it.startsWith(GITDIR) }
        ?.removePrefix(GITDIR)
        ?.replace('\\', '/')
        ?.contains("/worktrees/") == true
}

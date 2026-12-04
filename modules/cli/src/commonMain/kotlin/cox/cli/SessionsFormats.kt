package cox.cli

import cox.protocol.jsonNumber
import cox.store.RolloutHit
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal const val CWD_CELL = 24
private const val SECONDS_PER_MINUTE = 60L
private const val SECONDS_PER_HOUR = 3600L
private const val TWO_DIGITS = 2
private const val WORKTREE_MARK = "⧉ "

/** `H`h`MM`m`SS`s, the duration as the archive printed it. */
internal fun duration(secs: Long): String {
    fun two(n: Long) = n.toString().padStart(TWO_DIGITS, '0')
    val minutes = secs % SECONDS_PER_HOUR / SECONDS_PER_MINUTE
    return "${secs / SECONDS_PER_HOUR}h${two(minutes)}m${two(secs % SECONDS_PER_MINUTE)}s"
}

/** How a session [depth] levels below a root is indented: none for a root, `└ ` under its parent, then two more. */
internal fun treePrefix(depth: Int): String = if (depth <= 0) "" else "  ".repeat(depth - 1) + "└ "

/** The listing's CWD column: `⧉ ` marks a worktree session. */
internal fun cwdCell(row: Row): String =
    if (row.worktree) {
        WORKTREE_MARK +
            truncate(
                row.cwd,
                CWD_CELL - WORKTREE_MARK.length,
            )
    } else {
        truncate(row.cwd, CWD_CELL)
    }

/** [text] cut to [width] with an ellipsis; the width is measured in bytes, as the archive measured it. */
internal fun truncate(
    text: String,
    width: Int,
): String = if (text.encodeToByteArray().size <= width) text else text.take((width - 1).coerceAtLeast(0)) + "…"

internal fun detailJson(d: Detail): JsonElement =
    buildJsonObject {
        put("id", d.id)
        put("title", d.title)
        put("cwd", d.cwd)
        put("started_at", d.startedAt)
        put("ended_at", d.endedAt)
        put("duration_secs", d.durationSecs)
        put("turns", d.turns)
        put("cost_usd", jsonNumber(d.costUsd))
        put(
            "by_model",
            JsonArray(
                d.byModel.map {
                    buildJsonObject {
                        put("provider", it.provider)
                        put("model", it.model)
                        put("effort", it.effort)
                        put("calls", it.calls)
                        put("input_tokens", it.inputTokens)
                        put("output_tokens", it.outputTokens)
                        put("cache_read_tokens", it.cacheReadTokens)
                        put("cache_write_tokens", it.cacheWriteTokens)
                        put("cost_usd", jsonNumber(it.costUsd))
                    }
                },
            ),
        )
    }

internal fun listJson(
    rows: List<Row>,
    hits: List<RolloutHit>,
): JsonElement =
    buildJsonObject {
        put(
            "sessions",
            buildJsonArray {
                for (r in rows) {
                    add(
                        buildJsonObject {
                            put("id", r.id)
                            put("title", r.title)
                            put("cwd", r.cwd)
                            put("age", r.age)
                            put("turns", r.turns)
                            put("cost_usd", jsonNumber(r.costUsd))
                            put("depth", r.depth)
                            put("worktree", r.worktree)
                        },
                    )
                }
            },
        )
        put(
            "hits",
            buildJsonArray {
                for (h in hits) {
                    add(
                        buildJsonObject {
                            put("session_id", h.session)
                            put("turn", h.turn)
                            put("snippet", h.snippet)
                        },
                    )
                }
            },
        )
    }

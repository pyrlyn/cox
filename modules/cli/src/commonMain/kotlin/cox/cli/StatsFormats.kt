package cox.cli

import cox.protocol.Effort
import cox.protocol.Job
import cox.protocol.Tier
import cox.protocol.UsageRow
import cox.protocol.formatDecimal
import cox.protocol.jsonNumber
import cox.store.ProjectTotals
import cox.store.TierJobRow
import cox.store.ToolBytes
import cox.store.tag
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// The CSV and JSON shapes of the stats views, the archive's column and field names.

/** The four decimals every cost is shown with. */
internal const val COST_DIGITS = 4
internal const val RATIO_DIGITS = 2

/** The effort tag, or `-` for a call recorded before effort was: never a guessed default. */
internal fun effortTag(effort: Effort?): String = effort?.let { tag(Effort.serializer(), it) } ?: "-"

internal fun cost(value: Double) = formatDecimal(value, COST_DIGITS)

internal fun sessionCsv(rows: List<UsageRow>): List<String> =
    listOf("turn,job,tier,model,effort,input,output,cache_read,cache_write,cost_usd,latency_ms") +
        rows.map { r ->
            val u = r.usage
            listOf(
                r.turn,
                tag(Job.serializer(), r.job),
                tag(Tier.serializer(), r.tier),
                r.model.value,
                effortTag(r.effort),
                u.inputTokens,
                u.outputTokens,
                u.cacheReadTokens,
                u.cacheWriteTokens,
                cost(u.costUsd),
                u.latencyMs,
            ).joinToString(",")
        }

internal fun periodsCsv(rows: List<TierJobRow>): List<String> =
    listOf("period,tier,job,calls,input,output,cache_read,cache_write,context,cost_usd") +
        rows.map { r ->
            listOf(
                r.period,
                r.tier,
                r.job,
                r.calls,
                r.inputTokens,
                r.outputTokens,
                r.cacheReadTokens,
                r.cacheWriteTokens,
                r.contextTokens,
                cost(r.costUsd),
            ).joinToString(",")
        }

internal fun cacheCsv(r: UsageRow): String =
    listOf(
        r.turn,
        formatDecimal(r.usage.cacheRatio(), RATIO_DIGITS),
        r.usage.inputTokens,
        r.usage.cacheReadTokens,
        r.usage.cacheWriteTokens,
    ).joinToString(",")

internal fun summaryJson(s: SessionSummary): JsonElement =
    buildJsonObject {
        put("session", s.session)
        put("turns", s.turns)
        put("context_token_turns", s.contextTokenTurns)
        put("cost_usd", jsonNumber(s.costUsd))
        put(
            "by_tier_job",
            buildJsonArray {
                for (t in s.byTierJob) {
                    add(
                        buildJsonObject {
                            put("tier", t.tier)
                            put("job", t.job)
                            put("calls", t.calls)
                            put("input_tokens", t.inputTokens)
                            put("output_tokens", t.outputTokens)
                            put("cache_read_tokens", t.cacheReadTokens)
                            put("cache_write_tokens", t.cacheWriteTokens)
                            put("context_tokens", t.contextTokens)
                            put("cost_usd", jsonNumber(t.costUsd))
                        },
                    )
                }
            },
        )
    }

internal fun toolsJson(tools: List<ToolBytes>): JsonElement =
    JsonArray(
        tools.map {
            buildJsonObject {
                put("tool", it.tool)
                put("bytes", it.bytes)
                put("calls", it.calls)
            }
        },
    )

internal fun periodJson(r: TierJobRow): JsonElement =
    buildJsonObject {
        put("period", r.period)
        put("tier", r.tier)
        put("job", r.job)
        put("calls", r.calls)
        put("input_tokens", r.inputTokens)
        put("output_tokens", r.outputTokens)
        put("cache_read_tokens", r.cacheReadTokens)
        put("cache_write_tokens", r.cacheWriteTokens)
        put("context_tokens", r.contextTokens)
        put("cost_usd", jsonNumber(r.costUsd))
    }

internal fun projectJson(
    slug: String,
    t: ProjectTotals,
): JsonElement =
    buildJsonObject {
        put("project", slug)
        put("sessions", t.sessions)
        put("turns", t.turns)
        put("cost_usd", jsonNumber(t.costUsd))
        put("tokens", t.tokens)
    }

internal fun cacheJson(r: UsageRow): JsonElement =
    buildJsonObject {
        put("turn", r.turn)
        put("cache_ratio", r.usage.cacheRatio())
        put("input_tokens", r.usage.inputTokens)
        put("cache_read_tokens", r.usage.cacheReadTokens)
        put("cache_write_tokens", r.usage.cacheWriteTokens)
    }

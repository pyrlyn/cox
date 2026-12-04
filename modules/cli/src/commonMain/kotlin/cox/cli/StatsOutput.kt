package cox.cli

import cox.cli.Column.BYTES
import cox.cli.Column.CALLS
import cox.cli.Column.COST
import cox.cli.Column.EFFORT
import cox.cli.Column.GROUP_CALLS
import cox.cli.Column.JOB
import cox.cli.Column.LATENCY
import cox.cli.Column.MODEL
import cox.cli.Column.PERIOD
import cox.cli.Column.PROJECT
import cox.cli.Column.RATIO
import cox.cli.Column.SESSIONS
import cox.cli.Column.TIER
import cox.cli.Column.TOKENS
import cox.cli.Column.TOOL
import cox.cli.Column.TOOL_CALLS
import cox.cli.Column.TURN
import cox.protocol.Effort
import cox.protocol.Job
import cox.protocol.Tier
import cox.protocol.UsageRow
import cox.protocol.formatDecimal
import cox.store.ProjectTotals
import cox.store.TierJobRow
import cox.store.ToolBytes
import cox.store.tag
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private const val PERCENT = 100.0

private const val SESSION_RULE = 113
private const val PERIOD_RULE = 80
private const val PROJECT_RULE = 70
private const val CACHE_RULE = 55

/** The tables' column widths, the archive's, so the output lines up as it did. */
private enum class Column(
    val chars: Int,
) {
    TURN(5),
    MODEL(20),
    EFFORT(7),
    TOKENS(12),
    COST(12),
    LATENCY(10),
    PERIOD(10),
    TIER(8),
    JOB(10),
    CALLS(7),
    GROUP_CALLS(5),
    PROJECT(24),
    SESSIONS(8),
    RATIO(8),
    TOOL(24),
    BYTES(8),
    TOOL_CALLS(4),
}

/** Each cell padded to its column and joined by a space, as the archive's tables were. */
private fun cells(vararg cells: Pair<Any, Column>): String =
    cells.joinToString(" ") { (value, column) -> "$value".padEnd(column.chars) }

/** Indented by two spaces, as the archive's JSON output was. */
@OptIn(ExperimentalSerializationApi::class)
internal val PrettyJson =
    Json {
        prettyPrint = true
        prettyPrintIndent = "  "
    }

internal fun dollars(value: Double) = "$" + cost(value)

/** Writes each stats view as a table, or as JSON or CSV when the flags ask. */
internal class StatsOutput(
    private val console: Console,
    private val args: StatsArgs,
) {
    fun line(text: String) = console.out(text)

    private fun json(value: JsonElement) = console.out(PrettyJson.encodeToString(JsonElement.serializer(), value))

    // CSV ends with a newline after its last row, which out() adds.
    private fun csv(lines: List<String>) = console.out(lines.joinToString("\n"))

    fun periods(
        rows: List<TierJobRow>,
        tools: List<ToolBytes>,
    ) {
        when {
            rows.isEmpty() -> line("No usage records found")
            args.json -> json(JsonArray(rows.map(::periodJson)))
            args.csv -> csv(periodsCsv(rows))
            else -> periodsTable(rows, tools)
        }
    }

    private fun periodsTable(
        rows: List<TierJobRow>,
        tools: List<ToolBytes>,
    ) {
        line(
            cells(
                "Period" to PERIOD,
                "Tier" to TIER,
                "Job" to JOB,
                "Calls" to CALLS,
                "Input" to TOKENS,
                "Cache R" to TOKENS,
            ) + " Cost",
        )
        line("-".repeat(PERIOD_RULE))
        for (r in rows) {
            line(
                cells(
                    r.period to PERIOD,
                    r.tier to TIER,
                    r.job to JOB,
                    r.calls to CALLS,
                    r.inputTokens to TOKENS,
                    r.cacheReadTokens to TOKENS,
                    dollars(r.costUsd) to COST,
                ),
            )
        }
        line("-".repeat(PERIOD_RULE))
        line("TOTAL ${dollars(rows.sumOf { it.costUsd })} · context-token-turns: ${rows.sumOf { it.contextTokens }}")
        topTools(tools)
    }

    fun session(
        summary: SessionSummary,
        rows: List<UsageRow>,
        tools: List<ToolBytes>,
    ) {
        when {
            args.json -> {
                json(
                    buildJsonObject {
                        put("session", summaryJson(summary))
                        put("top_tools", toolsJson(tools))
                    },
                )
            }

            args.csv -> {
                csv(sessionCsv(rows))
            }

            else -> {
                sessionTable(summary, rows, tools)
            }
        }
    }

    private fun sessionTable(
        summary: SessionSummary,
        rows: List<UsageRow>,
        tools: List<ToolBytes>,
    ) {
        line(
            cells(
                "Turn" to TURN,
                "Model" to MODEL,
                "Effort" to EFFORT,
                "Input" to TOKENS,
                "Output" to TOKENS,
                "Cache R" to TOKENS,
                "Cache W" to TOKENS,
                "Cost" to COST,
                "Latency" to LATENCY,
            ),
        )
        line("-".repeat(SESSION_RULE))
        for (r in rows) {
            val u = r.usage
            line(
                cells(
                    r.turn to TURN,
                    r.model.value to MODEL,
                    effortTag(r.effort) to EFFORT,
                    u.inputTokens to TOKENS,
                    u.outputTokens to TOKENS,
                    u.cacheReadTokens to TOKENS,
                    u.cacheWriteTokens to TOKENS,
                    dollars(u.costUsd) to COST,
                    u.latencyMs to LATENCY,
                ) + "ms",
            )
        }
        line("-".repeat(SESSION_RULE))
        val t = summary.byTierJob
        line(
            cells(
                "TOTAL" to TURN,
                "" to MODEL,
                "" to EFFORT,
                t.sumOf { it.inputTokens } to TOKENS,
                t.sumOf { it.outputTokens } to TOKENS,
                t.sumOf { it.cacheReadTokens } to TOKENS,
                t.sumOf { it.cacheWriteTokens } to TOKENS,
                dollars(summary.costUsd) to COST,
            ),
        )
        line("context-token-turns: ${summary.contextTokenTurns}")
        line("by tier/job:")
        for (g in t) {
            line(
                "  " + cells(g.tier to TIER, g.job to JOB, g.calls to GROUP_CALLS) + " calls " +
                    cells(dollars(g.costUsd) to COST),
            )
        }
        topTools(tools)
    }

    fun projects(totals: List<Pair<String, ProjectTotals>>) {
        when {
            args.json -> {
                json(JsonArray(totals.map { (slug, t) -> projectJson(slug, t) }))
            }

            args.csv -> {
                csv(
                    listOf("project,sessions,turns,cost_usd,tokens") +
                        totals.map { (s, t) -> "$s,${t.sessions},${t.turns},${cost(t.costUsd)},${t.tokens}" },
                )
            }

            else -> {
                line(cells("Project" to PROJECT, "Sessions" to SESSIONS, "Turns" to CALLS, "Cost" to COST) + " Tokens")
                line("-".repeat(PROJECT_RULE))
                for ((slug, t) in totals) {
                    line(
                        cells(slug to PROJECT, t.sessions to SESSIONS, t.turns to CALLS, dollars(t.costUsd) to COST) +
                            " ${t.tokens}",
                    )
                }
            }
        }
    }

    /** `--cache`: each call's cache share, then the misses the core named in the rollout. */
    fun cache(
        rows: List<UsageRow>,
        misses: Result<List<String>>,
    ) {
        when {
            args.json -> {
                json(JsonArray(rows.map(::cacheJson)))
            }

            args.csv -> {
                csv(listOf("turn,cache_ratio,input,read,write") + rows.map { cacheCsv(it) })
            }

            else -> {
                line(cells("Turn" to TURN, "Cache" to RATIO, "Input" to TOKENS, "Read" to TOKENS) + " Write")
                line("-".repeat(CACHE_RULE))
                for (r in rows) {
                    val u = r.usage
                    val percent = "${formatDecimal(u.cacheRatio() * PERCENT, 0)}%"
                    line(
                        cells(r.turn to TURN, percent to RATIO, u.inputTokens to TOKENS, u.cacheReadTokens to TOKENS) +
                            " ${u.cacheWriteTokens}",
                    )
                }
                misses.fold(
                    { found -> if (found.isEmpty()) line("no cache misses recorded") else found.forEach(::line) },
                    { line("rollout unavailable: ${it.message}") },
                )
            }
        }
    }

    private fun topTools(tools: List<ToolBytes>) {
        if (tools.isEmpty()) return
        line("top tools by archived bytes:")
        for (t in tools) {
            val bytes = "${t.bytes}".padStart(BYTES.chars)
            line("  ${t.tool.padEnd(TOOL.chars)} $bytes bytes ${"${t.calls}".padStart(TOOL_CALLS.chars)} calls")
        }
    }
}

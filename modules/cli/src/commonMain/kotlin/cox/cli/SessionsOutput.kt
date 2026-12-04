package cox.cli

import cox.store.RolloutHit
import cox.tui.treePrefix
import kotlinx.serialization.json.JsonElement

private const val DETAIL_RULE = 110
private const val LIST_RULE = 104

/** The tables' column widths, the archive's, so the output lines up as it did. */
private enum class SessionColumn(
    val chars: Int,
) {
    ID(30),
    TITLE(20),
    CWD(CWD_CELL),
    AGE(6),
    TURNS(5),
    KEY(12),
    PROVIDER(12),
    MODEL(24),
    EFFORT(7),
    CALLS(6),
    TOKENS(10),
}

private fun cells(vararg cells: Pair<Any, SessionColumn>): String =
    cells.joinToString(" ") { (value, column) -> "$value".padEnd(column.chars) }

/** Writes `cox sessions` as tables, or as JSON when `--json` asks. */
internal class SessionsOutput(
    private val console: Console,
    private val json: Boolean,
) {
    fun line(text: String) = console.out(text)

    private fun json(value: JsonElement) = console.out(PrettyJson.encodeToString(JsonElement.serializer(), value))

    fun detail(detail: Detail) {
        if (json) return json(detailJson(detail))
        for ((key, value) in fields(detail)) line("${key.padEnd(SessionColumn.KEY.chars)} $value")
        if (detail.byModel.isEmpty()) {
            line("")
            line("No usage recorded for this session")
        } else {
            models(detail.byModel)
        }
    }

    private fun models(totals: List<ModelTotal>) {
        line("")
        line(
            cells(
                "PROVIDER" to SessionColumn.PROVIDER,
                "MODEL" to SessionColumn.MODEL,
                "EFFORT" to SessionColumn.EFFORT,
                "CALLS" to SessionColumn.CALLS,
                "INPUT" to SessionColumn.TOKENS,
                "OUTPUT" to SessionColumn.TOKENS,
                "CACHE R" to SessionColumn.TOKENS,
                "CACHE W" to SessionColumn.TOKENS,
            ) + " COST",
        )
        line("-".repeat(DETAIL_RULE))
        for (t in totals) {
            line(
                cells(
                    truncate(t.provider, SessionColumn.PROVIDER.chars) to SessionColumn.PROVIDER,
                    truncate(t.model, SessionColumn.MODEL.chars) to SessionColumn.MODEL,
                    t.effort to SessionColumn.EFFORT,
                    t.calls to SessionColumn.CALLS,
                    t.inputTokens to SessionColumn.TOKENS,
                    t.outputTokens to SessionColumn.TOKENS,
                    t.cacheReadTokens to SessionColumn.TOKENS,
                    t.cacheWriteTokens to SessionColumn.TOKENS,
                ) + " " + dollars(t.costUsd),
            )
        }
    }

    fun sessions(
        rows: List<Row>,
        hits: List<RolloutHit>?,
    ) {
        if (json) return json(listJson(rows, hits.orEmpty()))
        line(
            cells(
                "ID" to SessionColumn.ID,
                "TITLE" to SessionColumn.TITLE,
                "CWD" to SessionColumn.CWD,
                "AGE" to SessionColumn.AGE,
                "TURNS" to SessionColumn.TURNS,
            ) + " COST",
        )
        line("-".repeat(LIST_RULE))
        for (row in rows) {
            line(
                cells(
                    (treePrefix(row.depth) + row.id) to SessionColumn.ID,
                    truncate(row.title, SessionColumn.TITLE.chars) to SessionColumn.TITLE,
                    cwdCell(row) to SessionColumn.CWD,
                    row.age to SessionColumn.AGE,
                    row.turns to SessionColumn.TURNS,
                ) + " " + dollars(row.costUsd),
            )
        }
        hits?.forEach { line("  turn ${it.turn}: ${it.snippet}") }
    }
}

private fun fields(detail: Detail): List<Pair<String, String>> =
    listOfNotNull(
        "id" to detail.id,
        "title" to detail.title,
        "cwd" to detail.cwd,
        "started" to detail.startedAt,
        "ended" to detail.endedAt,
        detail.durationSecs?.let { "duration" to duration(it) },
        "turns" to "${detail.turns}",
        "cost" to dollars(detail.costUsd),
    )

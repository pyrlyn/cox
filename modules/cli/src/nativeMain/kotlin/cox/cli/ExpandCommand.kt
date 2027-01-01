package cox.cli

import cli.CommandBuilder
import cli.Matches
import kotlinx.io.files.Path

internal const val EXPAND = "expand"

/** `cox expand <ID>`, which a shortened tool result names. */
internal fun CommandBuilder.expandCommand() {
    subcommand(EXPAND) {
        doc("Print archived tool output by id.")
        positional("id") {
            valueName = "ID"
            required = true
            doc("Archive id printed alongside a truncated tool result.")
        }
        option("lines") {
            valueName = "LINES"
            doc("Optional 1-based inclusive line range (`START-END`).")
        }
    }
}

internal suspend fun expand(
    matches: Matches,
    home: Path,
    console: Console,
): Int {
    val id = checkNotNull(matches.value("id")) { "the parser requires an archive id" }
    return runExpand(id, matches.value("lines"), console) { home }
}

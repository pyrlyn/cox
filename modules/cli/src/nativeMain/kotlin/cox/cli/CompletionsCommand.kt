package cox.cli

import cli.CommandBuilder
import cli.CompletionShell
import cli.Matches
import cli.PossibleValue
import cli.ValueKind
import cli.completions

internal const val COMPLETIONS = "completions"

/** `cox completions <shell>` (#88): clap_complete's scripts through the kit, for the shells it writes. */
internal fun CommandBuilder.completionsCommand() {
    subcommand(COMPLETIONS) {
        doc("Print a shell completion script without starting a session.")
        positional("shell") {
            required = true
            value = ValueKind.OneOf(CompletionShell.entries.map { PossibleValue(it.id) })
            doc("The shell to complete for.")
        }
    }
}

/** Prints the script; nothing is loaded or created, so it works before cox has a home or a config. */
internal fun printCompletions(
    matches: Matches,
    console: Console,
): Int {
    val shell = CompletionShell.entries.single { it.id == matches.value("shell") }
    console.out(completions(coxCommand(), shell, BIN).removeSuffix("\n"))
    return EXIT_OK
}

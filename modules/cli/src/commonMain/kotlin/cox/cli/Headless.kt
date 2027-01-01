package cox.cli

import cox.protocol.ApprovalPolicy
import cox.protocol.Submission
import cox.protocol.Tier
import cox.sanitize.sanitize
import cox.sanitize.scrub
import cox.session.Opened
import kotlin.time.Duration.Companion.seconds

/**
 * Runs [asked] on [opened], closes the session, and prints the result on standard output in the format asked for.
 * Whatever kept the run from a clean end is on standard error in every format, so a caller that reads only the
 * result stream still gets nothing but the contract. Returns the exit code.
 */
internal suspend fun headless(
    opened: Opened,
    asked: Asked,
    console: Console,
    stdin: suspend () -> String?,
): Int {
    // A server that did not start or could not be sandboxed: the run goes on without it.
    opened.warnings.forEach { warn(it, console) }
    val outcome =
        try {
            turns(opened, asked, console, stdin)
        } finally {
            opened.close()
        }
    when (asked.format) {
        OutputFormat.TEXT -> console.out(outcome.result)
        OutputFormat.JSON -> console.out(outcome.summary().toString())
        OutputFormat.STREAM_JSON -> console.out(outcome.resultLine().toString())
    }
    explain(outcome, console)
    return outcome.exitCode()
}

private suspend fun turns(
    opened: Opened,
    asked: Asked,
    console: Console,
    stdin: suspend () -> String?,
): Outcome {
    val session = opened.session
    if (asked.deep) session.submit(Submission.SwitchModel(Tier.THINK))
    // With any policy but `never` a driver answers asks on stdin, within `hooks.timeout_s`.
    val timeout =
        if (opened.config.permissions.approval == ApprovalPolicy.NEVER) null else opened.config.hooks.timeoutS.seconds
    val approver = Approver(timeout, stdin)
    val output = Output(asked.format, console)

    fun turn(prompt: String) = Submission.UserTurn(prompt, emptyList(), asked.confirmThink)
    val outcome = drive(session, turn(asked.prompt), approver, output)
    asked.schema?.hold(outcome) { retry -> drive(session, turn(retry), approver, output, outcome) }
    return outcome
}

/** Why the run ended as it did: one `Error:` line for a failed run, and every error it got past as a warning. */
internal fun explain(
    outcome: Outcome,
    console: Console,
) {
    val why = outcome.failure()
    outcome.errors.filter { it != why }.forEach { warn(it, console) }
    why?.let { console.err("Error: ${printable(it)}") }
    outcome.schemaErrors.forEach { console.err("- ${printable(it)}") }
}

private fun warn(
    text: String,
    console: Console,
) = console.err("cox: warning: ${printable(text)}")

// A provider's or a server's own words reach the terminal here.
private fun printable(text: String): String = sanitize(scrub(text))

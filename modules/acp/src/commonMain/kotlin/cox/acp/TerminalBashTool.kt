package cox.acp

import cox.jsonrpc.text
import cox.protocol.Concurrency
import cox.protocol.Risk
import cox.protocol.Tool
import cox.protocol.ToolCx
import cox.protocol.ToolOutput
import cox.protocol.ToolSpec
import cox.protocol.denied
import cox.protocol.field
import cox.protocol.stringOrNull
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlin.time.Duration.Companion.seconds

/**
 * `bash` through `terminal/create`, `terminal/wait_for_exit`, `terminal/output` and `terminal/release`. Foreground
 * only: a detached terminal has nowhere to report back to, so `background: true` is a clear error rather than a
 * silent drop.
 */
internal class TerminalBashTool(
    private val link: ClientLink,
) : Tool {
    override val spec: ToolSpec =
        ToolSpec(
            name = "bash",
            description = "Runs a shell command on the client's terminal.",
            inputSchema =
                objectSchema(
                    listOf("command" to "string", "timeout_s" to "number", "background" to "boolean"),
                    listOf("command"),
                ),
            deferred = false,
            risk = Risk.EXEC,
            concurrency = Concurrency.EXCLUSIVE,
        )

    override fun subject(input: JsonElement): String = input.stringOrNull("command").orEmpty()

    override suspend fun call(
        input: JsonElement,
        cx: ToolCx,
    ): ToolOutput {
        val command = subject(input)
        if (command.isBlank()) throw denied("bash needs a command")
        if (input.flagField("background")) {
            throw denied("background bash is not supported over ACP; run it in the foreground")
        }
        val timeout = timeoutS(input)
        val created =
            attempt {
                link.request(Methods.TERMINAL_CREATE) {
                    put("command", "sh")
                    putJsonArray("args") {
                        add(JsonPrimitive("-c"))
                        add(JsonPrimitive(command))
                    }
                    put("cwd", link.cwd)
                }
            }
        val terminal =
            created.getOrNull()?.let { (it as? JsonObject)?.text("terminalId") }
                ?: return failed("terminal/create", created.exceptionOrNull() ?: denied("no terminal id"))
        return try {
            finish(terminal, command, timeout)
        } finally {
            attempt { link.request(Methods.TERMINAL_RELEASE) { put(TERMINAL_ID, terminal) } }
        }
    }

    /** Waits for [terminal] to exit, then reads its output; the terminal is released by the caller. */
    private suspend fun finish(
        terminal: String,
        command: String,
        timeoutS: Long,
    ): ToolOutput {
        val exited =
            withTimeoutOrNull(timeoutS.seconds) {
                attempt { link.request(Methods.TERMINAL_WAIT) { put(TERMINAL_ID, terminal) } }
            } ?: return ToolOutput("command timed out after ${timeoutS}s: $command", isError = true)
        val error = exited.exceptionOrNull()
        return if (error != null) failed("terminal/wait_for_exit", error) else output(terminal, exited.getOrNull())
    }

    /** The terminal's output with the exit code [status] reports after it; a code other than 0 is a failure. */
    private suspend fun output(
        terminal: String,
        status: JsonElement?,
    ): ToolOutput {
        val output =
            attempt { link.request(Methods.TERMINAL_OUTPUT) { put(TERMINAL_ID, terminal) } }
                .getOrNull()
                ?.let { (it as? JsonObject)?.text("output") }
                .orEmpty()
        val code = ((status as? JsonObject)?.get("exitCode") as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull
        return ToolOutput("$output\n[exit ${code ?: "?"}]", isError = code != 0L)
    }

    private companion object {
        const val TERMINAL_ID = "terminalId"
        const val DEFAULT_TIMEOUT_S = 120L

        /** `timeout_s` when it is a whole number of seconds above zero; the local tool's default otherwise. */
        fun timeoutS(input: JsonElement): Long =
            (input.field("timeout_s") as? JsonPrimitive)
                ?.takeIf { !it.isString }
                ?.longOrNull
                ?.takeIf { it > 0 }
                ?: DEFAULT_TIMEOUT_S
    }
}

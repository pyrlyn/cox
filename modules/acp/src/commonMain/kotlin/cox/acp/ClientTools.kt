package cox.acp

import cox.jsonrpc.ClosedException
import cox.jsonrpc.RpcException
import cox.jsonrpc.text
import cox.protocol.Tool
import cox.protocol.ToolOutput
import cox.protocol.stringOrNull
import kotlinx.io.files.Path
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

// Tools that run through the ACP client instead of this machine: `read`, `edit` and `write` through `fs/*`, so the
// editor's buffers stay authoritative, and `bash` through `terminal/*`. They keep the names, subjects and risk
// classes of the local tools they replace, so prompts, transcripts and permission rules read the same; only the
// hand that does the work changes.

/**
 * The tools a client backs for one session, to replace the local ones of the same names: the file tools when it
 * offers `fs`, `bash` when it offers `terminal`.
 */
public fun clientTools(
    link: ClientLink,
    fs: Boolean,
    terminal: Boolean,
): List<Tool> {
    val files = if (fs) listOf(FsReadTool(link), FsEditTool(link), FsWriteTool(link)) else emptyList()
    return if (terminal) files + TerminalBashTool(link) else files
}

/** The path a client RPC is sent: a relative one is read against the session's working directory. */
internal fun absolute(
    cwd: String,
    path: String,
): String = if (Path(path).isAbsolute) path else Path(cwd, path).toString()

/** A failed client call as an output the model reads. */
internal fun failed(
    what: String,
    error: Throwable,
): ToolOutput = ToolOutput("$what failed: ${error.message}", isError = true)

/** The client's answer to [call], or the exception that stands for its failure: an error answer or a hang-up. */
internal suspend fun <T> attempt(call: suspend () -> T): Result<T> =
    try {
        Result.success(call())
    } catch (e: RpcException) {
        Result.failure(e)
    } catch (e: ClosedException) {
        Result.failure(e)
    }

/** The string member `path` of a call's input, which is its subject. */
internal fun pathOf(input: JsonElement): String = input.stringOrNull("path").orEmpty()

/** The file's text through `fs/read_text_file`, from the 1-based [line] and at most [limit] lines when given. */
internal suspend fun readViaClient(
    link: ClientLink,
    path: String,
    line: Int? = null,
    limit: Int? = null,
): Result<String> =
    attempt {
        val answer =
            link.request(Methods.READ_TEXT_FILE) {
                put("path", path)
                line?.let { put("line", it) }
                limit?.let { put("limit", it) }
            }
        (answer as? JsonObject)?.text("content").orEmpty()
    }

/** Writes [content] through `fs/write_text_file`. */
internal suspend fun writeViaClient(
    link: ClientLink,
    path: String,
    content: String,
): Result<Unit> =
    attempt<Unit> {
        link.request(Methods.WRITE_TEXT_FILE) {
            put("path", path)
            put("content", content)
        }
    }

/** An object schema of string, number or boolean [properties] (name to JSON type), [required] ones named. */
internal fun objectSchema(
    properties: List<Pair<String, String>>,
    required: List<String>,
): JsonObject =
    buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            for ((name, type) in properties) putJsonObject(name) { put("type", type) }
        }
        putJsonArray("required") { required.forEach { add(it) } }
    }

/** The boolean member [name] of a call's input; anything else is `false`. */
internal fun JsonElement.flagField(name: String): Boolean =
    ((this as? JsonObject)?.get(name) as? JsonPrimitive)?.takeIf { !it.isString }?.content == "true"

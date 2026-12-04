package cox.acp

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// The Agent Client Protocol's JSON as cox writes and reads it, version 1 (agentclientprotocol.com, schema v1). The
// archive used the Rust SDK's generated types; no maintained Kotlin SDK targets the native platforms cox ships on,
// so the few shapes cox uses are written out here by name.

/** The protocol version cox speaks; it has no V2 surface. */
internal const val PROTOCOL_VERSION: Int = 1

/** Method names of ACP v1, and ACP's request cancellation. */
internal object Methods {
    const val INITIALIZE = "initialize"
    const val AUTHENTICATE = "authenticate"
    const val SESSION_NEW = "session/new"
    const val SESSION_LOAD = "session/load"
    const val SESSION_PROMPT = "session/prompt"
    const val SESSION_CANCEL = "session/cancel"
    const val SESSION_UPDATE = "session/update"
    const val REQUEST_PERMISSION = "session/request_permission"
    const val READ_TEXT_FILE = "fs/read_text_file"
    const val WRITE_TEXT_FILE = "fs/write_text_file"
    const val TERMINAL_CREATE = "terminal/create"
    const val TERMINAL_OUTPUT = "terminal/output"
    const val TERMINAL_WAIT = "terminal/wait_for_exit"
    const val TERMINAL_RELEASE = "terminal/release"
    const val CANCEL_REQUEST = "\$/cancel_request"
}

/** The `sessionUpdate` tag of each update kind cox sends or folds. */
internal object Updates {
    const val KIND = "sessionUpdate"
    const val AGENT_MESSAGE = "agent_message_chunk"
    const val AGENT_THOUGHT = "agent_thought_chunk"
    const val USER_MESSAGE = "user_message_chunk"
    const val TOOL_CALL = "tool_call"
    const val TOOL_CALL_UPDATE = "tool_call_update"
    const val PLAN = "plan"
    const val SESSION_INFO = "session_info_update"
    const val USAGE = "usage_update"
    const val COMMANDS = "available_commands_update"
    const val MODE = "current_mode_update"
    const val CONFIG_OPTION = "config_option_update"
}

/** A `text` content block. */
internal fun textBlock(text: String): JsonObject =
    buildJsonObject {
        put("type", "text")
        put("text", text)
    }

/** One `session/update` payload of [kind]. */
internal fun update(
    kind: String,
    fields: JsonObjectBuilder.() -> Unit,
): JsonObject =
    buildJsonObject {
        put(Updates.KIND, kind)
        fields()
    }

/** A tool call's content made of one text block, as `ToolCallContent::from(ContentBlock::Text)` wrote it. */
internal fun textContent(text: String): JsonArray =
    JsonArray(
        listOf(
            buildJsonObject {
                put("type", "content")
                put("content", textBlock(text))
            },
        ),
    )

// Reads of one member of a peer's JSON. A member of the wrong type reads as absent: what a peer sends is untrusted,
// and a malformed member must not end the session.

/** The string member [key], or `null`. */
internal fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

/** The object member [key], or `null`. */
internal fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

/** The array member [key], or an empty list. */
internal fun JsonObject.list(key: String): List<JsonElement> = (this[key] as? JsonArray).orEmpty()

/** The boolean member [key]; anything else is `false`. */
internal fun JsonObject.flag(key: String): Boolean =
    (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.content == "true"

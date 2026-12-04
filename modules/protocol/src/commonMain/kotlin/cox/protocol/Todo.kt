package cox.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer

/** Where a todo step stands. */
@Serializable
public enum class TodoState {
    /** Not started. */
    @SerialName("pending")
    PENDING,

    /** Being worked on. */
    @SerialName("in_progress")
    IN_PROGRESS,

    /** Finished. */
    @SerialName("done")
    DONE,
}

/** One row of the `todo` tool's list, the shape of its [ToolResult.structured] payload. */
@Serializable
public data class TodoItem(
    /** Unique within the list. */
    public val id: String,
    /** What the step is. */
    public val text: String,
    /** Where the step stands. */
    public val state: TodoState,
)

/** The `todo` list this result carries, or `null` when its structured payload is not one. */
public fun ToolResult.todoList(): List<TodoItem>? {
    val payload = structured ?: return null
    return try {
        CoxJson.decodeFromJsonElement(ListSerializer(TodoItem.serializer()), payload)
    } catch (_: SerializationException) {
        null
    }
}

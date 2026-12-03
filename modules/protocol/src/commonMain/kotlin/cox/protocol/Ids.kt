package cox.protocol

import kotlinx.serialization.Serializable
import kotlin.jvm.JvmInline

// Every id is a ULID string on the wire. A distinct type per id turns a mixed-up id into a compile error.

/** Identifies one session. */
@Serializable
@JvmInline
public value class SessionId(
    public val value: String,
) {
    init {
        Ulid.require(value, "SessionId")
    }

    override fun toString(): String = value

    public companion object {
        /** Generates a fresh, time-sortable id. */
        public fun new(): SessionId = SessionId(Ulid.generate())
    }
}

/** Identifies one turn: one user turn through its turn-done event. */
@Serializable
@JvmInline
public value class TurnId(
    public val value: String,
) {
    init {
        Ulid.require(value, "TurnId")
    }

    override fun toString(): String = value

    public companion object {
        /** Generates a fresh, time-sortable id. */
        public fun new(): TurnId = TurnId(Ulid.generate())
    }
}

/** Identifies one transcript item: a message, tool call, summary or notice. */
@Serializable
@JvmInline
public value class ItemId(
    public val value: String,
) {
    init {
        Ulid.require(value, "ItemId")
    }

    override fun toString(): String = value

    public companion object {
        /** Generates a fresh, time-sortable id. */
        public fun new(): ItemId = ItemId(Ulid.generate())
    }
}

/** Identifies one tool call, from request to completion. */
@Serializable
@JvmInline
public value class CallId(
    public val value: String,
) {
    init {
        Ulid.require(value, "CallId")
    }

    override fun toString(): String = value

    public companion object {
        /** Generates a fresh, time-sortable id. */
        public fun new(): CallId = CallId(Ulid.generate())
    }
}

/** Identifies one archived tool output. */
@Serializable
@JvmInline
public value class ArchiveId(
    public val value: String,
) {
    init {
        Ulid.require(value, "ArchiveId")
    }

    override fun toString(): String = value

    public companion object {
        /** Generates a fresh, time-sortable id. */
        public fun new(): ArchiveId = ArchiveId(Ulid.generate())
    }
}

/** Identifies one background subagent task. */
@Serializable
@JvmInline
public value class TaskId(
    public val value: String,
) {
    init {
        Ulid.require(value, "TaskId")
    }

    override fun toString(): String = value

    public companion object {
        /** Generates a fresh, time-sortable id. */
        public fun new(): TaskId = TaskId(Ulid.generate())
    }
}

/**
 * A provider's model identifier, such as `claude-sonnet-5`. A bare string rather than an enum because models
 * are configured, not compiled in.
 */
@Serializable
@JvmInline
public value class ModelId(
    public val value: String,
) {
    override fun toString(): String = value
}

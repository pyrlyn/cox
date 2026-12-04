package cox.tui

import cox.protocol.ArchiveId
import cox.protocol.TaskId

/** `/tasks`: the running background tasks, then the last few that finished. */
public object Tasks {
    /** How many finished tasks `/tasks` still shows. */
    public const val FINISHED_KEPT: Int = 10

    /** One line per running task, then the recently finished ones, or the line saying there are none. */
    public fun list(
        tasks: List<TaskRow>,
        finished: List<String>,
    ): String =
        buildString {
            append(
                when (tasks.size) {
                    0 -> "no background tasks running"
                    1 -> "1 running background task"
                    else -> "${tasks.size} running background tasks"
                },
            )
            tasks.forEach { append("\n- ${it.id}: ${it.label}") }
            if (finished.isNotEmpty()) {
                append("\nfinished:")
                finished.forEach { append("\n- $it") }
            }
        }

    /** A finished task's line: a shell task's exit code and where its output went; a subagent reports neither. */
    public fun finishedLine(
        task: TaskId,
        label: String,
        exitCode: Int?,
        archive: ArchiveId?,
    ): String =
        buildString {
            append("$task: $label")
            exitCode?.let { append(" · exit $it") }
            archive?.let { append(" · /expand $it") }
        }
}

package cox.cli

/** What one `cox run` line asks for, read and checked before any session opens. */
internal class Asked(
    val prompt: String,
    val format: OutputFormat,
    val schema: AnswerSchema? = null,
    /** `--deep`: the run goes through the `think` tier. */
    val deep: Boolean = false,
    /** Whether the line consents to the think tier; `--deep` always does. */
    val confirmThink: Boolean = deep,
)

/** The format `--output-format` names, `text` when the flag is not given. */
internal fun outputFormat(wire: String?): OutputFormat {
    if (wire == null) return OutputFormat.TEXT
    return OutputFormat.of(wire) ?: throw Refused("unknown --output-format `$wire` (text | json | stream-json)")
}

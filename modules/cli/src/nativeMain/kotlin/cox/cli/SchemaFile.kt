package cox.cli

import cli.Matches
import kotlinx.io.IOException
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readString

/** The schema `--json-schema` names, read from where the line runs; `null` when the flag is not given. */
internal fun answerSchema(
    matches: Matches,
    cwd: Path,
): AnswerSchema? {
    val file = matches.value("json_schema") ?: return null
    val path = if (Path(file).isAbsolute) Path(file) else Path(cwd, file)
    val text =
        try {
            SystemFileSystem.source(path).buffered().use { it.readString() }
        } catch (e: IOException) {
            throw RunRefused("--json-schema $file: ${e.message}", e)
        }
    return AnswerSchema.parse(file, text)
}

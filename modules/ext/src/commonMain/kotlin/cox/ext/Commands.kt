package cox.ext

import kotlinx.io.files.Path

/** One `<name>.md` command file. */
public data class FileCommand(
    public val name: String,
    public val description: String? = null,
    public val allowedTools: List<String> = emptyList(),
    /** `model:` as written: a tier name, a Claude alias or a model id. */
    public val model: String? = null,
    public val argumentHint: String? = null,
    public val path: String,
    public val body: String,
) {
    /** How the `/` palette and `/help` show it: `/name <hint>` when the file gives a hint. */
    public val usage: String get() = argumentHint?.let { "/$name <$it>" } ?: "/$name"
}

/**
 * What expanding a command may pull in. The caller implements [shell] over the `bash` tool and the permission engine
 * and [file] over the confined reader, so this module never runs a process or opens a workspace file itself. Each
 * answers the text, or throws [ExtException] with the reason it refused.
 */
public interface Includes {
    public suspend fun shell(command: String): String

    public suspend fun file(path: String): String
}

/** The text a command expands to, and one notice per inclusion that failed and stayed as written. */
public data class Expanded(
    public val text: String,
    public val notices: List<String>,
)

/**
 * Slash commands from `commands/<name>.md` files: discovery, front matter and body expansion. A file without a
 * header is a plain body, as Claude Code allows; a broken header is skipped with a notice.
 */
public object Commands {
    /** `~/.cox/commands`, `~/.claude/commands`, `.cox/commands`, `.claude/commands`; later wins. */
    public fun dirs(
        coxHome: Path?,
        claudeHome: Path?,
        project: Path?,
    ): List<Path> =
        listOfNotNull(
            coxHome?.let { Path(it, "commands") },
            claudeHome?.let { Path(it, "commands") },
            project?.let { Path(it, ".cox", "commands") },
            project?.let { Path(it, ".claude", "commands") },
        )

    /** Every `*.md` file of each folder. */
    public fun discover(
        dirs: List<Path>,
        headers: HeaderReader,
    ): Found<FileCommand> =
        discoverIn(kind = "command", dirs = dirs, paths = Disk::markdown, name = FileCommand::name) {
            parse(it, headers)
        }

    private fun parse(
        path: Path,
        headers: HeaderReader,
    ): FileCommand {
        val name = path.name.removeSuffix(".md")
        // The palette and the parser split a line on whitespace, so a name with a space could never be called.
        if (name.isEmpty() ||
            name.any(Char::isWhitespace)
        ) {
            throw ExtException("a command name is one word, not `$name`")
        }
        val text = readOrThrow(path)
        val (header, body) =
            try {
                FrontMatter.parse(text, headers)
            } catch (_: NoFrontMatter) {
                Header(EMPTY) to text
            }
        return FileCommand(
            name = name,
            description = header.string("description"),
            allowedTools = header.names("allowed-tools"),
            model = header.string("model"),
            argumentHint = header.string("argument-hint"),
            path = path.toString(),
            body = body.trim(),
        )
    }

    /**
     * Expands `$ARGUMENTS`, `$1`…`$n`, `` !`cmd` `` and `@file` in [command]'s body. An inclusion that fails stays as
     * written; a failed shell inclusion is also a notice. `@` counts only at the start of a word, so an e-mail
     * address is left alone.
     */
    public suspend fun expand(
        command: FileCommand,
        args: String,
        includes: Includes,
    ): Expanded {
        val words = args.split(WHITESPACE).filter { it.isNotEmpty() }
        val notices = mutableListOf<String>()
        val out = StringBuilder()
        var rest = command.body
        while (true) {
            val at = rest.indexOfFirst { it == '$' || it == '!' || it == '@' }
            if (at < 0) break
            out.append(rest, 0, at)
            val tail = rest.substring(at)
            val (piece, used) =
                when (tail[0]) {
                    '$' -> argument(tail, args, words)
                    '!' -> shell(tail, command.name, includes, notices)
                    else -> if (out.isEmpty() || out.last().isWhitespace()) file(tail, includes) else "@" to 1
                }
            out.append(piece)
            rest = rest.substring(at + used)
        }
        out.append(rest)
        return Expanded(out.toString(), notices)
    }

    private fun argument(
        tail: String,
        args: String,
        words: List<String>,
    ): Pair<String, Int> {
        if (tail.startsWith(ARGUMENTS)) return args to ARGUMENTS.length
        val digits = tail.drop(1).takeWhile { it in '0'..'9' }
        val n = digits.toIntOrNull()
        return if (n != null && n >= 1) words.getOrElse(n - 1) { "" } to 1 + digits.length else "$" to 1
    }

    private suspend fun shell(
        tail: String,
        name: String,
        includes: Includes,
        notices: MutableList<String>,
    ): Pair<String, Int> {
        val end = if (tail.startsWith(SHELL_OPEN)) tail.indexOf('`', SHELL_OPEN.length) else -1
        if (end < 0) return "!" to 1
        val line = tail.substring(SHELL_OPEN.length, end)
        return try {
            includes.shell(line).trimEnd() to end + 1
        } catch (e: ExtException) {
            notices += "command `$name`: !`$line`: ${e.message}"
            tail.substring(0, end + 1) to end + 1
        }
    }

    private suspend fun file(
        tail: String,
        includes: Includes,
    ): Pair<String, Int> {
        val end = tail.indexOfFirst { it.isWhitespace() }.takeIf { it >= 0 } ?: tail.length
        val path = tail.substring(1, end)
        if (path.isEmpty()) return tail.substring(0, end) to end
        return try {
            includes.file(path).trimEnd() to end
        } catch (_: ExtException) {
            tail.substring(0, end) to end
        }
    }

    private const val ARGUMENTS = "\$ARGUMENTS"
    private const val SHELL_OPEN = "!`"
    private val EMPTY = kotlinx.serialization.json.JsonObject(emptyMap())
    private val WHITESPACE = Regex("\\s+")
}

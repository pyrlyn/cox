package cox.tui

import cox.protocol.COMMANDS
import cox.protocol.CommandRow
import cox.protocol.Effort
import cox.protocol.ModelId
import cox.protocol.PermissionMode
import cox.protocol.SlashCommand
import cox.protocol.Submission
import cox.protocol.Tier
import cox.protocol.jsonNumber
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

private const val SECONDS_PER_MINUTE = 60L
private const val SECONDS_PER_HOUR = 3600L
private const val CONTEXT_WIDTH = 8
private const val LOOP_USAGE = "/loop <interval> <prompt> [--budget usd] | /loop stop"

// The countdown shows a loop's remaining seconds as an Int, and its ticks are seconds times TICKS_PER_SECOND in a Long;
// both stay in range up to here.
private const val MAX_INTERVAL_SECONDS = Int.MAX_VALUE.toLong()

/**
 * Slash commands: a line of the composer parsed into what it means. One table ([COMMANDS]) feeds the `/` palette,
 * `/help` and the parser, so they cannot disagree.
 */
public object SlashCommands {
    private class Args(
        val words: List<String>,
        val tier: Tier,
    ) {
        val first: String? get() = words.firstOrNull()
        val joined: String? get() = words.takeIf { it.isNotEmpty() }?.joinToString(" ")
    }

    private val screens: Map<String, CommandAction.Screen> =
        mapOf(
            "cost" to CommandAction.Screen.Cost,
            "context" to CommandAction.Screen.Context,
            "todo" to CommandAction.Screen.Todo,
            "tasks" to CommandAction.Screen.Tasks,
            "agents" to CommandAction.Screen.Agents,
            "sessions" to CommandAction.Screen.Sessions,
            "resume" to CommandAction.Screen.Resume,
            "rewind" to CommandAction.Screen.Rewind,
            "undo" to CommandAction.Screen.Undo,
            "redo" to CommandAction.Screen.Redo,
            "vim" to CommandAction.Screen.Vim,
            "help" to CommandAction.Screen.Help,
            "quit" to CommandAction.Screen.Quit,
        )

    private val parsers: Map<String, (Args) -> CommandAction> =
        mapOf(
            "refine" to { a -> CommandAction.Refine(a.words) },
            "model" to ::model,
            "think" to { a ->
                a.joined?.let { CommandAction.Submit(Submission.UserTurn(it, emptyList(), confirmThink = true)) }
                    ?: CommandAction.Notice("/think needs a prompt")
            },
            "effort" to ::effort,
            "compact" to { a -> CommandAction.Submit(Submission.Compact(a.joined)) },
            "permissions" to ::permissions,
            "loop" to { a -> if (a.first == "stop") CommandAction.Screen.LoopStop else loopStart(a.words) },
            "rename" to { a ->
                a.joined?.let { CommandAction.Submit(Submission.Rename(it)) }
                    ?: CommandAction.Notice("/rename needs a title")
            },
            "fork" to ::fork,
            "handoff" to { a ->
                a.joined?.let { CommandAction.Handoff(it) } ?: CommandAction.Notice("/handoff needs an objective")
            },
            "plugin" to { a -> PluginCommands.parse(a.words) },
            "theme" to { a -> CommandAction.Theme(a.joined) },
        )

    /** The built-in commands, then each of [files] whose name no built-in takes. */
    public fun rows(files: List<CommandRow>): List<CommandRow> =
        COMMANDS + files.filter { file -> COMMANDS.none { it.name == file.name } }

    /**
     * What [line] asks for, or `null` when it is neither a slash command nor a `!` shell line. [tier] is the one
     * `/model` switches when its first argument does not name one. A name of [files] goes to the session as a command,
     * as a built-in the session answers does.
     */
    public fun parse(
        line: String,
        tier: Tier,
        files: List<CommandRow> = emptyList(),
    ): CommandAction? =
        when {
            line.startsWith('!') -> shell(line.substring(1))
            line.startsWith('/') -> slash(line.substring(1), tier, files)
            else -> null
        }

    private fun slash(
        rest: String,
        tier: Tier,
        files: List<CommandRow>,
    ): CommandAction? {
        val words = rest.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val name = words.firstOrNull() ?: return null
        val args = Args(words.drop(1), tier)
        return screens[name] ?: parsers[name]?.invoke(args) ?: if (rows(files).any { it.name == name }) {
            CommandAction.Submit(Submission.Command(SlashCommand(name, args.words)))
        } else {
            CommandAction.Notice("unknown command /$name; /help lists them")
        }
    }

    private fun shell(rest: String): CommandAction {
        val share = rest.startsWith('!')
        val command = (if (share) rest.substring(1) else rest).trim()
        return if (command.isEmpty()) {
            CommandAction.Notice(
                "`!` needs a command",
            )
        } else {
            CommandAction.Shell(command, share)
        }
    }

    private fun model(args: Args): CommandAction {
        val named = args.first?.let { word -> Tier.entries.firstOrNull { it.name.lowercase() == word } }
        val model = if (named != null) args.words.getOrNull(1) else args.first
        return CommandAction.Submit(Submission.SwitchModel(named ?: args.tier, model?.let(::ModelId)))
    }

    private fun effort(args: Args): CommandAction {
        val level = args.first ?: return CommandAction.Submit(Submission.SetEffort(null))
        return Effort.parse(level)?.let { CommandAction.Submit(Submission.SetEffort(it)) }
            ?: CommandAction.Notice("unknown effort `$level`; low, medium, high or xhigh")
    }

    private fun permissions(args: Args): CommandAction {
        val word = args.first ?: return CommandAction.Notice("/permissions <default|plan|auto|bypass>")
        return PermissionMode.entries.firstOrNull { it.name.lowercase() == word }?.let { CommandAction.Mode(it) }
            ?: CommandAction.Notice("unknown permission mode `$word`")
    }

    /** `T7` as the rewind timeline prints it, or a bare `7`. */
    private fun fork(args: Args): CommandAction {
        val arg = args.first ?: return CommandAction.Fork(null)
        return arg
            .trimStart('T', 't')
            .toIntOrNull()
            ?.takeIf { it > 0 }
            ?.let { CommandAction.Fork(it) }
            ?: CommandAction.Notice("/fork [turn]: `$arg` is not a turn number")
    }

    /**
     * `--budget` may sit anywhere after the interval; a missing interval or prompt is the usage notice, and so is a
     * `--budget` without a finite amount of zero or more: a NaN cap would never be reached, and an unreadable value
     * left in the words would be sent to the model as part of the prompt.
     */
    private fun loopStart(args: List<String>): CommandAction {
        val interval = args.firstOrNull()?.let(::parseInterval)
        val words = args.drop(1).toMutableList()
        val at = words.indexOf("--budget")
        val budget =
            words
                .getOrNull(at + 1)
                ?.toDoubleOrNull()
                ?.takeIf { at >= 0 && it.isFinite() && it >= 0.0 }
        if (at >= 0 && budget == null) return CommandAction.Notice(LOOP_USAGE)
        if (budget != null) repeat(FLAG_AND_VALUE) { words.removeAt(at) }
        return if (interval == null || words.isEmpty()) {
            CommandAction.Notice(LOOP_USAGE)
        } else {
            CommandAction.LoopStart(interval, words.joinToString(" "), budget)
        }
    }

    /**
     * `<n>s`, `<n>m`, `<n>h`, or a bare `<n>` as seconds. `0` is refused, so a due tick cannot fire on every tick.
     * `cox run --loop` reads intervals with the same grammar. An interval longer than [MAX_INTERVAL_SECONDS] is
     * refused too: its seconds would wrap when multiplied out, and a wrapped interval fires on every tick.
     */
    public fun parseInterval(text: String): Duration? {
        val (digits, unit) =
            when {
                text.endsWith('h') -> text.dropLast(1) to SECONDS_PER_HOUR
                text.endsWith('m') -> text.dropLast(1) to SECONDS_PER_MINUTE
                else -> text.removeSuffix("s") to 1L
            }
        return digits
            .toLongOrNull()
            ?.takeIf { it > 0 && it <= MAX_INTERVAL_SECONDS / unit }
            ?.let { (it * unit).seconds }
    }
}

/** The text the slash commands print. */
public object CommandText {
    /** `/help`: the keymap as bound now, one line per context, then one line per command, [files] last. */
    public fun help(
        keymap: Keymap,
        files: List<CommandRow> = emptyList(),
    ): String {
        val keys =
            KeyContext.entries.map { context ->
                val rows = keymap.rows(context).joinToString(" · ") { (key, action) -> "$key ${actionLabel(action)}" }
                "${context.label.padEnd(CONTEXT_WIDTH)} $rows"
            }
        val all = SlashCommands.rows(files)
        val width = all.maxOf { it.usage.length }
        val commands = all.map { "${it.usage.padEnd(width)}  ${it.help}" }
        return (keys + commands).joinToString("\n")
    }

    /** `/autocompact`'s line: the threshold and the config layer that set it (`cox config show --sources`' name). */
    public fun autocompact(
        compactAt: Double,
        source: String,
    ): String {
        val layer =
            when (source) {
                "project" -> "project config"
                "user" -> "user config"
                else -> source
            }
        // The archive printed Rust's float text, which leaves the `.0` off a whole number.
        val number = jsonNumber(compactAt).content.removeSuffix(".0")
        return "compact_at = $number ($layer)"
    }
}

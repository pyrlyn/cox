package cox.tui

import cox.protocol.PermissionMode
import cox.protocol.Submission
import kotlin.time.Duration

/** What a slash command or a `!` line asks for: a submission for the core, a change to the screen, or a notice. */
public sealed interface CommandAction {
    /** Something for the core. */
    public data class Submit(
        val submission: Submission,
    ) : CommandAction

    /** Something to tell the user without leaving the UI. */
    public data class Notice(
        val text: String,
    ) : CommandAction

    /** `/fork [turn]`: `null` keeps every turn. */
    public data class Fork(
        val turn: Int?,
    ) : CommandAction

    /** `/handoff <objective>`. */
    public data class Handoff(
        val objective: String,
    ) : CommandAction

    /** Set the permission mode on the screen and in the core. */
    public data class Mode(
        val mode: PermissionMode,
    ) : CommandAction

    /** `/theme [name]`: a name applies it directly, `null` opens the picker. */
    public data class Theme(
        val name: String?,
    ) : CommandAction

    /**
     * `/loop <interval> <prompt> [--budget <usd>]`: repeat [prompt] every [interval] while idle, until `/loop stop`,
     * `Esc` on an empty composer, or [budgetUsd] (`null`: the session cap) is spent.
     */
    public data class LoopStart(
        val interval: Duration,
        val prompt: String,
        val budgetUsd: Double?,
    ) : CommandAction

    /** `!cmd` / `!!cmd`: run [command] through the `bash` tool; [share] lets the output into history. */
    public data class Shell(
        val command: String,
        val share: Boolean,
    ) : CommandAction

    /**
     * `/refine ...`: the arguments as typed. Proposing, applying and undoing a refinement is K8's, which parses
     * them; until then the UI only forwards them.
     */
    public data class Refine(
        val args: List<String>,
    ) : CommandAction

    /** `/plugin new <name> [--lang <lang>] [--with <cap,...>]`: [lang] is `null` when `--lang` was not given. */
    public data class PluginNew(
        val name: String,
        val lang: String?,
        val with: List<String>,
    ) : CommandAction

    /** `/plugin list [--json]`. */
    public data class PluginList(
        val json: Boolean,
    ) : CommandAction

    /** `/plugin update [<id>...] [--all] [--check] [--rollback]`. */
    public data class PluginUpdate(
        val ids: List<String>,
        val all: Boolean,
        val check: Boolean,
        val rollback: Boolean,
    ) : CommandAction

    /** `/<plugin>:<name> <args>`: a command a plugin declared. */
    public data class PluginCommand(
        val plugin: String,
        val name: String,
        val args: String,
    ) : CommandAction

    /** `/plugin remove <id> [--keep-data]`: always confirmed first, since it is the one irreversible plugin action. */
    public data class PluginRemove(
        val id: String,
        val keepData: Boolean,
    ) : CommandAction

    /** A command that only changes what the screen shows, or ends the UI. */
    public enum class Screen : CommandAction {
        Quit,
        Help,
        Cost,

        /** The last request's window and split, drawn from what the UI already holds. */
        Context,
        Todo,
        Tasks,
        Agents,
        Sessions,
        Resume,
        Rewind,

        /** A code-only rewind of the last turn. */
        Undo,

        /** One step back out of the last rewind. */
        Redo,
        Vim,
        LoopStop,

        /** `/plugin reload` means `/clear`: a plugin's manifest is read only when a session opens. */
        PluginReload,
    }
}

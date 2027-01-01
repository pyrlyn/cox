package cox.tui

import cox.pluginapi.CommandDecl
import cox.protocol.CallId
import cox.protocol.Mode
import cox.protocol.PermissionMode
import cox.protocol.Presence
import cox.protocol.SandboxMode
import cox.protocol.TodoItem
import cox.render.Depth
import cox.render.DiffMode
import cox.render.Glyphs
import cox.render.Highlighter
import cox.render.Look
import cox.render.Pointer
import cox.render.SyntaxTheme
import cox.render.Theme
import cox.render.ThemeFile
import cox.sanitize.DisplayWidth

/**
 * The UI's state. No I/O and no terminal: [update] folds keys and the session's events into it and returns the
 * [Cmd]s the runtime performs, so a test feeds it the same events a real session emits and every screen replays.
 * [columns] is the surface's own column count, the one the terminal draws with.
 */
public class State(
    public var mode: PermissionMode,
    sandbox: SandboxMode,
    public val columns: DisplayWidth,
) {
    public val transcript: MutableList<Cell> = mutableListOf()
    public val composer: Composer = Composer()
    public val status: Status = Status(sandbox)
    public var modal: Modal? = null
    public val tasks: MutableList<TaskRow> = mutableListOf()

    /** Recently finished tasks as `/tasks` lines. */
    public val finishedTasks: MutableList<String> = mutableListOf()

    /** Lines scrolled up from the bottom of the transcript. */
    public var scroll: Int = 0
    public var banner: Banner? = null

    /** Workspace-relative paths the `@` picker offers; the runtime walks them. */
    public var files: List<String> = emptyList()

    /** Names `@name task` dispatches, listed first by the `@` picker. */
    public var agentNames: List<String> = emptyList()

    /** Commands read from markdown files when the session opened; a built-in of the same name wins. */
    public var fileCommands: List<cox.protocol.CommandRow> = emptyList()

    /** The `/` palette's names, the built-in commands first, then the [fileCommands], then the [pluginCommands]. */
    public val commands: List<String>
        get() = SlashCommands.rows(fileCommands).map { it.name } + pluginCommands.map { it.name }

    /** Branches `Tab` offers after `git checkout` and the other subcommands that take one; the runtime lists them. */
    public var gitBranches: List<String> = emptyList()

    /** `/theme`'s rows in picker order: the names in [themes], then any `syntax: ` rows. */
    public var themeRows: List<String> = emptyList()

    /** The themes a name can apply or the editor open: the built-ins, then the user's theme files. */
    public var themes: List<Pair<String, ThemeFile>> = emptyList()

    /** Whether the theme in use is drawn for a dark background. */
    public var dark: Boolean = true

    /** What was drawn before `/theme` opened, which the picker's `Esc` puts back. */
    internal var themePrev: ThemeLook? = null

    /** A first idle `Ctrl+C` arms; the second quits. */
    public var ctrlCArmed: Boolean = false

    /** 100 ms ticks since start; spinners and elapsed times read it. */
    public var tick: Long = 0

    /** `Ctrl+T`: thinking shown whole rather than as a one-line count. */
    public var showThinking: Boolean = false
    public var glyphs: Glyphs = Glyphs.UNICODE
    public var theme: Theme = Theme.dark()

    /** The terminal's colour depth: every colour on the screen is mapped to it in one place as the frame is drawn. */
    public var depth: Depth = Depth.TRUE
    public var syntax: SyntaxTheme = SyntaxTheme.DARK
    public var highlighter: Highlighter = Highlighter.NONE
    public var caps: Caps = Caps()

    /** `Ctrl+O`: diffs shown in full rather than as their `+n −m` header. */
    public var showDiffs: Boolean = true
    public var diffMode: DiffMode = DiffMode.AUTO

    /** Transcript indexes whose tool output is forced open past its fold. */
    public val expanded: MutableSet<Int> = mutableSetOf()

    /** The `todo` tool's latest list; `/todo` shows it. */
    public var todo: List<TodoItem> = emptyList()

    /** Every list `todo` held, each with the `seq` of the turn that set it, oldest first: a rewind puts one back. */
    internal val todoLog: MutableList<Pair<Int, List<TodoItem>>> = mutableListOf()
    public var showTodo: Boolean = false

    /** `-v`: a glyph where sanitizing removed something. */
    public var marks: Boolean = false

    /** `tui.motion = reduced`: a still spinner and no elapsed time. */
    public var still: Boolean = false

    /** The OSC 9;4 state last sent, so only a change is written. */
    public var progress: Progress = Progress.Idle

    /** This project's recent sessions as `(id, row)`, newest first; the runtime fills them. */
    public var sessions: List<Pair<String, String>> = emptyList()

    /** `Ctrl+R`'s prompts from other sessions as `(row, text)`, newest first. */
    public var pastPrompts: List<Pair<String, String>> = emptyList()

    /** `null` outside a repository, where the status line leaves the git segment out. */
    public var git: GitStatus? = null

    /** The `--worktree` name, shown after the branch. */
    public var worktree: String? = null

    /** The session's title: generated after the first turn or set with `/rename`. */
    public var title: String? = null

    /** The rewind timeline: one row per user turn, oldest first. */
    public val turns: MutableList<TurnRow> = mutableListOf()

    /** The `seq` of the turn in flight. */
    public var currentSeq: Int = 0

    /** The tick of a first `Esc` on an idle empty composer, which a second within [ESC_ESC_TICKS] answers. */
    public var escArmed: Long? = null

    /** Messages typed while a turn runs, oldest first; each natural turn end sends the next. */
    public val queue: ArrayDeque<String> = ArrayDeque()

    /** A `!` line submitted and not yet requested: the next `bash` call is its card. */
    public var shell: String? = null

    /** The running `!` call; the UI is busy until it is done. */
    public var shellCall: CallId? = null

    /** Set by send-now; the interrupt it causes joins the whole queue into one turn. */
    public var sendNow: Boolean = false
    public var keymap: Keymap = Keymap.default()
    public var notify: Notify = Notify.AUTO

    /** Whether the terminal has focus; assumed until it says otherwise. */
    public var focused: Boolean = true

    /** The session's directory, under which drawn file paths link. */
    public var cwd: String = ""
    public var activeLoop: Loop? = null

    /** The last terminal size, `(columns, rows)`. */
    public var term: Pair<Int, Int> = DEFAULT_COLUMNS to DEFAULT_ROWS

    /** The session's mode as the core last reported it; [mode] stays the permission mode. */
    public var sessionMode: Mode = Mode.EDITOR

    /** The think price was accepted for this architect stretch. */
    public var thinkConfirmed: Boolean = false

    /** The think tier's price as the router words it; the core owns it, so the runtime hands it in. */
    public var thinkPrice: String = ""

    /** The open think-price question, whose answer stays in the UI. */
    internal var thinkConsent: CallId? = null
    public var statusScript: StatusScript? = null

    /** The turn chosen in the rewind timeline, waiting for the what-to-restore row. */
    public var rewindTo: Int? = null

    /** Approvals and questions behind the open one, oldest first: the slot shows one, each answer opens the next. */
    public val waiting: ArrayDeque<Modal> = ArrayDeque()

    /** The other cox sessions on this machine, as the runtime last listed them; `/agents` lists them. */
    public var presence: List<Presence> = emptyList()

    /** Where the last frame put the cards and the text the mouse can reach. */
    public var hoverRows: HoverRows = HoverRows()

    /** The pointer shape last asked for through OSC 22, so a move onto the same shape asks for nothing. */
    public var pointer: Pointer = Pointer.Default

    /** Every plugin slot declared so far and its last good render, in the order they were declared. */
    public val pluginSlots: MutableList<PluginSlot> = mutableListOf()

    /** The plugin whose panel is shown above the composer; at most one is. */
    public var pluginPanel: String? = null

    /** The plugin leader was just pressed: the next key, a plugin's or not, goes to the plugins and nowhere else. */
    public var pluginLeader: Boolean = false

    /** Plugin render targets for finished cells, as `(plugin, target)`, in declare order. */
    public val pluginRenderers: MutableList<Pair<String, String>> = mutableListOf()

    /** The plugins' commands, named `<id>:<name>`, after the built-in and file commands in the palette. */
    public var pluginCommands: List<CommandDecl> = emptyList()

    /** Plugin grant dialogs behind the open one: there is one modal slot. */
    public val pendingGrants: ArrayDeque<PluginGrantDialog> = ArrayDeque()

    /** `/plugin new <name> [--with ...]` waiting for the language picker, as `(name, with)`. */
    internal var pendingPluginNew: Pair<String, List<String>>? = null

    /** What the cell renderers need for a [width]-column render. */
    public fun look(width: Int): Look =
        Look(
            width = width,
            columns = columns,
            syntax = syntax,
            highlighter = highlighter,
            glyphs = glyphs,
            showThinking = showThinking,
            showDiffs = showDiffs,
            diff = diffMode,
            tick = tick,
            still = still,
            marks = marks,
            colors = theme,
        )

    /** Which keymap context the keys are in right now. */
    public fun context(): KeyContext {
        val open = modal
        return when {
            open != null -> if (open.overlay) KeyContext.Overlay else KeyContext.Modal
            status.busy -> KeyContext.Running
            else -> KeyContext.Idle
        }
    }

    /**
     * The finished cells at the head of the transcript, removed so the runtime prints them into scrollback in
     * order; a streaming cell holds everything behind it. Indexes into the transcript move down with them.
     */
    public fun takeFinished(): List<Cell> {
        val n = transcript.takeWhile { it.done }.size
        if (n == 0) return emptyList()
        for (i in turns.indices) turns[i] = turns[i].copy(cellAt = (turns[i].cellAt - n).coerceAtLeast(0))
        val moved = expanded.filter { it >= n }.map { it - n }
        expanded.clear()
        expanded += moved
        val out = transcript.subList(0, n).toList()
        transcript.subList(0, n).clear()
        return out
    }

    public companion object {
        /** Ticks two `Esc`s may be apart to count as `Esc Esc`. */
        public const val ESC_ESC_TICKS: Long = 5
        private const val DEFAULT_COLUMNS = 80
        private const val DEFAULT_ROWS = 24
    }
}

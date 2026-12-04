package cox.tui

import cox.protocol.SandboxMode
import cox.sanitize.sanitize
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** Cells of the `ctx` mini bar; the cached share fills them. */
internal const val CTX_CELLS: Int = 5
internal const val CACHED_CELL: String = "▰"
private const val FREE_CELL = "▱"
private const val PERCENT = 100

/**
 * The built-in segments in display order: `model · ctx · cost · sandbox · effort · tasks · cache · title · loop
 * countdown · mode`. The droppable ones go from the right ([fit]); the git head rides in the mode segment so it never
 * leaves the row it starts.
 */
internal fun segments(state: State): List<Segment> {
    val s = state.status
    val model = s.model.removePrefix("claude-").ifEmpty { "-" }
    val ctx = "ctx ${bar(s.cacheRatio)} ${contextPercent(s)}%"
    val cost = "\$${cox.protocol.formatUsd(s.costUsd)}/${cox.protocol.formatDecimal(s.budgetCapUsd, 0)}"
    val out =
        mutableListOf(
            Segment(true, model),
            Segment(true, ctx),
            Segment(true, cost),
            Segment(false, sandboxName(s.sandbox)),
        )
    s.effort?.let { out += Segment(false, "effort:${it.wireName}") }
    out += Segment(false, "${state.tasks.size} tasks")
    out += Segment(false, "cache ${(s.cacheRatio * PERCENT).roundToLong()}%")
    // The title goes first after the countdown, since the row's other segments steer the turn.
    state.title?.let { out += Segment(false, sanitize(it)) }
    state.activeLoop?.let { out += Segment(false, countdown(state, it)) }
    out += Segment(true, modeSlot(state))
    return out
}

/** `ctx N%`'s N: the context used as a share of the model's window. */
internal fun contextPercent(s: Status): Long = s.contextUsed().toLong() * PERCENT / s.contextWindow.coerceAtLeast(1)

private fun bar(cacheRatio: Double): String {
    val filled = (cacheRatio.coerceIn(0.0, 1.0) * CTX_CELLS).roundToInt().coerceAtMost(CTX_CELLS)
    return CACHED_CELL.repeat(filled) + FREE_CELL.repeat(CTX_CELLS - filled)
}

private fun sandboxName(mode: SandboxMode): String =
    when (mode) {
        SandboxMode.READ_ONLY -> "read-only"
        SandboxMode.WORKSPACE_WRITE -> "workspace-write"
        SandboxMode.DANGER_FULL_ACCESS -> "danger-full-access"
    }

private const val SECONDS_PER_MINUTE = 60

/** Time left until `/loop`'s next turn, such as `↻ 4m12s`. */
private fun countdown(
    state: State,
    loop: Loop,
): String {
    val seconds = ((loop.nextAt - state.tick).coerceAtLeast(0) / TICKS_PER_SECOND).toInt()
    return "↻ ${seconds / SECONDS_PER_MINUTE}m${seconds % SECONDS_PER_MINUTE}s"
}

/**
 * The mode slot: the branch and worktree in front (both names came from outside, so sanitized), architect's badge
 * before the permission mode it narrowed, then what is going on: agents, a running turn, an armed quit, vim's mode.
 * The question modal takes the slot over, since nothing is permission-checked while it is open.
 */
private fun modeSlot(state: State): String {
    val g = state.glyphs
    val sep = g.sep
    val git = state.git?.let { "${g.branch} ${sanitize(it.branch)} +${it.added} ${g.minus}${it.removed} $sep " }
    val worktree = state.worktree?.let { "${g.worktree} ${sanitize(it)} $sep " }
    val work = if (state.sessionMode == cox.protocol.Mode.ARCHITECT) "[architect] " else ""
    val mode = if (state.modal is Modal.Question) "question" else state.mode.name.lowercase()
    val tail =
        when {
            state.status.busy -> " $sep working"
            state.ctrlCArmed -> " $sep Ctrl+C again to quit"
            else -> ""
        }
    val vim =
        state.composer.vimMode
            ?.let { " $sep -- ${vimLabel(it)} --" }
            .orEmpty()
    return "${git.orEmpty()}${worktree.orEmpty()}$work[$mode]${agentsSegment(state)}$tail$vim"
}

private fun vimLabel(mode: VimMode): String =
    when (mode) {
        VimMode.Normal -> "NORMAL"
        VimMode.Insert -> "INSERT"
        VimMode.Visual -> "VISUAL"
        VimMode.VisualLine -> "VISUAL LINE"
    }

package cox.tui

import cox.protocol.Level
import cox.render.Glyphs
import cox.render.Line
import cox.render.Modifier
import cox.render.Span
import cox.render.Style
import cox.render.Theme
import cox.sanitize.sanitize

/** The grant dialog shows this much of the digest, enough to tell two packages apart. */
private const val DIGEST_SHOWN = 12

private const val KEYS = " [y]es  [n]o"

/** The runtime's grant asks and `/plugin` answers. */
internal fun onPluginMgmt(
    state: State,
    msg: Msg,
): List<Cmd> {
    when (msg) {
        // One modal slot: the first opens unless something is open already, the rest wait behind it.
        is Msg.PluginGrants -> {
            state.pendingGrants += msg.dialogs
            if (state.modal == null) state.modal = nextGrant(state)
        }

        is Msg.PluginMgmt -> {
            notice(state, if (msg.failed) Level.WARN else Level.INFO, msg.text)
        }

        else -> {}
    }
    return emptyList()
}

private fun nextGrant(state: State): Modal? = state.pendingGrants.removeFirstOrNull()?.let { Modal.PluginGrant(it) }

/** `y` grants the whole requested list at this digest, `n` or `Esc` skips it for this session; nothing else answers. */
internal fun grantKey(
    state: State,
    dialog: PluginGrantDialog,
    key: Key,
): List<Cmd> {
    val granted =
        when {
            key.char == "y" -> true
            key.char == "n" || key.code == KeyCode.Named.Esc -> false
            else -> null
        }
    val id = dialog.pluginId
    when (granted) {
        null -> state.modal = Modal.PluginGrant(dialog)
        true -> notice(state, Level.INFO, "granted $id; it will load next session")
        false -> notice(state, Level.INFO, "skipped $id for this session")
    }
    if (granted != null) state.modal = nextGrant(state)
    val decision = GrantDecision(id, dialog.digest, dialog.scope, dialog.capabilities)
    return if (granted == true) listOf(Cmd.PluginGrant(decision)) else emptyList()
}

/** Only the confirmation's `y` removes; `n` or `Esc` cancels. */
internal fun removeKey(
    state: State,
    confirm: Modal.PluginRemove,
    key: Key,
): List<Cmd> =
    when {
        key.char == "y" -> {
            listOf(Cmd.PluginMgmt(PluginMgmtRequest.Remove(confirm.id, confirm.keepData)))
        }

        key.char == "n" || key.code == KeyCode.Named.Esc -> {
            said(state, Level.INFO, "cancelled removing ${confirm.id}")
        }

        else -> {
            emptyList<Cmd>().also { state.modal = confirm }
        }
    }

/**
 * The grant dialog: what wants to load, its description, a project plugin's repository, what it newly asks for and
 * what it no longer does, then the keys. Every manifest string is sanitized: a `plugin.toml` is repository or
 * download content.
 */
internal fun grantLines(
    dialog: PluginGrantDialog,
    glyphs: Glyphs,
    theme: Theme,
): List<Line> {
    val dim = Style(modifiers = setOf(Modifier.DIM))
    val dev = if (dialog.dev) " (dev)" else ""
    val digest = sanitize(dialog.digest.take(DIGEST_SHOWN))
    val head =
        " plugin ${sanitize(dialog.name)} (${sanitize(dialog.pluginId)}) wants to load$dev ${glyphs.sep} digest $digest"
    val out = mutableListOf(Line.styled(head, Style(fg = theme.warn, modifiers = setOf(Modifier.BOLD))))
    if (dialog.dev) out += Line.styled(" linked plugin — asks again only if capabilities widen, not on a rebuild", dim)
    if (dialog.description.isNotEmpty()) out += Line.raw(" ${sanitize(dialog.description)}")
    dialog.repo?.let {
        out += Line.styled(" project plugin ${glyphs.sep} repository ${sanitize(it)}", Style(fg = theme.warn))
    }
    val joined = { caps: List<String> -> caps.joinToString(", ") { sanitize(it) } }
    if (dialog.added.isNotEmpty()) out += Line.raw(" wants: ${joined(dialog.added)}")
    if (dialog.removed.isNotEmpty()) out += Line.styled(" no longer asks for: ${joined(dialog.removed)}", dim)
    out += Line.raw(KEYS)
    return out
}

/** `/plugin remove`'s question, whether the data stays, and the keys. */
internal fun removeLines(
    confirm: Modal.PluginRemove,
    theme: Theme,
): List<Line> {
    val data = if (confirm.keepData) " its stored data is kept (--keep-data)" else " its stored data is deleted too"
    val warn = Style(fg = theme.warn, modifiers = setOf(Modifier.BOLD))
    return listOf(
        Line.styled(" remove plugin ${sanitize(confirm.id)}?", warn),
        Line.styled(data, Style(modifiers = setOf(Modifier.DIM))),
        Line.raw(KEYS),
    )
}

/** A plugin overlay before its first render lands, or once its slot stopped: a line, never a blank screen. */
public fun pluginOverlayPlaceholder(
    id: String,
    theme: Theme,
): Line = Line(listOf(Span(" ${sanitize(id)} …", Style(fg = theme.dim))))

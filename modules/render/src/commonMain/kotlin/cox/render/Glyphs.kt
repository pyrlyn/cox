package cox.render

import cox.protocol.PermissionMode
import cox.sanitize.DisplayWidth
import cox.sanitize.sanitize

/** One symbol the UI prints that is not plain ASCII; [key] is its name under `[tui.icons]`. */
public enum class Glyph(
    public val key: String,
    internal val unicode: String,
    internal val ascii: String,
) {
    /** Prefix of a user message. */
    USER("user", "›", ">"),

    /** Marks an attachment under a user message. */
    ATTACH("attach", "📎", "@"),

    /** Prefix of a tool call header. */
    TOOL("tool", "⚙", "*"),

    /** Prefix of a thinking cell. */
    THINK("think", "∴", ":"),

    /** A tool call that succeeded. */
    OK("ok", "✓", "+"),

    /** A tool call that failed, and an error cell. */
    FAIL("fail", "✗", "x"),

    /** Prefix of a diff header. */
    DIFF("diff", "±", "*"),

    /** Before the branch name in the status line. */
    BRANCH("branch", "⎇", "#"),

    /** The removed-lines sign in `+n −m`. */
    MINUS("minus", "−", "-"),

    /** Before the worktree name in the status line. */
    WORKTREE("worktree", "⧉", "wt"),

    /** Unordered list marker. */
    BULLET("bullet", "•", "-"),

    /** Block quote rail, and a settled tool card's left-edge rail. */
    QUOTE("quote", "│", "|"),

    /** Repeated for a horizontal rule and a table's header rule. */
    RULE("rule", "─", "-"),

    /** Between fields of the status line and the picker rows. */
    SEP("sep", "·", "|"),

    /** The selected row of a picker. */
    CURSOR("cursor", "▸", ">"),

    /** Where typing lands in the approval modal's edit field. */
    CARET("caret", "▏", "_"),

    /** Elision, in folded output and in `thinking…`. */
    ELLIPSIS("ellipsis", "…", "..."),

    /** Brackets a compaction summary. */
    DASH("dash", "—", "-"),

    /** The composer prompt in the default mode. */
    PROMPT("prompt", ">", ">"),

    /** The composer prompt in plan mode. */
    PLAN("plan", "▷", "~"),

    /** The composer prompt in auto mode. */
    AUTO("auto", "»", ">>"),

    /** The composer prompt in bypass mode. */
    BYPASS("bypass", "!", "!"),
}

/**
 * A glyph set: what the terminal can print, decided once at start. The terminal owns the font, so cox owns a set that
 * degrades to ASCII and that a user overrides glyph by glyph (`[tui.icons]`).
 */
public data class Glyphs(
    private val glyphs: Map<Glyph, String>,
    /** Frames of the running-tool spinner, in order. */
    public val spinner: List<String>,
) {
    /** The text of [glyph]. */
    public operator fun get(glyph: Glyph): String = glyphs.getValue(glyph)

    public val user: String get() = this[Glyph.USER]
    public val attach: String get() = this[Glyph.ATTACH]
    public val tool: String get() = this[Glyph.TOOL]
    public val think: String get() = this[Glyph.THINK]
    public val ok: String get() = this[Glyph.OK]
    public val fail: String get() = this[Glyph.FAIL]
    public val diff: String get() = this[Glyph.DIFF]
    public val branch: String get() = this[Glyph.BRANCH]
    public val minus: String get() = this[Glyph.MINUS]
    public val worktree: String get() = this[Glyph.WORKTREE]
    public val bullet: String get() = this[Glyph.BULLET]
    public val quote: String get() = this[Glyph.QUOTE]
    public val rule: String get() = this[Glyph.RULE]
    public val sep: String get() = this[Glyph.SEP]
    public val cursor: String get() = this[Glyph.CURSOR]
    public val caret: String get() = this[Glyph.CARET]
    public val ellipsis: String get() = this[Glyph.ELLIPSIS]
    public val dash: String get() = this[Glyph.DASH]

    /** This set with [glyph] replaced. */
    public fun with(
        glyph: Glyph,
        text: String,
    ): Glyphs = copy(glyphs = glyphs + (glyph to text))

    /** The composer prompt for [mode]. */
    public fun mode(mode: PermissionMode): String =
        when (mode) {
            PermissionMode.DEFAULT -> this[Glyph.PROMPT]
            PermissionMode.PLAN -> this[Glyph.PLAN]
            PermissionMode.AUTO -> this[Glyph.AUTO]
            PermissionMode.BYPASS -> this[Glyph.BYPASS]
        }

    /** Frame [tick] of the spinner. */
    public fun spin(tick: Long): String = spinner.getOrNull((tick % spinner.size).toInt()) ?: "*"

    public companion object {
        /** The default set: one column per glyph except the attachment emoji, in fonts a modern terminal ships. */
        public val UNICODE: Glyphs =
            Glyphs(Glyph.entries.associateWith { it.unicode }, listOf("⠋", "⠙", "⠹", "⠸", "⠼", "⠴", "⠦", "⠧", "⠇", "⠏"))

        /** ASCII only, for a terminal whose font or encoding cannot show [UNICODE]. */
        public val ASCII: Glyphs = Glyphs(Glyph.entries.associateWith { it.ascii }, listOf("|", "/", "-", "\\"))
    }
}

/** Widest glyph an override may be: anything wider would misalign the columns it sits in. */
private const val MAX_GLYPH_COLUMNS = 2

/**
 * `tui.glyphs` ([setting]: `ascii`, `unicode`, or anything else for `auto`) and `[tui.icons]` resolved. `auto` asks
 * [env] (`TERM` and the locale) whether the terminal shows UTF-8. An override is repository input: it is sanitized and
 * taken only when it is at most two columns wide; a rejected one or an unknown key leaves the built-in in place.
 */
public fun resolveGlyphs(
    setting: String,
    icons: Map<String, String>,
    env: (String) -> String?,
    columns: DisplayWidth,
): Glyphs {
    val base =
        when (setting) {
            "ascii" -> Glyphs.ASCII
            "unicode" -> Glyphs.UNICODE
            else -> if (utf8(set(env, "TERM"), locale(env))) Glyphs.UNICODE else Glyphs.ASCII
        }
    return icons.entries.fold(base) { glyphs, (key, raw) ->
        val glyph = Glyph.entries.firstOrNull { it.key == key }
        val clean = sanitize(raw)
        if (glyph != null && clean.isNotEmpty() && columns.of(clean) <= MAX_GLYPH_COLUMNS) {
            glyphs.with(glyph, clean)
        } else {
            glyphs
        }
    }
}

/** [key] from [env], with an empty value read as unset. */
internal fun set(
    env: (String) -> String?,
    key: String,
): String? = env(key)?.takeIf { it.isNotEmpty() }

/** The locale that decides the encoding, in POSIX precedence order. */
private fun locale(env: (String) -> String?): String? = set(env, "LC_ALL") ?: set(env, "LC_CTYPE") ?: set(env, "LANG")

/**
 * Whether the terminal can be expected to show non-ASCII: a UTF-8 locale, or none at all, since every terminal cox
 * targets defaults to UTF-8 and only a locale that names another encoding is evidence against it.
 */
internal fun utf8(
    term: String?,
    locale: String?,
): Boolean {
    val upper = locale?.uppercase()
    return term != "dumb" && (upper == null || "UTF-8" in upper || "UTF8" in upper)
}

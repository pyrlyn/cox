package cox.tui

import cox.render.BuiltInThemes
import cox.render.SyntaxTheme
import cox.render.ThemeFile
import cox.render.resolveDepth
import cox.render.resolveGlyphs
import cox.render.resolveTheme
import cox.render.shouldQueryBackground
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * The `[tui]` keys the terminal UI reads at start, from the effective config tree. A value of the wrong type keeps its
 * default: the config layer has already validated the tree, so this only guards against a hand-built one.
 */
public data class TuiSettings(
    val vim: Boolean = false,
    val theme: String = "auto",
    val showThinking: String = "collapsed",
    val mouse: Boolean = true,
    val glyphs: String = "auto",
    val icons: Map<String, String> = emptyMap(),
    val color: String = "auto",
    val git: Boolean = true,
    val motion: String = "full",
    val caps: Map<String, Boolean> = emptyMap(),
    /** `tui.screen_reader`: the plain surface runs instead of this UI. */
    val screenReader: Boolean = false,
) {
    /**
     * [state] dressed as these settings say, reading the terminal's environment through [env]; [backgroundDark] is
     * the one OSC 11 answer `auto` uses, `null` when nobody asked. [catalog] is what a theme name may name, the
     * built-ins and the user's files; `/theme` lists it. Returns what the user should be told, such as an unknown
     * theme name.
     */
    public fun apply(
        state: State,
        env: (String) -> String?,
        backgroundDark: Boolean?,
        catalog: List<Pair<String, ThemeFile>> = BuiltInThemes.all(),
    ): List<String> {
        val resolved = resolveTheme(theme, backgroundDark, catalog)
        state.themes = catalog
        state.themeRows = catalog.map { it.first }
        state.dark = resolved.dark
        state.theme = resolved.theme
        // Code is highlighted for the background the theme resolved to, as the archive's `state.dark` chose it.
        state.syntax = SyntaxTheme.pick(resolved.dark, resolved.syntax.orEmpty())
        state.glyphs = resolveGlyphs(glyphs, icons, env, state.columns)
        state.depth = resolveDepth(color, env)
        state.showThinking = showThinking == "full"
        state.still = motion == "reduced"
        state.composer.setVim(vim)
        return listOfNotNull(resolved.warning)
    }

    /**
     * Whether to ask the terminal for its background (OSC 11): only a theme that is not plainly `light` or `dark` can
     * follow it, as the archive asked, and never inside tmux, which does not forward the question reliably.
     */
    public fun asksBackground(env: (String) -> String?): Boolean =
        theme != LIGHT && theme != DARK && shouldQueryBackground(env)

    public companion object {
        private const val LIGHT = "light"
        private const val DARK = "dark"

        /** The settings in [tui], the tree's `tui` table, or the defaults where it has none. */
        public fun of(tui: JsonElement?): TuiSettings {
            val table = tui as? JsonObject ?: return TuiSettings()
            val d = TuiSettings()
            return TuiSettings(
                vim = table.flag("vim") ?: d.vim,
                theme = table.text("theme") ?: d.theme,
                showThinking = table.text("show_thinking") ?: d.showThinking,
                mouse = table.flag("mouse") ?: d.mouse,
                glyphs = table.text("glyphs") ?: d.glyphs,
                icons = table.map("icons") { (it as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content },
                color = table.text("color") ?: d.color,
                git = table.flag("git") ?: d.git,
                motion = table.text("motion") ?: d.motion,
                caps = table.map("caps") { (it as? JsonPrimitive)?.booleanOrNull },
                screenReader = table.flag("screen_reader") ?: d.screenReader,
            )
        }

        private fun JsonObject.flag(key: String): Boolean? = (get(key) as? JsonPrimitive)?.booleanOrNull

        private fun JsonObject.text(key: String): String? =
            (get(key) as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content

        private fun <T : Any> JsonObject.map(
            key: String,
            value: (JsonElement) -> T?,
        ): Map<String, T> =
            (get(key) as? JsonObject)
                ?.mapNotNull { (k, v) -> value(v)?.let { k to it } }
                ?.toMap()
                .orEmpty()
    }
}

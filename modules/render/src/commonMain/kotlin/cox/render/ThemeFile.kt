package cox.render

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** A theme file whose TOML does not parse, or an edit a theme file cannot take. */
public class ThemeFileException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/**
 * A parsed theme: `~/.cox/themes/<name>.toml` or a built-in. [dark] and [light] are the truecolor overlays its
 * `[tokens]` give each background (a token left out keeps the ANSI-16 default), [syntax] the highlighting theme it
 * names, and [variant] the background it pins itself to (true for dark), or null to follow the terminal's.
 */
public data class ThemeFile(
    public val dark: Map<ThemeToken, Color> = emptyMap(),
    public val light: Map<ThemeToken, Color> = emptyMap(),
    public val syntax: String? = null,
    public val variant: Boolean? = null,
) {
    /** The theme this file gives a [dark] or light background: the ANSI-16 baseline under that half of `[tokens]`. */
    public fun theme(dark: Boolean): Theme = if (dark) Theme.dark().with(this.dark) else Theme.light().with(light)

    public companion object {
        /**
         * The file from its parsed tree. A theme file is untrusted input: a token missing `dark` or `light`, an
         * unknown token and a colour [parseColor] does not read are each skipped; only bad TOML fails the file.
         */
        public fun of(tree: JsonObject): ThemeFile {
            val tokens = tree["tokens"] as? JsonObject ?: JsonObject(emptyMap())
            return ThemeFile(
                dark = overrides(tokens, "dark"),
                light = overrides(tokens, "light"),
                syntax = tree.string("syntax"),
                variant =
                    when (tree.string("variant")) {
                        "dark" -> true
                        "light" -> false
                        else -> null
                    },
            )
        }

        private fun overrides(
            tokens: JsonObject,
            half: String,
        ): Map<ThemeToken, Color> =
            tokens.entries
                .mapNotNull { (key, spec) ->
                    val token = ThemeToken.of(key) ?: return@mapNotNull null
                    val color = (spec as? JsonObject)?.string(half)?.let(::parseColor) ?: return@mapNotNull null
                    token to color
                }.toMap()

        private fun JsonObject.string(key: String): String? =
            (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
    }
}

/** What `tui.theme` decided: the colours, whether the background is dark, the syntax theme named, and a warning. */
public data class ResolvedTheme(
    public val dark: Boolean,
    public val theme: Theme,
    public val syntax: String? = null,
    public val warning: String? = null,
)

/**
 * `tui.theme` resolved. `light` and `dark` are an explicit choice and never ask the terminal; `auto` and a name in
 * [catalog] reuse [backgroundDark], the caller's one OSC 11 read. An unknown name warns and falls back to dark.
 */
public fun resolveTheme(
    name: String,
    backgroundDark: Boolean?,
    catalog: List<Pair<String, ThemeFile>>,
): ResolvedTheme =
    when (name) {
        "light" -> {
            ResolvedTheme(dark = false, theme = Theme.light())
        }

        "dark" -> {
            ResolvedTheme(dark = true, theme = Theme.dark())
        }

        "auto" -> {
            (backgroundDark ?: true).let { ResolvedTheme(it, if (it) Theme.dark() else Theme.light()) }
        }

        else -> {
            val file = catalog.firstOrNull { it.first == name }?.second
            if (file == null) {
                ResolvedTheme(true, Theme.dark(), warning = "unknown tui.theme \"$name\"; using the default")
            } else {
                val dark = file.variant ?: backgroundDark ?: true
                ResolvedTheme(dark, file.theme(dark), file.syntax)
            }
        }
    }

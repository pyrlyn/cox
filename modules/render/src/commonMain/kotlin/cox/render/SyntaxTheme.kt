package cox.render

/**
 * The colours highlighted code takes: base16-ocean, the archive's default syntect theme, in its dark and light
 * variants. [id] is the name `tui.syntax_theme` and a theme file's `syntax` key use.
 */
public enum class SyntaxTheme(
    public val id: String,
    private val foreground: Color.Rgb,
    private val comment: Color.Rgb,
) {
    DARK("base16-ocean.dark", rgb("#c0c5ce"), rgb("#65737e")),
    LIGHT("base16-ocean.light", rgb("#4f5b66"), rgb("#a7adba")),
    ;

    /**
     * The colour of a run [capture] names: its most specific known name (`function.method` falls back to
     * `function`), and the foreground for a run no capture names.
     */
    public fun color(capture: String?): Color.Rgb {
        var name = capture.orEmpty()
        while (name.isNotEmpty() && name !in ROLES) name = name.substringBeforeLast('.', "")
        return when (val role = ROLES[name] ?: Role.FOREGROUND) {
            Role.FOREGROUND -> foreground
            Role.COMMENT -> comment
            else -> HUES.getValue(role)
        }
    }

    public companion object {
        /**
         * `tui.syntax_theme` when it names a theme, otherwise the one for the background: dark unless [dark] is
         * false.
         */
        public fun pick(
            dark: Boolean,
            chosen: String,
        ): SyntaxTheme = entries.firstOrNull { it.id == chosen } ?: if (dark) DARK else LIGHT
    }
}

/** base16's slots. */
private enum class Role { FOREGROUND, COMMENT, RED, ORANGE, YELLOW, GREEN, CYAN, BLUE, PURPLE, BROWN }

// The hues are the same in both variants; only the foreground and comment greys move.
private val HUES: Map<Role, Color.Rgb> =
    mapOf(
        Role.RED to rgb("#bf616a"),
        Role.ORANGE to rgb("#d08770"),
        Role.YELLOW to rgb("#ebcb8b"),
        Role.GREEN to rgb("#a3be8c"),
        Role.CYAN to rgb("#96b5b4"),
        Role.BLUE to rgb("#8fa1b3"),
        Role.PURPLE to rgb("#b48ead"),
        Role.BROWN to rgb("#ab7967"),
    )

// tree-sitter capture names onto base16's slots, as base16 themes colour the TextMate scopes they correspond to.
private val ROLES: Map<String, Role> =
    mapOf(
        "comment" to Role.COMMENT,
        "keyword" to Role.PURPLE,
        "conditional" to Role.PURPLE,
        "repeat" to Role.PURPLE,
        "include" to Role.PURPLE,
        "exception" to Role.PURPLE,
        "storageclass" to Role.PURPLE,
        "operator" to Role.FOREGROUND,
        "punctuation" to Role.FOREGROUND,
        "string" to Role.GREEN,
        "character" to Role.GREEN,
        "string.escape" to Role.CYAN,
        "string.regex" to Role.CYAN,
        "string.regexp" to Role.CYAN,
        "string.special" to Role.CYAN,
        "escape" to Role.CYAN,
        "number" to Role.ORANGE,
        "float" to Role.ORANGE,
        "boolean" to Role.ORANGE,
        "constant" to Role.ORANGE,
        "attribute" to Role.ORANGE,
        "function" to Role.BLUE,
        "method" to Role.BLUE,
        "type" to Role.YELLOW,
        "constructor" to Role.YELLOW,
        "label" to Role.YELLOW,
        "namespace" to Role.YELLOW,
        "module" to Role.YELLOW,
        "tag" to Role.RED,
        "variable.builtin" to Role.RED,
        "variable.parameter" to Role.RED,
        "property" to Role.RED,
        "embedded" to Role.BROWN,
        "variable" to Role.FOREGROUND,
    )

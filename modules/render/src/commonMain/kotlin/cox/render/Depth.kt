package cox.render

/** What colour the terminal in front of us can show. */
public enum class Depth {
    /** `NO_COLOR`: modifiers only, every colour the terminal's own. */
    NONE,

    /** The eight ANSI colours and their bright forms. */
    ANSI16,

    /** The xterm 256-colour palette. */
    ANSI256,

    /** 24-bit colour. */
    TRUE,
    ;

    /** [color] as this terminal can show it. */
    public fun map(color: Color): Color =
        when {
            this == TRUE -> color
            this == NONE -> Color.Reset
            color !is Color.Rgb -> color
            this == ANSI256 -> Color.Indexed(cube(color))
            else -> nearest16(color)
        }

    /** [style] with both colours mapped, modifiers kept: `NO_COLOR` asks for no colour, not for no bold. */
    public fun map(style: Style): Style = style.copy(fg = style.fg?.let(::map), bg = style.bg?.let(::map))
}

/**
 * `tui.color` ([setting]: `none`, `16`, `256`, `true`, or anything else for `auto`). `auto` reads [env]
 * conservatively: 24-bit only when the terminal says so, because guessing high prints garbage where guessing low
 * prints a nearby colour. `NO_COLOR` (any non-empty value) and `TERM=dumb` win.
 */
public fun resolveDepth(
    setting: String,
    env: (String) -> String?,
): Depth =
    when (setting) {
        "none" -> Depth.NONE
        "16" -> Depth.ANSI16
        "256" -> Depth.ANSI256
        "true" -> Depth.TRUE
        else -> depthFromEnv(set(env, "NO_COLOR"), set(env, "COLORTERM"), set(env, "TERM"))
    }

internal fun depthFromEnv(
    noColor: String?,
    colorTerm: String?,
    term: String?,
): Depth =
    when {
        noColor != null || term == "dumb" -> Depth.NONE

        colorTerm != null && ("truecolor" in colorTerm || "24bit" in colorTerm) -> Depth.TRUE

        // No TERM at all: the 256-colour cube is safe on anything that can draw the UI in the first place.
        term == null || "256" in term || "direct" in term -> Depth.ANSI256

        else -> Depth.ANSI16
    }

private const val GREY_SPREAD = 8
private const val GREY_FIRST_LEVEL = 8
private const val GREY_STEP = 10
private const val GREY_RAMP = 232
private const val GREY_LAST = 23
private const val GREY_TOP_LEVEL = 238
private const val BLACK_INDEX = 16
private const val WHITE_INDEX = 231
private const val CUBE_START = 16
private const val HALF_CHANNEL = MAX_CHANNEL / 2
private const val CUBE_STEPS = 5
private const val CUBE_ROW = 36
private const val CUBE_COLUMN = 6

/** The xterm index for [rgb]: the 24-step grey ramp when the channels agree, the 6×6×6 cube otherwise. */
internal fun cube(rgb: Color.Rgb): Int {
    val max = maxOf(rgb.r, rgb.g, rgb.b)
    val min = minOf(rgb.r, rgb.g, rgb.b)
    if (max - min < GREY_SPREAD) {
        return when {
            max < GREY_FIRST_LEVEL -> BLACK_INDEX
            max >= GREY_TOP_LEVEL -> WHITE_INDEX
            else -> GREY_RAMP + minOf((max - GREY_FIRST_LEVEL) / GREY_STEP, GREY_LAST)
        }
    }

    fun step(v: Int) = (v * CUBE_STEPS + HALF_CHANNEL) / MAX_CHANNEL
    return CUBE_START + CUBE_ROW * step(rgb.r) + CUBE_COLUMN * step(rgb.g) + step(rgb.b)
}

private const val BLACK_BELOW = 64
private const val BRIGHT_FROM = 192
private const val RED_BIT = 4
private const val GREEN_BIT = 2

// Indexed by which channels carry the colour (red 4, green 2, blue 1); white and grey stand in for all three.
private val HUES =
    listOf(
        AnsiColor.DARK_GRAY,
        AnsiColor.BLUE,
        AnsiColor.GREEN,
        AnsiColor.CYAN,
        AnsiColor.RED,
        AnsiColor.MAGENTA,
        AnsiColor.YELLOW,
        AnsiColor.GRAY,
    )
private val BRIGHT_HUES =
    listOf(
        AnsiColor.DARK_GRAY,
        AnsiColor.LIGHT_BLUE,
        AnsiColor.LIGHT_GREEN,
        AnsiColor.LIGHT_CYAN,
        AnsiColor.LIGHT_RED,
        AnsiColor.LIGHT_MAGENTA,
        AnsiColor.LIGHT_YELLOW,
        AnsiColor.WHITE,
    )

/** The nearest ANSI colour: which channels carry most of the colour picks the hue, the brightest the bright form. */
internal fun nearest16(rgb: Color.Rgb): Color {
    val max = maxOf(rgb.r, rgb.g, rgb.b)
    if (max < BLACK_BELOW) return AnsiColor.BLACK

    // A channel carries the colour when it is at least half the brightest one.
    fun on(v: Int) = v >= max - v
    val index = (if (on(rgb.r)) RED_BIT else 0) + (if (on(rgb.g)) GREEN_BIT else 0) + (if (on(rgb.b)) 1 else 0)
    return (if (max >= BRIGHT_FROM) BRIGHT_HUES else HUES)[index]
}

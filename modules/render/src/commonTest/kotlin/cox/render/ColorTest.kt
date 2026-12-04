package cox.render

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ColorTest {
    private fun env(vararg pairs: Pair<String, String>): (String) -> String? = pairs.toMap()::get

    @Test
    fun noColorBeatsEveryOtherSignal() {
        assertEquals(Depth.NONE, depthFromEnv("1", "truecolor", "xterm-256color"))
        assertEquals(Depth.NONE, depthFromEnv(null, null, "dumb"))
        assertEquals(Depth.NONE, resolveDepth("auto", env("NO_COLOR" to "1", "COLORTERM" to "truecolor")))
    }

    @Test
    fun truecolorIsClaimedOnlyWhenTheTerminalSaysSo() {
        assertEquals(Depth.TRUE, depthFromEnv(null, "truecolor", "xterm-256color"))
        assertEquals(Depth.ANSI256, depthFromEnv(null, null, "xterm-256color"))
        assertEquals(Depth.ANSI16, depthFromEnv(null, null, "vt100"))
    }

    @Test
    fun anExplicitSettingIgnoresTheEnvironment() {
        assertEquals(Depth.ANSI16, resolveDepth("16", env("COLORTERM" to "truecolor")))
        assertEquals(Depth.TRUE, resolveDepth("true", env("NO_COLOR" to "1")))
        // An empty NO_COLOR is unset, as the convention says.
        assertEquals(Depth.TRUE, resolveDepth("auto", env("NO_COLOR" to "", "COLORTERM" to "24bit")))
    }

    @Test
    fun rgbMapsIntoTheCubeAndOntoANamedColour() {
        assertEquals(Color.Indexed(196), Depth.ANSI256.map(Color.Rgb(255, 0, 0)))
        assertEquals(Color.Indexed(16), Depth.ANSI256.map(Color.Rgb(0, 0, 0)))
        assertEquals(AnsiColor.CYAN, Depth.ANSI256.map(AnsiColor.CYAN))
        assertEquals(AnsiColor.LIGHT_RED, Depth.ANSI16.map(Color.Rgb(200, 30, 30)))
        assertEquals(AnsiColor.RED, Depth.ANSI16.map(Color.Rgb(120, 20, 20)))
        assertEquals(AnsiColor.BLACK, Depth.ANSI16.map(Color.Rgb(20, 20, 20)))
        assertEquals(Color.Reset, Depth.NONE.map(AnsiColor.RED))
    }

    @Test
    fun noColorKeepsModifiers() {
        val style = Style(fg = AnsiColor.RED, modifiers = setOf(Modifier.BOLD))
        assertEquals(Style(fg = Color.Reset, modifiers = setOf(Modifier.BOLD)), Depth.NONE.map(style))
    }

    @Test
    fun aGreyBecomesAGreyNotACubeCorner() {
        assertTrue(cube(Color.Rgb(128, 128, 128)) in 232..255)
    }

    @Test
    fun luminanceThresholdMapsKnownBackgrounds() {
        val cases =
            listOf(
                Triple("xterm default (black)", Color.Rgb(0x00, 0x00, 0x00), true),
                Triple("Solarized Dark", Color.Rgb(0x00, 0x2b, 0x36), true),
                Triple("Solarized Light", Color.Rgb(0xfd, 0xf6, 0xe3), false),
                Triple("Dracula", Color.Rgb(0x28, 0x2a, 0x36), true),
                Triple("Gruvbox Dark", Color.Rgb(0x28, 0x28, 0x28), true),
                Triple("Gruvbox Light", Color.Rgb(0xfb, 0xf1, 0xc7), false),
                Triple("One Dark", Color.Rgb(0x28, 0x2c, 0x34), true),
                Triple("Terminal.app Basic (white)", Color.Rgb(0xff, 0xff, 0xff), false),
            )
        for ((name, rgb, dark) in cases) assertEquals(dark, isDark(rgb), name)
    }

    @Test
    fun tmuxSkipsTheQuery() {
        assertFalse(shouldQueryBackground(env("TMUX" to "/tmp/tmux-1000/default,1234,0")))
        assertTrue(shouldQueryBackground(env()))
    }

    @Test
    fun aBackgroundReplyReadsFourAndTwoDigitChannels() {
        assertEquals(Color.Rgb(0xfd, 0xf6, 0xe3), parseBackgroundReply("\u001b]11;rgb:fdfd/f6f6/e3e3\u001b\\"))
        assertEquals(Color.Rgb(0x28, 0x2a, 0x36), parseBackgroundReply("\u001b]11;rgb:28/2a/36\u0007"))
        assertNull(parseBackgroundReply("garbage"))
    }
}

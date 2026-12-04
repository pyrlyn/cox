package cox.tui

import cox.render.Depth
import cox.render.Glyphs
import cox.render.Theme
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TuiSettingsTest {
    private val env = mapOf("TERM" to "xterm-256color", "LANG" to "en_US.UTF-8")::get

    @Test
    fun theDefaultsOfTheConfigFileHoldWithoutATable() {
        assertEquals(TuiSettings(), TuiSettings.of(null))
        assertEquals(TuiSettings(), TuiSettings.of(Json.parseToJsonElement("[1]")))
    }

    @Test
    fun theKeysTheTuiReadsAreTakenAndAWrongTypeKeepsItsDefault() {
        val tui =
            Json.parseToJsonElement(
                """{"vim":true,"theme":"light","show_thinking":"full","mouse":"yes","glyphs":"ascii",""" +
                    """"color":"256","git":false,"motion":"reduced","caps":{"osc8":true,"bad":1},""" +
                    """"icons":{"branch":"b","n":2},"screen_reader":true}""",
            )
        val settings = TuiSettings.of(tui)
        assertEquals(
            TuiSettings(
                vim = true,
                theme = "light",
                showThinking = "full",
                mouse = true,
                glyphs = "ascii",
                icons = mapOf("branch" to "b"),
                color = "256",
                git = false,
                motion = "reduced",
                caps = mapOf("osc8" to true),
                screenReader = true,
            ),
            settings,
        )
        val state = fresh()
        assertEquals(emptyList(), settings.apply(state, env, backgroundDark = null))
        assertEquals(Theme.light(), state.theme)
        assertEquals(Depth.ANSI256, state.depth)
        assertEquals("b", state.glyphs.branch)
        assertTrue(state.showThinking && state.still && state.composer.vimMode != null)
        assertEquals(Glyphs.ASCII.sep, state.glyphs.sep)
    }

    @Test
    fun anUnknownThemeWarnsAndFallsBackToDark() {
        val state = fresh()
        val said = TuiSettings(theme = "nope").apply(state, env, backgroundDark = false)
        assertEquals(Theme.dark(), state.theme)
        assertTrue(said.single().contains("nope"), "$said")
    }
}

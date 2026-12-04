package cox.tui

import kotlin.test.Test

/**
 * The rewind timeline on the whole screen: the newest-first turn list as the band above the composer. Only the status
 * row differs, keeping the segments the archive's byte count dropped.
 */
class RewindScreenTest {
    @Test
    fun screenRewindTimeline() {
        val state = screenshotScene()
        rewindTurn(state, 1, "add the cache column", CACHE_FILES)
        rewindTurn(state, 2, "snapshot the status line", 0)
        typeLine(state, "/rewind")
        assertFixtureCorrected("screens/screenshots__screen_rewind_timeline.snap", shot(state))
    }

    private companion object {
        const val CACHE_FILES = 3
    }
}

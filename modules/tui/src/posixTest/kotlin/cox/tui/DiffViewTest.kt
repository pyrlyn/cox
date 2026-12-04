package cox.tui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The `Ctrl+G` view as the archive's diff tests and screenshots drew it: per-file blocks, stacked or side by side. The
 * stacked frames differ only in the status row, which keeps the segments the archive's byte count dropped.
 */
class DiffViewTest {
    private fun itFixture(name: String) = "it/it__diff__$name.snap"

    private fun screens(name: String) = "screens/screenshots__screen_$name.snap"

    private fun frame(
        state: State,
        width: Int,
        height: Int,
    ) = BufferSnapshots.plain(View.render(state, width, height))

    /** The archive's `diff_view(width)`: `Ctrl+G`, then the answer, drawn [width] columns by [FRAME_ROWS]. */
    private fun wideView(width: Int): String {
        val state = scene()
        ctrlG(state)
        update(state, Msg.Diff(DiffPatches.WIDE))
        return frame(state, width, FRAME_ROWS)
    }

    @Test
    fun diffViewShowsATwoFilePatchAsTwoHeadedBlocks() {
        val state = scene()
        assertEquals(listOf<Cmd>(Cmd.Fetch(Ask.GitDiff)), ctrlG(state))
        assertNull(state.modal, "the view waits for the answer")
        update(state, Msg.Diff(DiffPatches.TWO_FILES))
        val drawn = frame(state, NARROW, TALL)
        assertFixtureCorrected(itFixture("diff_view_shows_a_two_file_patch_as_two_headed_blocks"), drawn)
        // A second Ctrl+G while the view is open closes it instead of asking.
        assertEquals(emptyList(), ctrlG(state))
        assertNull(state.modal)
    }

    @Test
    fun sideBySideAt140Columns() {
        assertFixture(itFixture("side_by_side_at_140_columns"), wideView(WIDE))
    }

    @Test
    fun stackedAt80Columns() {
        assertFixtureCorrected(itFixture("stacked_at_80_columns"), wideView(STACKED))
    }

    @Test
    fun screenGitDiffView() {
        val state = screenshotScene()
        ctrlG(state)
        update(state, Msg.Diff(DiffPatches.SCREENSHOT))
        assertFixtureCorrected(screens("git_diff_view"), shot(state))
    }

    @Test
    fun screenDiffViewSideBySideOnAWideTerminal() {
        val state = screenshotScene()
        ctrlG(state)
        update(state, Msg.Diff(DiffPatches.WIDE))
        assertFixture(screens("diff_view_side_by_side_on_a_wide_terminal"), shot(state, WIDE))
    }

    private companion object {
        const val NARROW = 60
        const val TALL = 18
        const val FRAME_ROWS = 14
        const val STACKED = 80
        const val WIDE = 140
    }
}

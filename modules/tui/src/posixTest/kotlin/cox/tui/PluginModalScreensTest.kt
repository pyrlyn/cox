package cox.tui

import cox.protocol.GrantScope
import cox.render.Glyphs
import cox.render.Theme
import kotlin.test.Test
import kotlin.test.assertTrue

/** The width the archive's modal unit tests drew at. */
private const val MODAL_WIDTH = 72

/** The archive's plugin management snapshots: the grant and remove modals and the `/plugin new` picker. */
class PluginModalScreensTest {
    private fun lines(lines: List<cox.render.Line>) =
        BufferSnapshots.plain(Paint(scene().depth).rows(lines, MODAL_WIDTH))

    private fun grantText(dialog: PluginGrantDialog) = lines(grantLines(dialog, Glyphs.UNICODE, Theme.dark()))

    @Test
    fun newPluginGrantSnapshot() {
        val text = grantText(grant(listOf("kv", "net:api.github.com"), emptyList()))
        assertFixture(unit("modal__tests__new_plugin_grant_snapshot"), text)
    }

    @Test
    fun widenedPluginGrantShowsTheDiff() {
        val text = grantText(grant(listOf("model:code"), listOf("model:cheap")))
        assertFixture(unit("modal__tests__widened_plugin_grant_shows_the_diff"), text)
    }

    @Test
    fun projectPluginGrantShowsItsRepository() {
        val dialog = grant(listOf("fs.write:\$WORKSPACE"), emptyList(), "/home/user/repo")
        assertFixture(
            unit("modal__tests__project_plugin_grant_shows_its_repository"),
            grantText(dialog),
        )
    }

    /** A `plugin.toml` is untrusted: its description never carries an escape or a bidi override to the terminal. */
    @Test
    fun theGrantDialogSanitizesTheDescriptionAndMarksALinkedPlugin() {
        val dialog =
            grant(listOf("kv"), emptyList()).copy(description = "\u001b[31mred\u001b[0m ‮evil‬", dev = true)
        val text = grantText(dialog)
        assertTrue('\u001b' !in text && '‮' !in text && "red evil" in text, text)
        assertTrue("(dev)" in text && "linked plugin" in text, text)
    }

    @Test
    fun pluginRemoveConfirmSnapshot() {
        val text = lines(removeLines(Modal.PluginRemove("git-glance", false), Theme.dark()))
        assertFixture(unit("modal__tests__plugin_remove_confirm_snapshot"), text)
        val kept = lines(removeLines(Modal.PluginRemove("git-glance", true), Theme.dark()))
        assertTrue("--keep-data" in kept, kept)
    }

    @Test
    fun pickerPluginLangSnapshot() {
        val picker = Picker(PickerKind.PluginLang, PLUGIN_LANGS)
        val rows = Paint(scene().depth).rows(picker.lines(Glyphs.UNICODE, Theme.dark()), PICKER_WIDTH)
        val text = BufferSnapshots.plain(rows)
        assertFixture(unit("picker__tests__picker_plugin_lang_snapshot"), text)
    }

    private fun grant(
        added: List<String>,
        removed: List<String>,
        repo: String? = null,
    ) = PluginGrantDialog(
        pluginId = "git-glance",
        digest = "a".repeat(DIGEST_LENGTH),
        scope = repo?.let(GrantScope::Project) ?: GrantScope.User,
        capabilities = added,
        name = "Git Glance",
        description = "Shows a one-line git summary in the status bar",
        added = added,
        removed = removed,
        repo = repo,
    )

    private companion object {
        const val DIGEST_LENGTH = 64

        /** The archive's picker tests drew 40 columns wide. */
        const val PICKER_WIDTH = 40
    }
}

package cox.cli

import cox.config.ConfigException
import cox.config.setConfigValue
import cox.config.userConfigPath
import cox.protocol.Event
import cox.protocol.Level
import cox.render.ThemeFileException
import cox.render.saveThemeFile
import cox.tui.Ask
import cox.tui.Cmd
import cox.tui.Msg
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.launch
import kotlinx.io.IOException
import kotlinx.io.files.Path

/**
 * What the state asks the runtime to fetch, answered off the loop's thread: git in the session's folder [cwd], theme
 * files and the user's config under the cox [home].
 */
internal class TuiFetch(
    private val cwd: String,
    private val home: Path,
) {
    /**
     * Answers [ask] through [inbox]. The status line command is not run yet, so its row stays blank, as a command that
     * printed nothing; a rollout is never asked, since nothing lists the sibling sessions yet.
     */
    fun fetch(
        ask: Ask,
        work: CoroutineScope,
        inbox: SendChannel<Msg>,
    ) {
        when (ask) {
            Ask.GitDiff -> {
                work.launch { inbox.send(Msg.Diff(gitDiff(cwd))) }
            }

            is Ask.SaveTheme -> {
                work.launch(Dispatchers.IO) { saveTheme(ask).forEach { inbox.send(it) } }
            }

            else -> {}
        }
    }

    /** A `/theme` choice written to the user's config as `cox config set` writes it; what went wrong, if anything. */
    fun persist(cmd: Cmd.PersistConfig): String? =
        try {
            setConfigValue(userConfigPath(home), cmd.key, cmd.value)
            null
        } catch (e: ConfigException) {
            "could not keep ${cmd.key}: ${e.message}"
        } catch (e: IOException) {
            "could not keep ${cmd.key}: ${e.message}"
        }

    /**
     * The theme editor's save: the file under `<home>/themes`, then `tui.theme` set to it in the user's config, so the
     * next session opens with it. Neither failure is fatal: a refused name or a failed write is a warning and the
     * theme drawn before stays; a config that cannot take the name keeps the saved file and says so.
     */
    fun saveTheme(ask: Ask.SaveTheme): List<Msg> {
        val file =
            try {
                saveThemeFile(Path(home, "themes"), ask.stem, ask.dark, ask.tokens)
            } catch (e: ThemeFileException) {
                return listOf(warn("theme \"${ask.stem}\" not saved: ${e.message}"))
            }
        val persisted =
            try {
                setConfigValue(userConfigPath(home), "tui.theme", ask.stem)
                null
            } catch (e: ConfigException) {
                warn("theme \"${ask.stem}\" saved but not selected for the next session: ${e.message}")
            }
        return listOfNotNull(Msg.ThemeSaved(ask.stem, file), persisted)
    }

    private fun warn(text: String): Msg = Msg.Session(Event.Notice(Level.WARN, text))
}

package cox.cli

import cox.config.ConfigException
import cox.config.setConfigValue
import cox.config.userConfigPath
import cox.protocol.Event
import cox.protocol.Level
import cox.protocol.SessionId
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
 * files and the user's config under the cox [home], and a sibling session's events from [rollouts].
 */
internal class TuiFetch(
    private val cwd: String,
    private val home: Path,
    private val rollouts: suspend (SessionId) -> List<Event>,
) {
    /**
     * Answers [ask] through [inbox]. The status line command is not run yet, so its row stays blank, as a command that
     * printed nothing.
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

            // A rollout that cannot be read answers empty, as the archive did, so the overlay still opens.
            is Ask.Rollout -> {
                work.launch(Dispatchers.IO) { inbox.send(Msg.Rollout(rollouts(ask.session))) }
            }

            else -> {}
        }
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
        val unkept = configSet("tui.theme", ask.stem)
        val persisted = unkept?.let { warn("theme \"${ask.stem}\" saved but not selected for the next session: $it") }
        return listOfNotNull(Msg.ThemeSaved(ask.stem, file), persisted)
    }

    /** A `/theme` choice kept in the user's config; a failure is a warning, the choice stays drawn. */
    fun persist(
        cmd: Cmd.PersistConfig,
        work: CoroutineScope,
        inbox: SendChannel<Msg>,
    ) {
        work.launch(Dispatchers.IO) {
            configSet(cmd.key, cmd.value)?.let { inbox.send(warn("could not keep ${cmd.key}: $it")) }
        }
    }

    /** [key] set in the user's config as `cox config set` sets it; why it could not be, if it could not. */
    private fun configSet(
        key: String,
        value: String,
    ): String? =
        try {
            setConfigValue(userConfigPath(home), key, value)
            null
        } catch (e: ConfigException) {
            e.message.orEmpty()
        } catch (e: IOException) {
            e.message.orEmpty()
        }

    private fun warn(text: String): Msg = Msg.Session(Event.Notice(Level.WARN, text))
}

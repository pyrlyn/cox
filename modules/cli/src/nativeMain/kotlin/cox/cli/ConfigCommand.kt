package cox.cli

import cli.Matches
import cox.config.LoadedConfig
import cox.config.setConfigValue
import cox.config.showLines
import cox.config.userConfigPath
import cox.config.valueOf
import kotlinx.io.files.Path

/**
 * `cox config show [--sources] | get <key> | set <key> <value> | path`. The user file is the one under the home
 * this line runs with, so `--home` and `COX_HOME` move it together with the store.
 */
internal fun configAction(
    name: String,
    matches: Matches,
    loaded: LoadedConfig,
    home: Path,
    console: Console,
): Int {
    when (name) {
        "show" -> {
            loaded.showLines(matches.flag("sources")).forEach(console::out)
        }

        "get" -> {
            val key = checkNotNull(matches.value("key"))
            console.out(loaded.valueOf(key) ?: return fail("no such config key: $key", console))
        }

        "set" -> {
            val path = userConfigPath(home)
            setConfigValue(path, checkNotNull(matches.value("key")), checkNotNull(matches.value("value")))
            console.out(path.toString())
        }

        else -> {
            console.out(userConfigPath(home).toString())
        }
    }
    return EXIT_OK
}

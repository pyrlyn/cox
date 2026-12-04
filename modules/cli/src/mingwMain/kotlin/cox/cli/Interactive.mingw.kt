package cox.cli

import cli.Matches
import cox.config.LoadedConfig

internal actual suspend fun interactive(
    matches: Matches,
    loaded: LoadedConfig,
    place: RunPlace,
): Int = fail("the interactive terminal UI is not built yet; use `cox run -p`", place.host.console)

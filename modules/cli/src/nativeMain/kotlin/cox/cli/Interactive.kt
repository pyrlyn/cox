package cox.cli

import cli.Matches
import cox.config.LoadedConfig

/**
 * A bare `cox`: the terminal UI on a session built like `cox run`'s, with the line's first prompt and `--resume` or
 * `--continue`. The UI draws through tessera, which has no Windows target yet.
 */
internal expect suspend fun interactive(
    matches: Matches,
    loaded: LoadedConfig,
    place: RunPlace,
): Int

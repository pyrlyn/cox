package cox.cli

import cox.config.LoadedConfig

internal actual fun systemTty(): TtyProbe = TtyProbe { null }

internal actual fun terminalUiRows(
    loaded: LoadedConfig,
    place: RunPlace,
): TerminalUiRows = TerminalUiRows(emptyList(), null)

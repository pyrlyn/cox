package cox.cli

/** The terminal the line runs in, as [Devices] reaches it; a test's answers nothing and reads a pipe. */
internal class TerminalDevices(
    /** Asks the terminal what `doctor` reports; the binary's asks its own tty. */
    val tty: TtyProbe = TtyProbe { null },
    /** The terminal the plain surface reads; a test's is a pipe unless it scripts one. */
    val keyboard: Keyboard = Keyboard.PIPE,
)

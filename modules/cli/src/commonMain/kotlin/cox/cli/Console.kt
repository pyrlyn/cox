package cox.cli

/** Where the command line writes: [out] for results, [err] for diagnostics. */
internal interface Console {
    fun out(line: String)

    fun err(line: String)
}

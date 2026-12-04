package cox.cli

/** Where the command line writes: [out] for results, [err] for diagnostics. */
internal interface Console {
    fun out(line: String)

    fun err(line: String)

    /** [text] on the result stream as it is, no line end added: a prompt the next typed line follows. */
    fun write(text: String)
}

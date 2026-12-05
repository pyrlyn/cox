package cox.pluginhost

/** One child process to run, with no shell in between. */
public class Invocation(
    public val program: String,
    public val args: List<String>,
    /** The working directory. */
    public val dir: String,
    /** Set in the child's environment on top of this process's. */
    public val env: Map<String, String> = emptyMap(),
    /** Left out of the child's environment. */
    public val unset: List<String> = emptyList(),
)

/** How a child ended: whether it succeeded, and what it printed (each stream capped). */
public class Completed(
    public val success: Boolean,
    public val stdout: String,
    public val stderr: String,
)

/**
 * The seam every `git` and `tar` run of an install goes through, so a test can see exactly what would run. The real
 * one is [SystemCommands].
 */
public fun interface CommandRunner {
    /** @throws SourceRefused when the program cannot be started or does not finish in time. */
    public suspend fun run(call: Invocation): Completed
}

/** The seam an archive's bytes arrive through; the command line's is the HTTP client, a test's is a map. */
public fun interface ArchiveDownloader {
    /**
     * The body of [url], at most [limit] bytes.
     *
     * @throws SourceRefused when the answer is not a success, is longer than [limit] or does not arrive.
     */
    public suspend fun download(
        url: String,
        limit: Long,
    ): ByteArray
}

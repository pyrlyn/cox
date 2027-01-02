package cox.tools

/** How many commits back files are ranked; older history says little that the path order does not. */
private const val COMMITS = 50

// `XY `, the two state letters of a `git status --porcelain` record and the blank before its path.
private const val STATE_CHARS = 2
private const val STATE_PREFIX = STATE_CHARS + 1

// A rename or a copy is followed by one more record, the bare path it came from.
private const val WITH_ORIGIN = 2
private const val NUL = '\u0000'
private const val REQUIRED = ".required"
private val STATUS = listOf("status", "--porcelain", "-z", "--untracked-files=all", "--ignore-submodules=all")

// The ways git reaches another repository. Objects that a partial clone lacks are not worth a fetch here.
private val TRANSPORTS = listOf("ext", "file", "git", "http", "https", "ssh")

// A look at the history starts no program the repository's settings name, opens no connection and leaves the index as
// it is.
private val QUIET =
    listOf("--no-optional-locks", "-c", "core.fsmonitor=false", "-c", "protocol.allow=never") +
        TRANSPORTS.flatMap { listOf("-c", "protocol.$it.allow=never") }

// `filter.<name>.clean` and the like: what git runs on a file's text before it compares it with the last commit.
private val FILTER = Regex("""filter\.([\s\S]*)\.(clean|process|required)""")

// A name without `=`, which would end the key early in `-c key=value`.
private val PLAIN_NAME = Regex("[A-Za-z0-9._-]+")

// Far beyond real settings, and short of the length at which a reader may cut git's output.
private const val MAX_SETTINGS = 262_144

/** The files git saw change last. [git] is `git` in a directory with arguments: its output, or `null`. */
internal class RecentChanges(
    private val git: suspend (cwd: String, args: List<String>) -> String?,
) {
    /**
     * The files under [dir], relative to it: the uncommitted ones first, untracked ones included, then those of the
     * last commits, newest first. Empty outside a repository.
     */
    suspend fun under(dir: String): List<String> {
        // Git names files from the top of the repository, which may lie above [dir].
        val prefix = run(dir, "rev-parse", "--show-prefix")?.removeSuffix("\n") ?: return emptyList()
        val status = status(dir)
        val log = run(dir, "log", "-z", "-n", "$COMMITS", "--name-only", "--no-show-signature", "--pretty=format:")
        return (uncommitted(status.orEmpty()) + log.orEmpty().split(NUL))
            .filter { it.startsWith(prefix) }
            .map { it.removePrefix(prefix) }
            .filter { it.isNotEmpty() }
            .distinct()
    }

    private suspend fun run(
        dir: String,
        vararg args: String,
    ): String? = git(dir, QUIET + args)

    // `null` as well when a filter cannot be switched off; the commits then rank the files alone.
    private suspend fun status(dir: String): String? =
        withoutFilters(dir)?.let { off -> git(dir, QUIET + off + STATUS) }

    private suspend fun withoutFilters(dir: String): List<String>? {
        val settings = run(dir, "config", "--list", "-z", "--name-only")?.takeIf { it.length < MAX_SETTINGS }
        return settings
            ?.split(NUL)
            ?.mapNotNull(FILTER::matchEntire)
            ?.takeIf { filters -> filters.all { PLAIN_NAME.matches(it.groupValues[1]) } }
            ?.flatMap { listOf("-c", if (it.value.endsWith(REQUIRED)) "${it.value}=false" else "${it.value}=") }
    }

    private fun uncommitted(status: String): List<String> {
        val records = status.split(NUL)
        return buildList {
            var next = 0
            while (next < records.size) {
                val record = records[next]
                if (record.length > STATE_PREFIX) add(record.drop(STATE_PREFIX))
                next += if (record.take(STATE_CHARS).any { it == 'R' || it == 'C' }) WITH_ORIGIN else 1
            }
        }
    }
}

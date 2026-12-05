package cox.tools

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import process.Command
import process.ProcessException
import process.runBounded
import kotlin.time.Duration.Companion.seconds

// A read of the user's own repository is a few lines; one that hangs or floods must not hold up its caller.
private const val GIT_TIMEOUT_S = 5
private const val GIT_OUTPUT: Long = 4L * 1024 * 1024

/**
 * `git` in [cwd] with [args]: its standard output, or `null` when it fails or git is not installed. For reading the
 * user's repository (the status line, a cloud agent's remote and `HEAD`), never for writing it.
 */
public suspend fun gitOutput(
    cwd: String,
    args: List<String>,
): String? =
    withContext(Dispatchers.IO) {
        try {
            val ran = Command("git", args).currentDir(cwd).runBounded(GIT_TIMEOUT_S.seconds, GIT_OUTPUT)
            if (ran.status.success) ran.stdout.decodeToString() else null
        } catch (_: ProcessException) {
            null
        }
    }

package cox.sandbox

import cox.protocol.ToolError
import cox.protocol.ToolException
import platform.posix.O_CLOEXEC
import platform.posix.O_CREAT
import platform.posix.O_EXCL
import platform.posix.O_NOFOLLOW
import platform.posix.O_RDONLY
import platform.posix.O_WRONLY
import platform.posix.getpid
import kotlin.time.Clock

/** `0o666`: a written file gets what a plain create would give it, minus the umask. */
private const val FILE_MODE = 0x1B6

private const val NANOS_PER_SECOND = 1_000_000_000L

/**
 * [ConfinedFiles] over the real macOS or Linux filesystem, closing the window between `confine` and the open: a read
 * opens the leaf without following a symlink and checks the descriptor's real path, and a write works relative to a
 * parent directory descriptor checked before anything is created.
 *
 * The calls block: they are plain system calls behind `suspend`, with no dispatcher switch here, so the caller runs
 * them on the dispatcher it chooses for file work.
 */
public object PosixConfinedFiles : ConfinedFiles {
    override fun confine(
        roots: List<String>,
        cwd: String,
        input: String,
    ): String = confine(PosixPathProbe, roots, cwd, input)

    override suspend fun read(
        roots: List<String>,
        path: String,
    ): ByteArray {
        val fd = openConfined(roots, path, O_RDONLY)
        try {
            return readAll(fd)
        } finally {
            closeDescriptor(fd)
        }
    }

    override suspend fun stage(
        roots: List<String>,
        path: String,
        bytes: ByteArray,
    ): StagedWrite {
        val style = PathStyle.POSIX
        val parent = style.parent(path)
        val name = style.fileName(path)
        if (parent == null || name == null || !style.isAbsolute(path)) {
            throw ToolException(confined(style, path, roots))
        }
        val dir = openParent(roots, path, parent)
        val temp = tempName(name, getpid().toLong(), nanos())
        val fd = openAt(dir, temp, O_WRONLY or O_CREAT or O_EXCL or O_NOFOLLOW or O_CLOEXEC, FILE_MODE)
        if (fd < 0) {
            closeDescriptor(dir)
            throw ToolException(ToolError.Io)
        }
        // Staged before the bytes go in, so a failed write removes the temp file on the way out.
        val staged = PosixStaged(dir, temp, name)
        try {
            writeAll(fd, bytes)
        } catch (e: ToolException) {
            staged.close()
            throw e
        } finally {
            closeDescriptor(fd)
        }
        return staged
    }

    private fun nanos(): Long = Clock.System.now().let { it.epochSeconds * NANOS_PER_SECOND + it.nanosecondsOfSecond }
}

package cox.sandbox

import cox.protocol.ToolError
import cox.protocol.ToolException
import cox.sandbox.spawn.cox_reap
import cox.sandbox.spawn.cox_spawn
import cox.sandbox.spawn.cox_spawned
import cox.sandbox.spawn.cox_wait_unreaped
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.MemScope
import kotlinx.cinterop.UnsafeNumber
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.cstr
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.set
import kotlinx.cinterop.value
import platform.posix.POLLIN
import platform.posix.X_OK
import platform.posix.access
import platform.posix.killpg
import platform.posix.poll
import platform.posix.pollfd

/** What the shell's own lookup falls back to when the environment has no `PATH` (`_PATH_DEFPATH` on macOS). */
private const val DEFAULT_PATH = "/usr/bin:/bin"

/** A started child; [master] and [slave] are the terminal's ends, -1 without a terminal. */
internal class Spawned(
    val pid: Int,
    val master: Int,
    val slave: Int,
)

/**
 * Starts [command] as [program] (its first argument already resolved, see [resolveProgram]) with exactly its
 * environment, in its directory, on a new terminal as a session leader, applying its Landlock plan first. Every
 * failure, the child's included, is [ToolError.Io], as the archive's spawn was.
 */
internal fun spawn(
    program: String,
    command: ChildCommand,
): Spawned = start(program, command.argv, command)

/** Starts [program] with [argv] and this process's environment and directory, stdio on `/dev/null`, no terminal. */
internal fun spawnDetached(
    program: String,
    argv: List<String>,
): Spawned = start(program, argv, null)

@OptIn(ExperimentalForeignApi::class)
private fun start(
    program: String,
    argv: List<String>,
    command: ChildCommand?,
): Spawned =
    memScoped {
        val out = alloc<cox_spawned>()
        val landlock = command?.landlock
        val rc =
            cox_spawn(
                program,
                strings(argv),
                command?.let { strings(it.env.map { (name, value) -> "$name=$value" }) },
                command?.cwd,
                if (command != null) 1 else 0,
                if (landlock != null) 1 else 0,
                if (landlock?.network == true) 1 else 0,
                // The child narrows a rule on anything that is not a directory to the rights a file can have.
                landlock?.let { strings(it.writable + it.devices) },
                out.ptr,
            )
        if (rc != 0) throw ToolException(ToolError.Io)
        Spawned(out.pid, out.master, out.slave)
    }

/** A NULL-terminated `char *[]` of [items], alive for this scope. */
@OptIn(ExperimentalForeignApi::class)
private fun MemScope.strings(items: List<String>): CPointer<CPointerVar<ByteVar>> {
    val array = allocArray<CPointerVar<ByteVar>>(items.size + 1)
    items.forEachIndexed { index, item -> array[index] = item.cstr.ptr }
    array[items.size] = null
    return array
}

/**
 * Where `execvp` in the child would find [name]: itself when it holds a `/`, otherwise the first executable regular
 * file in [searchPath] (or [DEFAULT_PATH]), with relative entries taken from [cwd] the way the child would see them.
 * Resolved here because the lookup allocates and the child may not.
 */
internal fun resolveProgram(
    name: String,
    searchPath: String?,
    cwd: String,
): String? {
    if ('/' in name) return name
    return (searchPath ?: DEFAULT_PATH)
        .split(':')
        .map { dir ->
            val base = dir.ifEmpty { "." }
            val absolute = if (base.startsWith("/")) base else "$cwd/$base"
            "$absolute/$name"
        }.firstOrNull(::isExecutableFile)
}

private fun isExecutableFile(path: String): Boolean = isRegularFile(path) && access(path, X_OK) == 0

/** Blocks until [pid] exits without reaping it, so its pid and group id stay reserved for the signals after. */
@OptIn(ExperimentalForeignApi::class)
internal fun waitUnreaped(pid: Int): Boolean = cox_wait_unreaped(pid) == 0

/** Reaps [pid], blocking until it exits: its exit code, 128 plus the signal that ended it, or null. */
@OptIn(ExperimentalForeignApi::class)
internal fun reap(pid: Int): Int? =
    memScoped {
        val code = alloc<IntVar>()
        if (cox_reap(pid, code.ptr) == 0) code.value.takeIf { it >= 0 } else null
    }

/** Signals the whole group [pid] leads; a group that is already gone is not an error. */
internal fun signalGroup(
    pid: Int,
    signal: Int,
) {
    // killpg(0) and killpg(1) would reach this process's own group or every process we may signal.
    check(pid > 1) { "sandbox: no group to signal" }
    killpg(pid, signal)
}

/** Whether [fd] has bytes to read (or has hung up) within [millis]. */
@OptIn(ExperimentalForeignApi::class, UnsafeNumber::class)
internal fun readable(
    fd: Int,
    millis: Int,
): Boolean =
    memScoped {
        val poll = alloc<pollfd>()
        poll.fd = fd
        poll.events = POLLIN.convert()
        poll(poll.ptr, 1.convert(), millis) > 0
    }

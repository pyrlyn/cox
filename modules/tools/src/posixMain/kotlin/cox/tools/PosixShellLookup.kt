package cox.tools

import cox.protocol.CHILD_ENV_ALLOWLIST
import cox.sandbox.isRegularFile
import cox.tools.shell.ShellHost
import cox.tools.shell.ShellLookup
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import platform.posix.getenv

/** [ShellLookup] over the real macOS or Linux filesystem and this process's `PATH`. */
public object PosixShellLookup : ShellLookup {
    override fun isFile(path: String): Boolean = isRegularFile(path)

    // Unix resolves a shell from fixed directories only, so nothing asks this there; it is here for the interface,
    // and reads absolute `PATH` entries only so the answer never depends on the working directory.
    @OptIn(ExperimentalForeignApi::class)
    override fun onPath(name: String): String? =
        getenv("PATH")
            ?.toKString()
            .orEmpty()
            .split(':')
            .filter { it.startsWith('/') }
            .map { "${it.trimEnd('/')}/$name" }
            .firstOrNull(::isFile)
}

/**
 * What `bash` knows about this machine on macOS and Linux: Unix shells, and of this process's environment only the
 * names a child may inherit, read once.
 */
@OptIn(ExperimentalForeignApi::class)
public fun posixBashHost(): BashHost =
    BashHost(
        family = ShellHost.UNIX,
        lookup = PosixShellLookup,
        environment = CHILD_ENV_ALLOWLIST.mapNotNull { name -> getenv(name)?.toKString()?.let { name to it } }.toMap(),
    )

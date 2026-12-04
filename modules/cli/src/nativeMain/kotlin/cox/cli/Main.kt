package cox.cli

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import kotlinx.coroutines.runBlocking
import kotlinx.io.files.Path
import platform.posix.fputs
import platform.posix.getenv
import platform.posix.stderr
import kotlin.system.exitProcess

@OptIn(ExperimentalForeignApi::class)
private object StdConsole : Console {
    override fun out(line: String) {
        println(line)
    }

    override fun err(line: String) {
        fputs(line + "\n", stderr)
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun env(name: String): String? = getenv(name)?.toKString()?.takeIf { it.isNotEmpty() }

/**
 * The store's folder: `COX_HOME`, else `.cox` in the user's home (`USERPROFILE` on Windows, which sets no `HOME`).
 * Never the working directory: the archive once defaulted to it and created an empty store wherever cox ran.
 */
private fun coxHome(): Path {
    env("COX_HOME")?.let { return Path(it) }
    val user = env("HOME") ?: env("USERPROFILE") ?: error("neither COX_HOME nor HOME is set")
    return Path(user, ".cox")
}

public fun main(arguments: Array<String>) {
    exitProcess(runBlocking { runCli(arguments.toList(), StdConsole, ::coxHome) })
}

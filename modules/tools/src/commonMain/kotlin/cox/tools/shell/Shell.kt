package cox.tools.shell

// Which program runs a `bash` command line. It is host policy, not process plumbing, so it is pure: the lookup
// is injected and a test drives it with a fake on any host.
//
// On Unix a shell is looked up only in SHELL_DIRS, never on PATH: what the sandbox spawns must not depend on an
// environment the workspace can rewrite. On Windows there is no sandbox and no fixed shell directory, so the
// lookup goes through PATH. The default there is Git Bash when Git for Windows is installed, else PowerShell:
// `pwsh` 7 when present, else the Windows PowerShell every Windows 10+ ships.

/** Where a shell may live on Unix. Not `PATH`: see the header. */
public val SHELL_DIRS: List<String> = listOf("/bin", "/usr/bin", "/usr/local/bin", "/opt/homebrew/bin")

// Git for Windows puts `<root>\cmd` on PATH, and `<root>\bin` and `<root>\mingw64\bin` also hold a `git.exe`, so
// the install root is two or three directories above it: the two ancestors after the file and its directory.
private const val GIT_ANCESTORS_SKIPPED = 2
private const val GIT_ANCESTORS_TRIED = 2

private const val DEFAULT_SHELL = "sh"
private const val GIT_BASH_NAME = "bash"
private const val WINDOWS_EXECUTABLE = ".exe"

/** The host family resolution follows. Common code cannot ask which OS it runs on, so the caller says. */
public enum class ShellHost {
    /** Linux and macOS. */
    UNIX,

    /** Windows. */
    WINDOWS,
}

/** What resolution may ask the machine; tests inject a fake one. */
public interface ShellLookup {
    /** Whether [path] is a regular file. */
    public fun isFile(path: String): Boolean

    /** The path of [name] in the first `PATH` directory that holds it. */
    public fun onPath(name: String): String?
}

/**
 * The program for the shell called [name] (`sh` is the default): on Unix the first [SHELL_DIRS] entry holding
 * it; on Windows the default is Git Bash, else PowerShell, `bash` is Git Bash only, and any other name is
 * `<name>.exe` on `PATH`.
 */
public fun resolveShell(
    name: String,
    host: ShellHost,
    lookup: ShellLookup,
): String? =
    when {
        host == ShellHost.UNIX -> SHELL_DIRS.map { "$it/$name" }.firstOrNull(lookup::isFile)
        name == DEFAULT_SHELL -> windowsDefault(lookup)
        name == GIT_BASH_NAME -> gitBash(lookup)
        else -> lookup.onPath(name + WINDOWS_EXECUTABLE)
    }

/** Where [resolveShell] looked, for the error that names a missing shell. */
public fun searchedPlaces(host: ShellHost): String =
    when (host) {
        ShellHost.UNIX -> SHELL_DIRS.joinToString(", ")
        ShellHost.WINDOWS -> "PATH"
    }

/** How the `bash` tool description names the default shell (the one `sh` resolves to). */
public fun defaultShellLabel(
    host: ShellHost,
    lookup: ShellLookup,
): String {
    if (host == ShellHost.UNIX) return "`sh`"
    return when (val stem = windowsDefault(lookup)?.let(::fileStem)?.asciiLowercase()) {
        GIT_BASH_NAME -> "Git Bash (`bash`)"
        null -> "no shell: neither Git Bash nor PowerShell is installed"
        else -> "PowerShell (`$stem`; write PowerShell syntax)"
    }
}

private fun windowsDefault(lookup: ShellLookup): String? =
    gitBash(lookup)
        ?: lookup.onPath("pwsh$WINDOWS_EXECUTABLE")
        ?: lookup.onPath("powershell$WINDOWS_EXECUTABLE")

// Never `bash.exe` on PATH itself: `C:\Windows\System32\bash.exe` is the WSL launcher, which runs the line in a
// Linux VM with another view of the filesystem.
private fun gitBash(lookup: ShellLookup): String? {
    val git = lookup.onPath("git$WINDOWS_EXECUTABLE") ?: return null
    val separator = if ('\\' in git && '/' !in git) '\\' else '/'
    return ancestors(git)
        .drop(GIT_ANCESTORS_SKIPPED)
        .take(GIT_ANCESTORS_TRIED)
        .map { root -> bashUnder(root, separator) }
        .firstOrNull(lookup::isFile)
}

private fun bashUnder(
    root: String,
    separator: Char,
): String {
    val tail = "bin$separator$GIT_BASH_NAME$WINDOWS_EXECUTABLE"
    return if (root.isEmpty()) tail else "$root$separator$tail"
}

// The path itself, then each parent, ending with the empty path, as a path library would list them.
private fun ancestors(path: String): Sequence<String> =
    generateSequence(path) { current ->
        current
            .takeIf { it.isNotEmpty() }
            ?.let { it.substring(0, maxOf(it.lastIndexOf('/'), it.lastIndexOf('\\')).coerceAtLeast(0)) }
    }

private fun fileStem(path: String): String {
    val name = path.substring(maxOf(path.lastIndexOf('/'), path.lastIndexOf('\\')) + 1)
    val dot = name.lastIndexOf('.')
    return if (dot > 0) name.substring(0, dot) else name
}

// Only ASCII is folded, so a file name keeps the case it has in any other script.
private fun String.asciiLowercase(): String = map { if (it in 'A'..'Z') it + ('a' - 'A') else it }.joinToString("")

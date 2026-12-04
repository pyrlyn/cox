package cox.target

/** The operating system family the launcher runs on; it picks paths and the environment allow-list. */
public enum class HostOs {
    /** macOS and Linux. */
    Posix,

    /** Windows. */
    Windows,
}

/**
 * What the module needs to know about the machine, supplied by the caller so that nothing here reads the
 * environment: [env] looks one variable up (case-insensitively on Windows, as the OS does).
 */
public class Host(
    public val os: HostOs,
    public val env: (String) -> String?,
)

private val WINDOWS_DRIVE_PATH = Regex("^[A-Za-z]:[\\\\/]")

/**
 * Whether [path] is absolute on [os]. A relative launcher path would be found through the working directory, so the
 * check must follow the platform: `\x` and `C:x` are not absolute on Windows, `x:` is not a drive path on Posix.
 */
public fun isAbsolute(
    path: String,
    os: HostOs,
): Boolean =
    when (os) {
        HostOs.Posix -> path.startsWith("/")
        HostOs.Windows -> WINDOWS_DRIVE_PATH.containsMatchIn(path) || path.startsWith("\\\\") || path.startsWith("//")
    }

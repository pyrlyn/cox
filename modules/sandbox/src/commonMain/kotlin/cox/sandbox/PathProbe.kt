package cox.sandbox

/**
 * The filesystem and environment facts the guards read, and nothing more: the platform implements it over the real
 * machine, tests over an in-memory tree. Paths go in and come out spelled with `/` separators.
 */
public interface PathProbe {
    /** How this filesystem spells and compares paths. */
    public val style: PathStyle

    /**
     * `realpath(3)`: [path] with every symlink, `.` and `..` resolved by the filesystem, or null when a component
     * does not exist or cannot be read. A relative path is resolved against the process working directory.
     */
    public fun canonicalize(path: String): String?

    /** Whether `stat` succeeds on [path]: symlinks are followed, so a dangling one does not exist. */
    public fun exists(path: String): Boolean

    /** Whether `stat` reports a directory at [path], symlinks followed. */
    public fun isDirectory(path: String): Boolean

    /** `$HOME`, or null when it is unset. */
    public fun home(): String?
}

package cox.memory

import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem

private const val DEFAULT_SLUG = "default"

/** Where one project's memory lives: its folder and the key its rows carry in the store. */
public data class MemoryHome(
    /** The project slug, `[a-z0-9-]`. */
    public val project: String,
    /** `<cox home>/projects/<slug>/memory`. */
    public val dir: Path,
)

/** The memory of the project [cwd] belongs to, under the cox [home]. */
public fun memoryHome(
    home: Path,
    cwd: String,
): MemoryHome {
    val slug = projectSlug(cwd)
    return MemoryHome(slug, Path(home, "projects", slug, "memory"))
}

/**
 * The project slug for [cwd]: the name of the enclosing git checkout, else of [cwd] itself, lowercased with every
 * other character a dash. Two checkouts of one repository under the same name share their memory on purpose.
 */
public fun projectSlug(cwd: String): String {
    val start = Path(cwd)
    val root = generateSequence(start) { it.parent }.firstOrNull { SystemFileSystem.exists(Path(it, ".git")) }
    return sanitize((root ?: start).name)
}

private fun sanitize(base: String): String =
    base
        .lowercase()
        .map { if (it in 'a'..'z' || it in '0'..'9') it else '-' }
        .joinToString("")
        .trim('-')
        .ifEmpty { DEFAULT_SLUG }

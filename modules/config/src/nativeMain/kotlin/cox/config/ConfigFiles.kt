package cox.config

import kotlinx.io.IOException
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.files.SystemPathSeparator
import kotlinx.io.readString
import kotlinx.serialization.json.JsonObject
import toml.TomlException
import toml.TomlParser

private const val CONFIG_FILE = "config.toml"
private const val PROJECT_DIR = ".cox"
internal const val GIT = ".git"

/** The user config file: `<cox home>/config.toml`. */
public fun userConfigPath(home: Path): Path = Path(home, CONFIG_FILE)

/** The project config file of the checkout at [gitRoot]: `<git root>/.cox/config.toml`. */
public fun projectConfigPath(gitRoot: Path): Path = Path(gitRoot, PROJECT_DIR, CONFIG_FILE)

/**
 * The nearest folder at or above [start] with a `.git` entry (a folder in a clone, a file in a worktree), by its
 * canonical path; `null` outside a checkout.
 */
public fun findGitRoot(start: Path): Path? {
    var dir: Path? = canonical(start) ?: start
    while (dir != null) {
        if (SystemFileSystem.exists(Path(dir, GIT))) return dir
        dir = dir.parent
    }
    return null
}

/**
 * Loads the config for a session in [cwd]: the user file under [home], the project file of the checkout [cwd] is
 * in, the `COX_*` variables of [environment] and the [flags] layer. [claude] reads the `.claude/settings.json`
 * layers for [cwd] when the `.cox` layers leave the import on.
 *
 * @throws ConfigException when a file is not TOML or a value is refused.
 */
public fun loadConfigFiles(
    cwd: Path,
    home: Path,
    environment: Map<String, String>,
    flags: JsonObject = JsonObject(emptyMap()),
    claude: (Path) -> ClaudeLayers? = { null },
): LoadedConfig {
    val gitRoot = findGitRoot(cwd)
    return loadConfig(
        ConfigSources(
            user = readTomlFile(userConfigPath(home)),
            project = gitRoot?.let { readTomlFile(projectConfigPath(it)) },
            environment = environment,
            flags = flags,
            insideCheckout = { path -> gitRoot != null && inside(path, gitRoot) },
            claude = { claude(cwd) },
        ),
    )
}

/** The TOML file at [path] as a tree; `null` when there is no such file. */
public fun readTomlFile(path: Path): JsonObject? {
    val text = readTextOrNull(path) ?: return null
    return parseToml(text, path.toString())
}

/** [text] as a tree; [origin] names the file in the error. */
public fun parseToml(
    text: String,
    origin: String,
): JsonObject =
    try {
        TomlParser.parse(text)
    } catch (e: TomlException) {
        throw ConfigException("", "$origin is not valid TOML: ${e.message}", e)
    }

internal fun readTextOrNull(path: Path): String? =
    if (!SystemFileSystem.exists(path)) {
        null
    } else {
        SystemFileSystem.source(path).buffered().use { it.readString() }
    }

// A relative path is refused: `confine` would resolve it against the process's directory, which the repository
// does not pick. The path must exist, so a symbolic link inside the checkout that leads out of it is seen through.
private fun inside(
    path: String,
    gitRoot: Path,
): Boolean {
    val resolved = Path(path).takeIf { it.isAbsolute }?.let(::canonical)?.toString()
    val root = gitRoot.toString().trimEnd(SystemPathSeparator)
    return resolved != null && (resolved == root || resolved.startsWith("$root$SystemPathSeparator"))
}

internal fun canonical(path: Path): Path? =
    try {
        SystemFileSystem.resolve(path)
    } catch (_: IOException) {
        // A path that does not exist has no canonical form; callers then fall back or refuse it.
        null
    }

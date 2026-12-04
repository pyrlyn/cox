package cox.config

import cox.store.testkit.withHome
import kotlinx.coroutines.test.TestResult
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.writeString

// The archive's config tests wrote a user `config.toml` into a scratch `COX_HOME` and a project one into a scratch
// git checkout, then loaded from the checkout. These do the same, with no process-wide variable to set.

internal fun scratch(test: suspend (Path) -> Unit): TestResult = withHome(test)

internal fun write(
    path: Path,
    text: String,
) {
    path.parent?.let { SystemFileSystem.createDirectories(it) }
    SystemFileSystem.sink(path).buffered().use { it.writeString(text) }
}

/** A scratch home and checkout under [this], one pair per [case] so a loop of cases never sees an earlier file. */
internal class Checkout(
    root: Path,
    case: String,
) {
    val home: Path = Path(root, case, "home")
    val git: Path = Path(root, case, "repo")

    init {
        SystemFileSystem.createDirectories(Path(git, ".git"))
        SystemFileSystem.createDirectories(home)
    }

    fun load(
        user: String? = null,
        project: String? = null,
        environment: Map<String, String> = emptyMap(),
    ): LoadedConfig {
        user?.let { write(userConfigPath(home), it) }
        project?.let { write(projectConfigPath(git), it) }
        return loadConfigFiles(git, home, environment)
    }
}

/** Loads [user] and [project] in a fresh checkout under [root]. */
internal fun Path.load(
    user: String?,
    project: String?,
    case: String = "case",
): LoadedConfig = Checkout(this, case).load(user, project)

internal fun LoadedConfig.violation(key: String): GuardViolation? = violations.firstOrNull { it.key == key }

internal fun LoadedConfig.value(key: String): String = text(tree.at(dotted(key)))

internal fun LoadedConfig.list(key: String): List<String> = strings(tree.at(dotted(key)))

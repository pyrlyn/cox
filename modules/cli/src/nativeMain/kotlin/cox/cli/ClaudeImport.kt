package cox.cli

import cox.config.ClaudeLayers
import cox.config.findGitRoot
import cox.ext.ClaudeSettings
import cox.sanitize.sanitize
import kotlinx.io.files.Path

/**
 * Claude Code's `settings.json` files as the import layers of a config load: the user's own file, and the
 * repository's two, which count as project so the guard list reads their rules and hooks as a repository's. The
 * loader asks only while `permissions.import_claude_settings` is on; a file it cannot read is a warning.
 */
internal fun claudeImport(
    environment: Map<String, String>,
    warn: (String) -> Unit,
): (Path) -> ClaudeLayers? =
    { cwd ->
        val user = userHome(environment)?.let { ClaudeSettings.load(ClaudeSettings.userPaths(Path(it, ".claude"))) }
        val project = ClaudeSettings.load(ClaudeSettings.projectPaths(findGitRoot(cwd) ?: cwd))
        (user?.notices.orEmpty() + project.notices).forEach { warn(sanitize(it)) }
        ClaudeLayers(user?.layer(), project.layer())
    }

package cox.cli

import cox.config.ConfigException
import kotlinx.io.files.Path

/**
 * The cox home: `COX_HOME`, else `.cox` in the user's home (`USERPROFILE` on Windows, which sets no `HOME`). Never
 * the working directory: the archive once defaulted to it and created an empty store wherever cox ran.
 */
internal fun coxHome(environment: Map<String, String>): Path {
    environment["COX_HOME"]?.takeIf { it.isNotEmpty() }?.let { return Path(it) }
    val user = userHome(environment) ?: throw ConfigException("core.home", "neither COX_HOME nor HOME is set")
    return Path(user, ".cox")
}

/** The user's home: `HOME`, else `USERPROFILE` on Windows, which sets no `HOME`. */
internal fun userHome(environment: Map<String, String>): String? =
    (environment["HOME"] ?: environment["USERPROFILE"])?.takeIf { it.isNotEmpty() }

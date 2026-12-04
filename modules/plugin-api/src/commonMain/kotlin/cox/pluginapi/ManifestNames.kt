package cox.pluginapi

private const val PLUGIN_ID_MIN = 2
private const val PLUGIN_ID_MAX = 24
private const val NAME_MAX = 64
private const val HOST_MAX = 253
private const val LABEL_MAX = 63

/**
 * `^[a-z][a-z0-9-]{1,23}$`. The charset has no `_`, which keeps the `__` separator in `wasm__<id>__<tool>`
 * unambiguous. Public so `cox plugin new` checks a candidate name with this exact rule instead of a second regex.
 */
public fun isPluginId(s: String): Boolean =
    s.length in PLUGIN_ID_MIN..PLUGIN_ID_MAX &&
        s.first().isAsciiLower() &&
        s.all { it.isAsciiLower() || it.isAsciiDigit() || it == '-' }

/**
 * A path inside the package: `/`-separated, relative, no empty, `..`, `\` or `:` (a Windows drive) component. The
 * loader still confines the joined path under the package directory; this refuses an escape before approval shows
 * it. Public so a host reading a widget image applies the rule an `[[agents]]` file does.
 */
public fun isPackagePath(s: String): Boolean =
    !s.startsWith('/') && s.split('/').all { it.isNotEmpty() && it != ".." && '\\' !in it && ':' !in it }

/**
 * The Agent Skills name rule; repeated here because this module depends on no other, and refusing at approval beats
 * a skill that never loads.
 */
internal fun isSkillName(s: String): Boolean =
    s.length in 1..NAME_MAX && s.all { it.isAsciiLower() || it.isAsciiDigit() || it == '-' }

internal fun isPackageMd(s: String): Boolean = s.endsWith(".md") && isPackagePath(s)

/** The model tool-name rule every provider accepts: `[a-zA-Z0-9_-]{1,64}`. */
internal fun isToolName(s: String): Boolean =
    s.length in 1..NAME_MAX && s.all { it.isAsciiAlphanumeric() || it == '_' || it == '-' }

/**
 * A shell environment-variable name: `[A-Za-z_][A-Za-z0-9_]*`. `key_env` names the var the host resolves at spawn
 * time; it must never look like a value (a key, a URL, a path), which this shape rules out.
 */
internal fun isEnvVarName(s: String): Boolean =
    s.isNotEmpty() && (s.first().isAsciiLetter() || s.first() == '_') && s.all { it.isAsciiAlphanumeric() || it == '_' }

/**
 * A DNS name, optionally `*.`-prefixed. Rejecting `:`, `/` and `@` keeps a scheme, port, path or userinfo out: the
 * allow-list matches hosts, and a URL here would read as a narrower grant than the host check enforces.
 */
internal fun isHostPattern(s: String): Boolean {
    val host = s.removePrefix("*.")
    return host.length in 1..HOST_MAX &&
        host.split('.').all { label ->
            label.length in 1..LABEL_MAX &&
                label.all { it.isAsciiAlphanumeric() || it == '-' }
        }
}

/**
 * `$WORKSPACE` or `$PLUGIN_DATA`, optionally followed by `/`-separated components with no `.`, `..` or `\`. The host
 * still checks the resolved path at grant time; this refuses an escape before approval shows it.
 */
internal fun isFsRoot(s: String): Boolean {
    val rest = listOf("\$WORKSPACE", "\$PLUGIN_DATA").firstOrNull { s.startsWith(it) }?.let { s.removePrefix(it) }
    return when {
        rest == null -> {
            false
        }

        rest.isEmpty() -> {
            true
        }

        else -> {
            rest.startsWith('/') &&
                rest.drop(1).split('/').all { it.isNotEmpty() && it != "." && it != ".." && '\\' !in it }
        }
    }
}

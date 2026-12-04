package cox.target

/** One configured target, read from the caller's config. */
public data class Entry(
    /** Where it runs, as `kind:name`. */
    val target: String,
    /** Directory on the target the session starts in. */
    val cwd: String? = null,
    /** `docker --context`; docker targets only. */
    val context: String? = null,
    /** Absolute launcher path for this target alone. */
    val program: String? = null,
)

/** A target ready to launch. */
public data class Resolved(
    /** Where the session runs. */
    val target: Target,
    /** The launcher program, absolute and present. */
    val launcher: String,
    /** Directory on the target to start in, already checked for the remote command line. */
    val cwd: String?,
)

/**
 * Resolves [text]: a name [entry] knows wins over reading it as `kind:name`, so a configured `web` cannot be shadowed
 * by a literal. The launcher is the entry's `program`, else `launcherOverride(kind)`, else the fixed lookup; the
 * first two must be absolute and [exists], because a relative path would be found through the working directory.
 */
public fun resolve(
    text: String,
    host: Host,
    entry: (String) -> Entry?,
    launcherOverride: (Kind) -> String?,
    exists: (String) -> Boolean,
): Resolved {
    val known = entry(text)
    val target = withContext(Target.parse(known?.target ?: text), known?.context)
    val cwd = known?.cwd?.also(::checkToken)
    val configured = known?.program ?: launcherOverride(target.kind)
    val launcher =
        if (configured != null) {
            checkConfigured(configured, host, exists)
        } else {
            find(target.kind, host, exists) ?: throw TargetException.NoLauncher(target.kind.program)
        }
    return Resolved(target, launcher, cwd)
}

private fun withContext(
    target: Target,
    context: String?,
): Target {
    if (context == null) return target
    if (target !is Target.Docker) throw TargetException.ContextNeedsDocker(target.toString())
    // The context is local argv for `docker --context`, never remote.
    checkName(context)
    return target.copy(context = context)
}

private fun checkConfigured(
    path: String,
    host: Host,
    exists: (String) -> Boolean,
): String {
    if (!isAbsolute(path, host.os)) throw TargetException.RelativeLauncher(path)
    if (!exists(path)) throw TargetException.MissingLauncher(path)
    return path
}

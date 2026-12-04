package cox.session

import cox.protocol.Config
import cox.target.Entry
import cox.target.Host
import cox.target.Kind
import cox.target.Resolved
import cox.target.resolve

// `[targets.<name>]`, `[launchers]` and `desktop.remote_hosts` read as run targets: the one place a `Config` becomes
// the plain values `:target` checks, so `--on`, the desktop app and the agent presets name targets the same way.

/**
 * [text] (a configured name, a `desktop.remote_hosts` alias or a literal `kind:name`) as a target with its launcher
 * and starting directory. A configured name wins over an alias, and both over the literal. Throws
 * `TargetException`.
 */
public fun resolveTarget(
    config: Config,
    text: String,
    host: Host,
    exists: (String) -> Boolean,
): Resolved = resolve(text, host, { entry(config, it) }, { launcherOverride(config, it) }, exists)

/**
 * Every name a person can pick, as (display name, target text): each `[targets.*]` entry, then each
 * `desktop.remote_hosts` alias as `ssh:<alias>` unless a target already took that name.
 */
public fun configuredTargets(config: Config): List<Pair<String, String>> =
    config.targets.map { (name, target) -> name to target.target } +
        config.desktop.remoteHosts
            .filter { it !in config.targets }
            .map { it to "ssh:$it" }

private fun entry(
    config: Config,
    name: String,
): Entry? =
    config.targets[name]?.let { Entry(it.target, it.cwd, it.context, it.program) }
        ?: config.desktop.remoteHosts
            .firstOrNull { it == name }
            ?.let { Entry("ssh:$it") }

private fun launcherOverride(
    config: Config,
    kind: Kind,
): String? {
    val launchers = config.launchers
    return when (kind) {
        Kind.Ssh -> launchers.ssh
        Kind.Docker -> launchers.docker
        Kind.Lima -> launchers.limactl
        Kind.Colima -> launchers.colima
    }
}

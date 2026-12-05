package cox.cli

import cox.pluginhost.Fetched
import cox.pluginhost.InstallSource
import cox.pluginhost.Staging
import cox.pluginhost.activateVersion
import cox.pluginhost.parseInstallSource
import cox.pluginhost.pluginDir
import cox.pluginhost.recordOf
import cox.pluginhost.shortDigest
import cox.pluginhost.stagePackage
import cox.protocol.GrantScope
import cox.sanitize.sanitize
import kotlinx.serialization.json.JsonElement

/**
 * `cox plugin install <dir | https-url | git+url> [--sha256 <hex>] [--rev <tag|commit>] [--path <dir>] [--yes]`: a
 * package from a URL or a repository is fetched into staging first, then every source ends here the same way:
 * validated and digested through the same `loadManifest` discovery uses, copied into `versions/<digest12>/`, made
 * current, then its capabilities are asked, recording the source so `update` can read it again. Nothing in it runs.
 */
internal suspend fun PluginCli.install(
    source: String,
    flags: InstallFlags,
    yes: Boolean,
): Int {
    val parsed = refusedAsError { parseInstallSource(source, flags.sha256, flags.rev, flags.path) }
    if (parsed is InstallSource.Folder) {
        val dir = resolved("install", parsed.path)
        installTree(dir, yes) { digest -> sourceOf("path", dir, "digest" to digest) }
    } else {
        // Staging is removed on every way out: after the install, a refusal or a crash's next run.
        Staging.create(home).use { staging ->
            val fetched = fetched(staging, parsed)
            installTree(fetched.root, yes) { recordedSource(parsed, fetched) }
        }
    }
    return EXIT_OK
}

// The one install path every source ends in (PL§1): what lies in [dir] is what the grant is decided against.
private suspend fun PluginCli.installTree(
    dir: String,
    yes: Boolean,
    recorded: (digest: String) -> JsonElement,
) {
    val loaded = loadedOrRefused("install", dir, expectId = null)
    val manifest = loaded.manifest
    val digest12 = shortDigest(loaded.digest)
    val target = pluginDir(home, manifest.id)
    val dest = stagePackage(dir, target, loaded.digest)
    activateVersion(target, digest12)
    out("installed ${manifest.id} v${sanitize(manifest.version)} (digest $digest12) into $dest")
    withStore { store ->
        val lines = ArrayList<String>()
        decide(lines, store, Decision(manifest, GrantScope.User, loaded.digest, recorded(loaded.digest), yes))
        lines.forEach(::out)
    }
}

private fun recordedSource(
    source: InstallSource,
    fetched: Fetched,
): JsonElement =
    when (source) {
        is InstallSource.Archive -> recordOf(source)
        is InstallSource.Git -> recordOf(source, checkNotNull(fetched.commit) { "a clone resolves a commit" })
        is InstallSource.Folder -> sourceOf("path", source.path)
    }

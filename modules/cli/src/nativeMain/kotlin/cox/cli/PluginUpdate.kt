package cox.cli

import cox.pluginapi.PluginManifest
import cox.pluginhost.DiscoveredPlugin
import cox.pluginhost.GrantVerdict
import cox.pluginhost.PREVIOUS_POINTER
import cox.pluginhost.PackageState
import cox.pluginhost.PackageUnreadable
import cox.pluginhost.activateVersion
import cox.pluginhost.checkGrant
import cox.pluginhost.discover
import cox.pluginhost.loadManifest
import cox.pluginhost.pluginDir
import cox.pluginhost.readPointer
import cox.pluginhost.shortDigest
import cox.pluginhost.stagePackage
import cox.protocol.GrantScope
import cox.protocol.PluginGrant
import cox.protocol.PluginStore
import cox.sanitize.sanitize
import kotlinx.io.IOException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

private const val NO_SOURCE = "no recorded source path; reinstall with `cox plugin install <dir>`"

/**
 * `cox plugin update [<id>… | --all] [--check] [--rollback] [--yes]`, user plugins only: a project plugin is read in
 * place, so there is nothing to update. Each id goes on its own, so one broken source does not stop the rest; any
 * failure makes the exit 1.
 */
internal suspend fun PluginCli.update(args: UpdateArgs): Int {
    val found = discover(home, projectRoot = null)
    val targets = if (args.all) found.plugins.map { it.id } else args.ids
    val failed = withStore { store -> targets.map { updateOne(store, found.plugins, it, args) }.any { !it } }
    if (failed) throw PluginCommandException("not every plugin was updated")
    return EXIT_OK
}

// One id's update or rollback, its lines printed either way; false when it failed.
private suspend fun PluginCli.updateOne(
    store: PluginStore,
    plugins: List<DiscoveredPlugin>,
    id: String,
    args: UpdateArgs,
): Boolean {
    val lines = ArrayList<String>()
    val problem =
        try {
            val plugin =
                plugins.firstOrNull { it.id == id }
                    ?: throw PluginCommandException("not found (update covers installed user plugins)")
            // A linked plugin is read in place: it has no source to re-read and no previous to go back to.
            if (plugin.dev) throw PluginCommandException("linked plugin: rebuild in place")
            val step = UpdateStep(this, store, plugin, args, lines)
            if (args.rollback) step.rollback() else step.update()
            null
        } catch (refused: PluginCommandException) {
            refused.message
        } catch (broken: IOException) {
            broken.message
        }
    lines.forEach(::out)
    problem?.let { out("plugin $id: $it") }
    return problem == null
}

/** One plugin's update or rollback, its printed lines collected in [lines]. */
private class UpdateStep(
    val cli: PluginCli,
    val store: PluginStore,
    val plugin: DiscoveredPlugin,
    val args: UpdateArgs,
    val lines: MutableList<String>,
) {
    private val id = plugin.id
    private val dir = pluginDir(cli.home, id)

    /**
     * Re-reads the source the current grant recorded, validates and digests it, prints the capability diff against
     * that grant, then stages it and switches once the grant allows.
     */
    suspend fun update() {
        val current =
            (plugin.state as? PackageState.Loaded)?.digest
                ?: throw PluginCommandException("current version is skipped: ${skippedReason()}")
        val stored = storedOrNone { store.grantGet(id, GrantScope.User, current) }
        val src = recordedPath(stored)
        val next = loadedOrRefused("read", src, expectId = id)
        if (next.digest == current) {
            lines += "plugin $id is up to date (${shortDigest(current)})"
            return
        }
        lines +=
            "plugin $id: ${shortDigest(current)} -> ${shortDigest(next.digest)} (v${sanitize(next.manifest.version)})"
        diff(next.manifest, next.digest, stored)
        if (args.check) return
        stagePackage(src, dir, next.digest)
        switchTo(next.manifest, next.digest, sourceOf("path", src, "digest" to next.digest), flag = "")
    }

    /**
     * Makes `previous` current again. Its grant is keyed on its own digest, so one still on file switches without
     * asking; a revoked or missing one asks like any new digest.
     */
    suspend fun rollback() {
        val previous = readPointer(dir, PREVIOUS_POINTER)
        if (previous == null) {
            lines += "plugin $id has no previous version to roll back to"
            return
        }
        val versionDir = "$dir/versions/$previous"
        // Digested again rather than trusted by name: a tampered directory gets a different digest and no grant.
        val back =
            try {
                loadManifest(versionDir, id)
            } catch (unreadable: PackageUnreadable) {
                throw PluginCommandException("cannot read previous version: ${sanitize(unreadable.reason)}", unreadable)
            }
        val currentDigest = (plugin.state as? PackageState.Loaded)?.digest
        val source =
            currentDigest?.let { storedOrNone { store.grantGet(id, GrantScope.User, it) } }?.source
                ?: sourceOf("path", versionDir)
        switchTo(back.manifest, back.digest, source, flag = " --rollback")
    }

    /**
     * Switches to a staged version once its grant allows: one on file for that digest switches at once, otherwise the
     * user is asked. Headless never approves: without a terminal, and without `--yes` (a user's own provisioning
     * script), no prompt is shown even if stdin could answer, `current` stays and a warning names the command.
     */
    private suspend fun switchTo(
        manifest: PluginManifest,
        digest: String,
        source: JsonElement,
        flag: String,
    ) {
        val own = storedOrNone { store.grantGet(id, GrantScope.User, digest) }
        val approved =
            when {
                checkGrant(manifest, digest, own) == GrantVerdict.Granted -> {
                    true
                }

                !args.yes && !cli.interactive() -> {
                    lines += "warning: update for $id waits for approval: run `cox plugin update $id$flag`"
                    return
                }

                else -> {
                    cli.decide(lines, store, Decision(manifest, GrantScope.User, digest, source, args.yes))
                }
            }
        if (approved) {
            activateVersion(dir, shortDigest(digest))
            lines += "plugin $id is now at ${shortDigest(digest)}"
        }
    }

    // What the new manifest asks beyond the stored grant (`+`, first so it stands out) and what it no longer asks
    // (`-`), from the grant check itself so the diff and the load decision never disagree. A disabled grant is diffed
    // as if enabled, since its verdict would hide what it granted.
    private fun diff(
        manifest: PluginManifest,
        digest: String,
        stored: PluginGrant?,
    ) {
        val verdict = checkGrant(manifest, digest, stored?.copy(enabled = true))
        if (verdict !is GrantVerdict.NeedsApproval) return
        if (verdict.added.isEmpty() && verdict.removed.isEmpty()) {
            lines += "  capabilities unchanged; the new bytes still need approval"
        }
        verdict.added.forEach { lines += "  + ${sanitize(it)} (new)" }
        verdict.removed.forEach { lines += "  - ${sanitize(it)}" }
    }

    // The directory the current grant recorded. A URL or git source is K7u's to re-read.
    private fun recordedPath(stored: PluginGrant?): String {
        val source = stored?.source as? JsonObject
        val kind = (source?.get("kind") as? JsonPrimitive)?.contentOrNull
        val path = (source?.get("path") as? JsonPrimitive)?.contentOrNull
        val problem =
            when {
                kind == null -> NO_SOURCE
                kind != "path" -> "re-reading a $kind source is not built yet"
                path == null -> "the recorded source has no path; reinstall it"
                else -> return path
            }
        throw PluginCommandException(problem)
    }

    private fun skippedReason(): String = sanitize((plugin.state as PackageState.Skipped).reason)
}

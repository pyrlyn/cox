package cox.pluginhost

import cox.glob.Utf8Order
import cox.pluginapi.ManifestParseException
import cox.pluginapi.PluginManifest
import cox.pluginapi.isPackagePath
import cox.pluginapi.parseManifestToml
import cox.pluginapi.validate
import cox.protocol.debugQuote
import fs.EntryKind
import fs.FsException
import fs.bytesIfExists
import fs.entryKind
import fs.joinPath
import fs.listDir
import fs.readText
import fs.walk
import kotlinx.io.IOException
import kotlinx.io.files.Path
import kotlinx.io.files.SystemPathSeparator

/** The manifest file every package holds at its root. */
public const val MANIFEST_FILE: String = "plugin.toml"

/**
 * Scans `<coxHome>/plugins` and, when [projectRoot] is given, `<projectRoot>/.cox/plugins` (the archive's `discover`).
 * A user plugin is read from the version its `current` names, or in place from its `link` target, which wins. An id
 * found in both places keeps the user plugin and drops the project one with a notice: a repository must not shadow
 * code the user installed. Never fails: a plugin that cannot be read is listed as [PackageState.Skipped].
 */
public fun discover(
    coxHome: String,
    projectRoot: String?,
): Discovered {
    val plugins = ArrayList<DiscoveredPlugin>()
    val notices = ArrayList<String>()
    val userRoot = pluginsRoot(coxHome)
    for (id in scanIds(userRoot)) {
        val dir = joinPath(userRoot, id).toString()
        val resolved =
            try {
                resolveUserDir(dir)
            } catch (unreadable: PackageUnreadable) {
                plugins += DiscoveredPlugin(id, PluginSource.USER, dir, PackageState.Skipped(unreadable.reason))
                continue
            }
        plugins += loadOne(id, PluginSource.USER, resolved.first, resolved.second)
    }
    if (projectRoot != null) {
        val projectPlugins = joinPath(projectRoot, ".cox", "plugins").toString()
        for (id in scanIds(projectPlugins)) {
            if (plugins.any { it.id == id }) {
                notices += "project plugin ${debugQuote(id)} is shadowed by the user plugin of the same id"
                continue
            }
            plugins += loadOne(id, PluginSource.PROJECT, joinPath(projectPlugins, id).toString(), dev = false)
        }
    }
    return Discovered(plugins.sortedWith(compareBy(Utf8Order) { it.id }), notices)
}

/**
 * Parses, validates and digests one package (the archive's `load_manifest`): discovery and `cox plugin install`, which
 * has no directory name to check yet and passes a null [expectId], go through this one path, so there is one digest.
 * Returns the manifest and the package digest, or throws [PackageUnreadable] with the reason the package is skipped.
 */
public fun loadManifest(
    dir: String,
    expectId: String?,
): PackageState.Loaded {
    val manifest = readManifest(joinPath(dir, MANIFEST_FILE))
    val wasm = manifest.wasm
    val problem =
        when {
            expectId != null && manifest.id != expectId -> {
                "plugin.toml id ${debugQuote(manifest.id)} does not match directory ${debugQuote(expectId)}"
            }

            // `wasm` is untrusted for a project plugin: an absolute path or a `..` step is refused before it is read.
            else -> {
                manifest.validate()?.message
                    ?: wasm?.takeUnless(::isPackagePath)?.let {
                        "wasm ${debugQuote(it)} must be a path inside the package directory"
                    }
            }
        }
    if (problem != null) throw PackageUnreadable(problem)
    val digest =
        try {
            packageDigest(dir)
        } catch (unreadable: IOException) {
            throw PackageUnreadable("cannot digest package: ${unreadable.message}", unreadable)
        }
    return PackageState.Loaded(manifest, digest)
}

private fun readManifest(path: Path): PluginManifest =
    try {
        parseManifestToml(readText(path))
    } catch (unreadable: FsException) {
        throw PackageUnreadable("$path: ${unreadable.detail}", unreadable)
    } catch (bad: ManifestParseException) {
        throw PackageUnreadable("$path: ${bad.message}", bad)
    }

/** Why a package could not be loaded; discovery lists it as [PackageState.Skipped] with [reason]. */
public class PackageUnreadable(
    public val reason: String,
    cause: Throwable? = null,
) : Exception(reason, cause)

/**
 * The digest of the package tree at [dir] ([packageDigestOf]). Only regular files count: a link is skipped and a linked
 * directory is not entered, as the archive's walk did, so the digest covers exactly the files a stage copies.
 *
 * @throws IOException when the tree cannot be read.
 */
public fun packageDigest(dir: String): String {
    val root = Path(dir)
    val prefix = root.toString().trimEnd(SystemPathSeparator) + SystemPathSeparator
    val files =
        walk(root)
            .filter { it.depth > 0 && it.kind == EntryKind.File }
            .map {
                it.path
                    .toString()
                    .removePrefix(prefix)
                    .replace(SystemPathSeparator, '/')
            }.toList()
    return packageDigestOf(files) { relative ->
        val path = joinPath(root, relative)
        bytesIfExists(path) ?: throw IOException("$path disappeared while it was being digested")
    }
}

// Directory names right under [dir], links and dot-names left out (no valid id starts with `.`, and
// `plugins/.staging/` holds downloads not yet installed); none when [dir] does not exist, so an unused root is quiet.
private fun scanIds(dir: String): List<String> {
    val names =
        try {
            listDir(Path(dir))
        } catch (_: FsException) {
            return emptyList()
        }
    return names
        .filter { !it.startsWith('.') && entryKind(joinPath(dir, it)) == EntryKind.Dir }
        .sortedWith(Utf8Order)
}

// A user plugin's package: the `link` target when one is set, which wins so going into dev mode never needs a
// removal first, else the version `current` names. The second value is whether it is linked.
private fun resolveUserDir(pluginDir: String): Pair<String, Boolean> {
    val link = unreadableAsSkipped(joinPath(pluginDir, LINK_POINTER)) { readPointer(pluginDir, LINK_POINTER) }
    if (link != null) return link to true
    val current = joinPath(pluginDir, CURRENT_POINTER)
    val digest12 = unreadableAsSkipped(current) { readText(current).trim() }
    if (digest12.isEmpty()) throw PackageUnreadable("$current is empty")
    return joinPath(pluginDir, "versions", digest12).toString() to false
}

private inline fun <T> unreadableAsSkipped(
    path: Path,
    read: () -> T,
): T =
    try {
        read()
    } catch (unreadable: FsException) {
        throw PackageUnreadable("cannot read $path: ${unreadable.detail}", unreadable)
    }

private fun loadOne(
    id: String,
    source: PluginSource,
    dir: String,
    dev: Boolean,
): DiscoveredPlugin {
    val state =
        try {
            loadManifest(dir, id)
        } catch (unreadable: PackageUnreadable) {
            PackageState.Skipped(unreadable.reason)
        }
    return DiscoveredPlugin(id, source, dir, state, dev)
}

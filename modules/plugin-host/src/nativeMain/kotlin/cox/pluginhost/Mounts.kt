package cox.pluginhost

import cox.glob.Utf8Order
import cox.pluginapi.FsCaps
import cox.protocol.ToolException
import fs.FsException
import fs.createDirAll
import fs.joinPath
import fs.walk
import kotlinx.io.files.Path
import kotlinx.io.files.SystemPathSeparator

private const val WORKSPACE = "\$WORKSPACE"
private const val PLUGIN_DATA = "\$PLUGIN_DATA"
private const val GUEST_WORKSPACE = "/workspace"
private const val GUEST_DATA = "/data"
private const val READ_ONLY_KEY = "ro:"

// Directories a writable mount must never reach.
private val PROTECTED = setOf(".git", ".cox")

// A writable root is walked to prove it holds no protected directory; a tree too big to walk is refused, not trusted.
private const val WALK_LIMIT = 50_000

/** `<coxHome>/plugin-data`: the parent of every plugin's `$PLUGIN_DATA` directory. */
public fun pluginDataBase(coxHome: String): String = joinPath(coxHome, "plugin-data").toString()

/**
 * Maps the granted `fs` capability of plugin [id] to WASI mounts (the archive's `fs::mounts`). WASI is on when the
 * manifest's [wasi] flag asks for it or any root is granted; with neither the guest gets no WASI at all. Each root
 * passes [FsRoots.confine]; a `fs.write` root that is or holds `.git` or `.cox` is refused, since a WASI mount cannot
 * hide a subdirectory; a read root also granted for write is not mounted a second time read-only.
 *
 * @throws FsError when a root cannot become a mount; the plugin must not load.
 */
public fun computeMounts(
    id: String,
    wasi: Boolean,
    fs: FsCaps,
    roots: FsRoots?,
): WasiMounts {
    if (fs.read.isEmpty() && fs.write.isEmpty()) return WasiMounts(wasi)
    if (roots == null) throw FsError.NoRoots()
    // Keyed as the archive's `BTreeMap` was, the host path with `ro:` before a read-only one, so the order matches.
    val byKey = HashMap<String, Mount>()
    val writable = HashSet<String>()
    for (decl in fs.write) {
        val (host, guest) = resolve(id, decl, roots, writable = true)
        writable += host
        byKey[host] = Mount(host, guest, readOnly = false)
    }
    for (decl in fs.read) {
        val (host, guest) = resolve(id, decl, roots, writable = false)
        // Two preopens of one directory would let the read-only one shadow the writable one.
        if (host !in writable) byKey[READ_ONLY_KEY + host] = Mount(host, guest, readOnly = true)
    }
    return WasiMounts(true, byKey.entries.sortedWith(compareBy(Utf8Order) { it.key }).map { it.value })
}

// Where a root's prefix points: the host base, the guest path, and whether it is the plugin's own data directory.
private class RootBase(
    val host: String,
    val guest: String,
    val isData: Boolean,
    val rest: String,
)

private fun rootBase(
    id: String,
    decl: String,
    roots: FsRoots,
): RootBase? =
    when {
        decl.startsWith(WORKSPACE) -> {
            RootBase(roots.workspace, GUEST_WORKSPACE, false, decl.removePrefix(WORKSPACE))
        }

        decl.startsWith(PLUGIN_DATA) -> {
            RootBase(joinPath(roots.dataBase, id).toString(), GUEST_DATA, true, decl.removePrefix(PLUGIN_DATA))
        }

        else -> {
            null
        }
    }

// The host directory [decl] names, confined, and the guest path it appears at.
private fun resolve(
    id: String,
    decl: String,
    roots: FsRoots,
    writable: Boolean,
): Pair<String, String> {
    val base = rootBase(id, decl, roots) ?: throw FsError.Root(decl)
    // A preopen needs its directory to exist, and only the plugin's own data directory is ours to create. Its base
    // must exist for `confine` to resolve against; the declared sub-path waits until `confine` accepts it, so a root
    // that escapes leaves nothing behind.
    if (base.isData) createMountDir(base.host, decl)
    val host = confined(roots, base.host, base.host + base.rest) { FsError.Confined(decl, it.message ?: "refused", it) }
    if (base.isData) createMountDir(host, decl)
    if (writable && !base.isData) {
        val workspace = confined(roots, base.host, base.host) { FsError.Protected(decl, it) }
        if (reachesProtected(host, workspace)) throw FsError.Protected(decl)
    }
    return host to base.guest + base.rest
}

private inline fun confined(
    roots: FsRoots,
    base: String,
    input: String,
    refusal: (ToolException) -> FsError,
): String =
    try {
        roots.confine(base, input)
    } catch (refused: ToolException) {
        throw refusal(refused)
    }

private fun createMountDir(
    dir: String,
    decl: String,
) {
    try {
        createDirAll(Path(dir))
    } catch (failed: FsException) {
        throw FsError.Unmountable(decl, failed)
    }
}

// Whether a writable mount of [root] could write `.git` or `.cox`: it lies inside one, or one is anywhere beneath it.
private fun reachesProtected(
    root: String,
    workspace: String,
): Boolean {
    val prefix = workspace.trimEnd(SystemPathSeparator) + SystemPathSeparator
    val inside = root.startsWith(prefix) && root.removePrefix(prefix).split(SystemPathSeparator).any { it in PROTECTED }
    return inside || holdsProtected(root)
}

// A link is not followed: WASI refuses one that leaves the mount, and one that stays inside is walked as the real
// directory it points at. What cannot be read cannot be verified, so it counts as holding one, as does a tree past
// the walk limit.
private fun holdsProtected(root: String): Boolean {
    var unreadable = false
    val found =
        walk(Path(root), onError = { unreadable = true })
            .drop(1)
            .withIndex()
            .any { (seen, entry) -> unreadable || seen >= WALK_LIMIT || entry.path.name in PROTECTED }
    return found || unreadable
}

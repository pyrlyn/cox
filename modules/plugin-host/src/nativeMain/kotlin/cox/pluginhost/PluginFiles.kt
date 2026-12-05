package cox.pluginhost

import fs.EntryKind
import fs.FsException
import fs.bytesIfExists
import fs.canonicalize
import fs.createDirAll
import fs.createNew
import fs.entryKind
import fs.isDir
import fs.joinPath
import fs.listDir
import fs.mode
import fs.removeAny
import fs.removeFile
import fs.rename
import fs.setMode
import fs.syncDir
import kotlinx.io.IOException
import kotlinx.io.files.Path
import kotlinx.io.files.SystemPathSeparator

// The on-disk layout of a user plugin and the only code that changes it (the archive's `install.rs`): staging a
// package into `versions/<digest12>/`, moving the `current` and `previous` pointers, the `cox plugin link` pointer, and
// deleting the whole `<id>` directory. Install, update, rollback and remove all go through here, so there is one
// staging path, one swap and one delete; prompts and printing stay with the CLI.
//
//     <cox home>/plugins/<id>/
//       current            digest12 of the active version
//       previous           digest12 of the one kept for rollback
//       link               absolute path of a `cox plugin link` target, if any
//       versions/<digest12>/

private const val VERSIONS = "versions"

/** `<coxHome>/plugins`, where user plugins live. */
public fun pluginsRoot(coxHome: String): String = joinPath(coxHome, "plugins").toString()

/** `<coxHome>/plugins/<id>`. An [id] typed on the command line is unchecked; the removals refuse one that escapes. */
public fun pluginDir(
    coxHome: String,
    id: String,
): String = joinPath(pluginsRoot(coxHome), id).toString()

/**
 * Copies [src] into `<pluginDir>/versions/<digest12>/` through a `<digest12>.tmp` sibling that is synced and renamed
 * into place, so a crash never leaves a half-written version under its final name. The copy is digested again before
 * the rename: the grant is decided against [digest], so bytes that changed after validation must never land under it.
 * An existing version directory is reused only if it still digests to [digest]. Returns the version directory.
 *
 * @throws IOException when a file cannot be copied or the package changed while it was copied.
 */
public fun stagePackage(
    src: String,
    pluginDir: String,
    digest: String,
): String {
    val versions = joinPath(pluginDir, VERSIONS)
    createDirAll(versions)
    val digest12 = shortDigest(digest)
    val dest = joinPath(versions, digest12)
    if (isDir(dest)) {
        if (packageDigest(dest.toString()) == digest) return dest.toString()
        removeAny(dest)
    }
    val tmp = joinPath(versions, digest12 + TMP_SUFFIX)
    removeAny(tmp)
    copySynced(Path(src), tmp)
    if (packageDigest(tmp.toString()) != digest) {
        removeAny(tmp)
        throw IOException("the package changed while it was being copied; run the command again")
    }
    rename(tmp, dest)
    syncDir(versions)
    return dest.toString()
}

/**
 * Deletes a user plugin's whole directory, data pointers and versions alike. The directory is canonicalized first and
 * left alone unless it resolves inside `<coxHome>/plugins/`: the `<id>` directory itself may have become a link out of
 * that root. The removal below it never follows a link, so an inner link loses only itself. A directory already gone
 * is not an error, so a retried removal succeeds.
 *
 * @throws IOException when the directory resolves outside the plugins root or cannot be removed.
 */
public fun removePlugin(
    coxHome: String,
    id: String,
): Unit = removeInside(pluginsRoot(coxHome), id)

/**
 * Deletes `<coxHome>/plugin-data/<id>`, the plugin's `$PLUGIN_DATA` mount, under the same rule as [removePlugin]:
 * nothing that resolves outside `plugin-data/` is touched, and a directory already gone is not an error.
 *
 * @throws IOException when the directory resolves outside `plugin-data/` or cannot be removed.
 */
public fun removePluginData(
    coxHome: String,
    id: String,
): Unit = removeInside(pluginDataBase(coxHome), id)

// [id] comes from the command line here, not from a validated manifest, so `..` or `.` must resolve to the root
// itself or above it and be refused by the prefix check.
private fun removeInside(
    base: String,
    id: String,
) {
    val dir = joinPath(base, id)
    if (entryKind(dir) == null) return
    val root = canonicalize(Path(base)).toString()
    val resolved = canonicalize(dir).toString()
    if (!resolved.startsWith(root + SystemPathSeparator)) {
        throw IOException("refusing to remove $dir: resolves to $resolved, outside $root")
    }
    removeAny(Path(resolved))
}

/**
 * Makes the staged [digest12] current. The version it replaces becomes `previous`, and every other version is deleted,
 * so at most two stay on disk. Rolling back is this same call with the `previous` digest: the pointers trade places.
 * The caller decides whether the grant allows it; this never asks.
 */
public fun activateVersion(
    pluginDir: String,
    digest12: String,
) {
    val old = readPointer(pluginDir, CURRENT_POINTER)
    if (old != digest12) {
        if (old != null) writePointer(pluginDir, PREVIOUS_POINTER, old)
        writePointer(pluginDir, CURRENT_POINTER, digest12)
    }
    prune(pluginDir, digest12, readPointer(pluginDir, PREVIOUS_POINTER))
}

// Everything under `versions/` but `current` and `previous` goes, an unapproved staged version or a leftover `.tmp`
// included. The kind is read without following a link, and removal never follows one, so a link out of `versions/`
// loses only itself.
private fun prune(
    pluginDir: String,
    current: String,
    previous: String?,
) {
    val versions = joinPath(pluginDir, VERSIONS)
    val names =
        try {
            listDir(versions)
        } catch (_: FsException) {
            return
        }
    for (name in names) {
        if (name == current || name == previous) continue
        val entry = joinPath(versions, name)
        if (entryKind(entry) == EntryKind.Dir) removeAny(entry) else removeFile(entry)
    }
}

// Regular files and directories only, each file synced: links are skipped, the same files the digest skips, so the
// copy digests the same as the source.
private fun copySynced(
    src: Path,
    dest: Path,
) {
    createDirAll(dest)
    for (name in listDir(src)) {
        val from = joinPath(src, name)
        val to = joinPath(dest, name)
        when (entryKind(from)) {
            EntryKind.Dir -> copySynced(from, to)
            EntryKind.File -> copySyncedFile(from, to)
            else -> Unit
        }
    }
    syncDir(dest)
}

// Rust's `fs::copy` then `sync_all`: the bytes and the permission bits, durable before the rename publishes them.
private fun copySyncedFile(
    from: Path,
    to: Path,
) {
    val bytes = bytesIfExists(from) ?: throw IOException("$from disappeared while it was being copied")
    createNew(to, bytes, durable = true)
    mode(from)?.let { setMode(to, it) }
}

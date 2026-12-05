package cox.pluginhost

import cox.glob.Utf8Order
import org.kotlincrypto.hash.sha2.SHA256

private const val LENGTH_BYTES = 8
private const val BITS_PER_BYTE = 8

/**
 * The package digest, the archive's `package_digest`: SHA-256 over `(relative path, NUL, length as 8 bytes big-endian,
 * bytes)` of every regular file, sorted by path in UTF-8 byte order (Rust's string order), the path `/`-joined so the
 * digest does not depend on the host's separator. [files] are those paths; [read] gives each one's bytes. It covers
 * the manifest, the module and any `bin/` executable, so swapping a shipped program cannot avoid a new approval.
 */
public fun packageDigestOf(
    files: Collection<String>,
    read: (String) -> ByteArray,
): String {
    val hasher = SHA256()
    for (path in files.sortedWith(Utf8Order)) {
        val bytes = read(path)
        hasher.update(path.encodeToByteArray())
        hasher.update(byteArrayOf(0))
        hasher.update(bigEndian(bytes.size.toLong()))
        hasher.update(bytes)
    }
    return hasher.digest().toHexString()
}

private fun bigEndian(value: Long): ByteArray =
    ByteArray(LENGTH_BYTES) { at -> (value ushr (BITS_PER_BYTE * (LENGTH_BYTES - 1 - at))).toByte() }

/** The directory name of a version: the first 12 hex digits of its digest. */
public fun shortDigest(digest: String): String = digest.take(SHORT_DIGEST)

private const val SHORT_DIGEST = 12

/**
 * The fixed digest every `cox plugin link`ed plugin's grant is keyed to. Not a content hash: linking exists to skip
 * re-approval on a rebuild. The plugin id and scope already make a grant row unique, so one value shared by every
 * linked plugin never collides; it has the 64-digit shape every other digest has.
 */
public val LINK_DIGEST: String = SHA256().digest("cox-plugin-link-v1".encodeToByteArray()).toHexString()

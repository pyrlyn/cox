package cox.store

import cox.protocol.ArchiveId
import cox.protocol.ArchivePut
import cox.protocol.StoreError
import cox.protocol.StoreException
import kotlinx.io.files.Path
import org.kotlincrypto.hash.sha2.SHA256

/**
 * The tool-output archive: a small output lives in its row, a larger one in `archive/<id>`. Every read checks the
 * bytes against the SHA-256 taken when they were stored, so a damaged file is reported, never shown.
 */
internal object ArchiveStore {
    /** Outputs up to this size are kept in the row itself. */
    const val INLINE_LIMIT: Int = 16 * 1024

    private const val HEX_DIGITS = "0123456789abcdef"
    private const val HEX_PER_BYTE = 2
    private const val NIBBLE_BITS = 4
    private const val NIBBLE_MASK = 0xF

    suspend fun put(
        store: SqliteStore,
        put: ArchivePut,
    ): ArchiveId {
        val id = ArchiveId.new()
        val inline = put.bytes.size <= INLINE_LIMIT
        val relative = if (inline) null else "${SqliteStore.ARCHIVE}/${id.value}"
        if (relative != null) StoreFiles.writeAtomically(Path(store.home, relative), put.bytes)
        store.connection.use {
            it.archiveQueries.insert(
                id.value,
                put.session.value,
                put.call.value,
                put.tool,
                put.subject,
                put.bytes.size.toLong(),
                sha256Hex(put.bytes),
                if (inline) put.bytes.copyOf() else null,
                relative,
                store.timestamp(),
            )
        }
        return id
    }

    suspend fun get(
        store: SqliteStore,
        id: ArchiveId,
    ): ByteArray {
        val row =
            store.connection.use { it.archiveQueries.content(id.value).executeAsOneOrNull() }
                ?: throw StoreException(StoreError.NotFound)
        val where = row.path?.let { Path(store.home, it).toString() } ?: "inline:${id.value}"
        // A file gone missing is damage like a file changed: the row promises bytes that are not there.
        val bytes = row.inline_ ?: row.path?.let { StoreFiles.bytesOrNull(Path(store.home, it)) }
        if (bytes == null || sha256Hex(bytes) != row.sha256) throw StoreException(StoreError.Corrupt(where))
        return bytes
    }

    fun sha256Hex(bytes: ByteArray): String {
        val digest = SHA256().digest(bytes)
        val out = StringBuilder(digest.size * HEX_PER_BYTE)
        for (byte in digest) {
            val value = byte.toInt()
            out.append(HEX_DIGITS[(value shr NIBBLE_BITS) and NIBBLE_MASK]).append(HEX_DIGITS[value and NIBBLE_MASK])
        }
        return out.toString()
    }
}

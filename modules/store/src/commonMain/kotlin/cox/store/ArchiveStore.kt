package cox.store

import cox.protocol.ArchiveId
import cox.protocol.ArchivePut
import cox.protocol.StoreError
import cox.protocol.StoreException
import cox.protocol.contentDigest
import kotlinx.io.files.Path

/**
 * The tool-output archive: a small output lives in its row, a larger one in `archive/<id>`. Every read checks the
 * bytes against the SHA-256 taken when they were stored, so a damaged file is reported, never shown.
 */
internal object ArchiveStore {
    /** Outputs up to this size are kept in the row itself. */
    const val INLINE_LIMIT: Int = 16 * 1024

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
                contentDigest(put.bytes),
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
        if (bytes == null || contentDigest(bytes) != row.sha256) throw StoreException(StoreError.Corrupt(where))
        return bytes
    }
}

package cox.tools

import cox.protocol.Archive
import cox.protocol.ArchiveId
import cox.protocol.ArchivePut
import cox.protocol.StoreError
import cox.protocol.StoreException

/** An archive held in memory; a missing id is the store's `NotFound`. */
internal class MapArchive : Archive {
    private val rows = LinkedHashMap<ArchiveId, ByteArray>()

    /** Everything stored so far as text, oldest first. */
    fun texts(): List<String> = rows.values.map { it.decodeToString() }

    override suspend fun put(put: ArchivePut): ArchiveId {
        val id = ArchiveId.new()
        rows[id] = put.bytes
        return id
    }

    override suspend fun get(id: ArchiveId): ByteArray = rows[id] ?: throw StoreException(StoreError.NotFound)
}

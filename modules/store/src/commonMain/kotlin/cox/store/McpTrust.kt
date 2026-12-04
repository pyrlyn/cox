package cox.store

// Approved MCP tool contracts. A row exists only after the user, or a user-layer baseline, approved one hash.

/** The approved hash of [tool] on [server], or `null` when the user has approved none. */
public suspend fun SqliteStore.mcpTrustGet(
    server: String,
    tool: String,
): String? = connection.use { db -> db.mcpTrustQueries.hashFor(server, tool).executeAsOneOrNull() }

/** Records [hash] as the approved contract of [tool] on [server], replacing an earlier approval. */
public suspend fun SqliteStore.mcpTrustApprove(
    server: String,
    tool: String,
    hash: String,
) {
    connection.immediate { db -> db.mcpTrustQueries.approve(server, tool, hash, timestamp()) }
}

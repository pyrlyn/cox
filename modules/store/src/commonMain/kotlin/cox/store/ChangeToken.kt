package cox.store

/**
 * A position in the change feed: the `data_version` a consumer last saw. It means something only to the store that
 * issued it, because the version is per connection; each consumer holds its own, so two pollers never consume each
 * other's notice.
 */
public class ChangeToken internal constructor(
    internal var version: Long,
)

/** The feed's position now; the next [changes] reports only commits after this call. */
public suspend fun SqliteStore.changeToken(): ChangeToken = ChangeToken(dataVersion())

/**
 * Whether another connection, in practice another process (the app beside a terminal session), committed to
 * `cox.db` since [since] was taken or last advanced; advances it. The version does not say which table changed, so
 * the caller re-reads what it shows. This store's own commits never count: the caller already knows them.
 */
public suspend fun SqliteStore.changes(since: ChangeToken): Boolean {
    val now = dataVersion()
    val changed = now != since.version
    since.version = now
    return changed
}

// A PRAGMA, which SQLDelight cannot express.
private suspend fun SqliteStore.dataVersion(): Long =
    connection.use {
        connection.pragmaRows("data_version").single().toLong()
    }

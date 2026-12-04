package cox.store

import app.cash.sqldelight.Query
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.ConnectionManager
import app.cash.sqldelight.driver.jdbc.JdbcDriver
import java.sql.Connection
import java.sql.DriverManager

// The JVM target only runs tests; its SQLite is the JDBC one, which is built with FTS5 like the bundled one.
internal actual fun openDriver(path: String): SqlDriver =
    OneConnectionDriver(DriverManager.getConnection("jdbc:sqlite:$path"))

/**
 * A driver over one JDBC connection, like the kit's on native. SQLDelight's own SQLite driver opens a connection per
 * call for a file and closes it after each statement outside its own transactions, which would lose the store's
 * `BEGIN IMMEDIATE`.
 */
private class OneConnectionDriver(
    private val connection: Connection,
) : JdbcDriver() {
    override var transaction: ConnectionManager.Transaction? = null

    override fun getConnection(): Connection = connection

    // The one connection outlives every statement; close() ends it.
    override fun closeConnection(connection: Connection) = Unit

    override fun close() = connection.close()

    // The store does not observe queries.
    override fun addListener(
        vararg queryKeys: String,
        listener: Query.Listener,
    ) = Unit

    override fun removeListener(
        vararg queryKeys: String,
        listener: Query.Listener,
    ) = Unit

    override fun notifyListeners(vararg queryKeys: String) = Unit
}

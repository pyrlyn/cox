package cox.store

import app.cash.sqldelight.db.SqlDriver

/** A connection to the SQLite file at [path], created when missing, on the platform SQLite. */
internal expect fun openDriver(path: String): SqlDriver

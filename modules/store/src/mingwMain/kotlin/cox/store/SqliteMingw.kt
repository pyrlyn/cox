package cox.store

import app.cash.sqldelight.db.SqlDriver
import cox.protocol.StoreError
import cox.protocol.StoreException

// Windows gets its SQLite (the kit db-native adapter) with Windows parity, #126.
internal actual fun openDriver(path: String): SqlDriver = throw StoreException(StoreError.Open)

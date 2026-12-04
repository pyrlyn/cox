package cox.store

import app.cash.sqldelight.db.SqlDriver
import db.room.RoomDbDriver
import db.sqldelight.KitSqlDriver

internal actual fun openDriver(path: String): SqlDriver = KitSqlDriver(RoomDbDriver.open(path))

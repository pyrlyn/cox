// One SQLite file per user: sessions, the usage ledger, the tool-output archive, checkpoints, memory and the
// full-text indexes. Queries are SQL that SQLDelight checks against the schema at build time and turns into typed
// Kotlin; the schema is the migrations, so the code and an existing file can never disagree on it.
plugins {
    id("cox.module")
    id("app.cash.sqldelight")
}

sqldelight {
    // The SQLite is the one androidx.sqlite bundles, not the system library the plugin links by default.
    linkSqlite.set(false)
    databases {
        create("CoxDatabase") {
            packageName.set("cox.store.db")
            dialect(libs.sqldelight.sqlite.dialect)
            // The migrations are the schema: no CREATE TABLE lives anywhere else.
            deriveSchemaFromMigrations.set(true)
        }
    }
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(project(":protocol"))
            // Paths are part of the API: the store's home is a kotlinx-io path.
            api(libs.kotlinx.io.core)
            implementation(libs.kotlincrypto.hash.sha2)
        }
        jvmMain.dependencies {
            // The JVM target is a test bed only; its SQLite is the JDBC one, built with FTS5.
            implementation(libs.sqldelight.sqlite.driver)
        }
        // The kit runs the generated queries on its own SQLite: the bundled one of androidx.sqlite on macOS and
        // Linux. Windows gets its driver with Windows parity (#126).
        nativeMain.dependencies {
            implementation(libs.pyrlyn.kit.db.sqldelight)
            // The session locks: the OS lock on an open file, over flock and LockFileEx.
            implementation(libs.pyrlyn.kit.fs)
        }
        named("posixMain") {
            dependencies {
                implementation(libs.pyrlyn.kit.db.room)
            }
        }
        commonTest.dependencies {
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}

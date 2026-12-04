// The UI-agnostic app core the surfaces share. So far: the app-server wire, the serving loop with its session
// bookkeeping, and the workspace a client lists before it opens anything. The timeline fold, the controller and the
// live sessions it drives come with the terminal UI and the desktop clients (docs/design/k5-surfaces.md).
plugins {
    id("cox.module")
    id("org.jetbrains.kotlin.plugin.serialization")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(project(":protocol"))
            // The workspace reads sessions, their locks and the full-text index from cox.db.
            api(project(":store"))
        }
        commonTest.dependencies {
            implementation(project(":store-testkit"))
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}

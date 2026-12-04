// The filesystem doubles for offline tests: an in-memory tree with symbolic links and the confined file access over
// it, so every file tool tests its trust boundary without touching a disk.
plugins {
    id("cox.module")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(project(":protocol"))
            api(project(":sandbox"))
            // The in-memory tree lists in the same UTF-8 order the real listing does.
            implementation(project(":glob"))
            // The scripted runner keeps time and honours cancellation the way the real one does.
            implementation(libs.kotlinx.coroutines.core)
        }
        commonTest.dependencies {
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}

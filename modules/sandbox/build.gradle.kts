// The filesystem and process trust guards: path confinement and the argv that confines a command. Every fact about
// the real machine comes in through an interface, so the guards run under test on every target without touching one.
plugins {
    id("cox.module")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(project(":protocol"))
        }
        commonTest.dependencies {
            // The in-memory tree lives with the other filesystem doubles, which build on this module.
            implementation(project(":sandbox-testkit"))
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}

// The tools the model calls. Each is a `cox.protocol.Tool`; the ones in this module need neither a file nor a
// process, so they run the same on every target.
plugins {
    id("cox.module")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(project(":protocol"))
        }
        commonTest.dependencies {
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}

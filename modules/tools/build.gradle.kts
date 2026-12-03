// The tools the model calls. Each is a `cox.protocol.Tool`. A tool that touches a file is handed the confined file
// access of `:sandbox` instead of opening anything itself, so it runs the same on every target and under test.
plugins {
    id("cox.module")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(project(":protocol"))
            api(project(":sandbox"))
            implementation(project(":patch"))
            implementation(project(":search"))
            implementation(project(":syntax"))
            implementation(libs.kotlin.multiplatform.diff)
            implementation(libs.kotlincrypto.hash.sha2)
        }
        commonTest.dependencies {
            implementation(project(":sandbox-testkit"))
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}

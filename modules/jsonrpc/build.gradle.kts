// JSON-RPC 2.0 as MCP and ACP both speak it: one peer that sends requests and answers them, and the newline framing
// over a byte pipe such as this process's stdio. Its own module so the two protocols share one implementation and
// neither depends on the other.
plugins {
    id("cox.module")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(libs.kotlinx.serialization.json)
            api(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.io.core)
        }
        commonTest.dependencies {
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}

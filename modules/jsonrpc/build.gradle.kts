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
        // A child's piped stdio is the far end of a stdio MCP server and of the provider sidecar; `api` because
        // `ChildPipe` takes the kit's child.
        nativeMain.dependencies {
            api(libs.pyrlyn.kit.process)
        }
        commonTest.dependencies {
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}

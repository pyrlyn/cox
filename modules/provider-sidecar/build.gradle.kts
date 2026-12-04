// The native end of the provider sidecar: a `Provider` whose calls go to a JVM process built on Koog, spoken to with
// JSON-RPC over the child's stdio, and the wire shapes both ends share. See docs/design/koog-sidecar.md.
plugins {
    id("cox.module")
    id("org.jetbrains.kotlin.plugin.serialization")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(project(":protocol"))
            // The retry loop and its policy are the native wires' own, so a sidecar call retries the same way.
            api(project(":provider"))
            // The peer and the framing; on native targets also the child process the sidecar runs as.
            api(project(":jsonrpc"))
            implementation(libs.kotlinx.io.core)
        }
        commonTest.dependencies {
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}

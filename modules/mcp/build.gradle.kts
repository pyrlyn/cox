// The MCP client and server: JSON-RPC over a child's stdio or Streamable HTTP, the servers' tools as cox tools,
// where servers are declared, which tool contracts are trusted, OAuth for HTTP servers and elicitation. MCP servers
// are untrusted peers, so this is its own module rather than part of `:tools`.
plugins {
    id("cox.module")
    id("org.jetbrains.kotlin.plugin.serialization")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(project(":protocol"))
            // HTTP servers and OAuth go through the providers' HTTP seam and SSE framing: one HTTP stack for cox.
            api(project(":provider"))
            // The JSON-RPC peer and stdio framing are ACP's too; its transport type is in this module's API.
            api(project(":jsonrpc"))
            implementation(libs.kotlinx.io.core)
            implementation(libs.kotlincrypto.hash.sha2)
        }
        nativeMain.dependencies {
            // A stdio server is a long-lived child with piped stdin and stdout; a browser opener is a short one.
            implementation(libs.pyrlyn.kit.process)
            // The OAuth redirect lands on a one-route HTTP listener on 127.0.0.1.
            implementation(libs.pyrlyn.kit.loopback)
        }
        commonTest.dependencies {
            implementation(libs.kotlinx.coroutines.test)
            // The quarantine test searches a pending tool through the real `tool_search`.
            implementation(project(":tools"))
            implementation(project(":store-testkit"))
        }
    }
}

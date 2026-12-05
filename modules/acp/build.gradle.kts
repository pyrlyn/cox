// The Agent Client Protocol surface: the server Zed and JetBrains drive a cox session through, the tools that run
// through the editor's buffers and terminals, and the fold of an external ACP agent's updates into cox events. An
// alternate surface over the same event stream, not a variation of the terminal UI.
import cox.buildlogic.embeddedFixtures

plugins {
    id("cox.module")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(project(":protocol"))
            // The session the server drives through submissions and events.
            api(project(":core"))
            api(project(":jsonrpc"))
            // Every string an agent or a task label writes passes the shared guard before a client shows it.
            implementation(project(":sanitize"))
            // An agent's whole-file edit becomes the same unified diff cox's own edits carry.
            implementation(project(":patch"))
            // The editor's text is split into lines the way every cox tool splits it.
            implementation(project(":tools"))
            // A plugin's `acp` external agent starts the way `:session` starts every agent, and plugs in as its client.
            implementation(project(":session"))
            implementation(libs.kotlinx.io.core)
        }
        commonTest {
            // The archive's recorded agent updates and the event stream its fold produced for them.
            kotlin.srcDir(embeddedFixtures("fixtures/acp", "cox.acp", "AcpFixtures"))
            kotlin.srcDir(embeddedFixtures("fixtures/acp-snapshots", "cox.acp", "AcpSnapshots"))
            dependencies {
                implementation(project(":provider-testkit"))
                implementation(libs.kotlinx.coroutines.test)
            }
        }
    }
}

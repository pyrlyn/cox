// The Anthropic Messages wire: the request body, the SSE state machine and the client around them.
import cox.buildlogic.embeddedFixtures

plugins {
    id("cox.module")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(project(":protocol"))
            api(project(":provider"))
            implementation(project(":models"))
        }
        commonTest {
            // Recorded streams and the event lists and request bodies the archive snapshotted for them.
            kotlin.srcDir(embeddedFixtures("fixtures/anthropic", "cox.provider.anthropic", "SseFixtures"))
            kotlin.srcDir(
                embeddedFixtures("fixtures/anthropic-snapshots", "cox.provider.anthropic", "SnapshotFixtures"),
            )
            dependencies {
                implementation(project(":provider-testkit"))
                implementation(libs.kotlinx.coroutines.test)
            }
        }
        // The recorded streams again, this time through the platform engine and a local server.
        nativeTest.dependencies {
            implementation(libs.pyrlyn.kit.loopback)
        }
    }
}

// The agent loop: turns, context assembly, the permission decision, routing. It reaches a model, a tool and a
// store only through the interfaces of :protocol.
import cox.buildlogic.embeddedFixtures

plugins {
    id("cox.module")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(project(":protocol"))
            implementation(project(":tokens"))
            // Path rules read a pattern exactly as the file search does.
            implementation(project(":glob"))
            // The `route` point prices a downgrade from the catalog the ledger uses.
            implementation(project(":models"))
            // A decision point's question carries the prompt with the rollout's redaction.
            implementation(project(":sanitize"))
        }
        commonTest {
            // The archive's scripted sessions and the event streams it recorded for them: the exit check of K1.
            kotlin.srcDir(embeddedFixtures("fixtures/scenarios", "cox.core", "ScenarioFixtures"))
            dependencies {
                implementation(project(":provider-testkit"))
                // The question a tool asks goes through the session; the test runs the real pair.
                implementation(project(":tools"))
                implementation(libs.kotlinx.coroutines.test)
            }
        }
    }
}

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
        }
        commonTest {
            // The archive's scripted sessions and the event streams it recorded for them: the exit check of K1.
            kotlin.srcDir(embeddedFixtures("fixtures/scenarios", "cox.core", "ScenarioFixtures"))
            dependencies {
                implementation(project(":provider-testkit"))
                implementation(libs.kotlinx.coroutines.test)
            }
        }
    }
}

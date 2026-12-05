// Every type that crosses a module boundary: the wire contract and the interfaces the core talks through.
import cox.buildlogic.embeddedFixtures

plugins {
    id("cox.module")
    id("org.jetbrains.kotlin.plugin.serialization")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(libs.kotlinx.serialization.json)
            api(libs.kotlinx.coroutines.core)
            // The decision points' question and answer cross the core's boundary inside `Event.Advised` and the
            // `Advisor` seam, as the archive's `cox-protocol` re-exported `cox-plugin-api` for them.
            api(project(":plugin-api"))
            implementation(libs.kotlincrypto.hash.sha2)
        }
        commonTest {
            // The archive recorded event streams as JSON; decoding and re-encoding them is the wire-compatibility test.
            kotlin.srcDir(embeddedFixtures("fixtures/scenarios", "cox.protocol", "ScenarioFixtures"))
            dependencies {
                implementation(libs.kotlinx.coroutines.test)
            }
        }
    }
}

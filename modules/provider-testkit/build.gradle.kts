// Providers for offline tests: a scenario answers every call, so the loop runs with no network and no key.
import cox.buildlogic.embeddedFixtures

plugins {
    id("cox.module")
    id("org.jetbrains.kotlin.plugin.serialization")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(project(":protocol"))
            api(project(":provider"))
            implementation(project(":tokens"))
        }
        commonTest {
            // Every scenario the repository carries must be one this module can read.
            kotlin.srcDir(embeddedFixtures("fixtures/scenarios", "cox.provider.testkit", "ScenarioFixtures"))
            dependencies {
                implementation(libs.kotlinx.coroutines.test)
            }
        }
    }
}

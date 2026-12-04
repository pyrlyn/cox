// The V4A patch engine: pure text in, staged file contents out. No filesystem, so it only needs the tool error
// types of the protocol.
import cox.buildlogic.embeddedFixtures

plugins {
    id("cox.module")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(project(":protocol"))
            // The edit script of the line diff; the hunks are laid out here.
            implementation(libs.kotlin.multiplatform.diff)
        }
        commonTest {
            // The archive's golden patches with the trees before and after each: what the engine is held to.
            kotlin.srcDir(embeddedFixtures("fixtures/v4a", "cox.patch", "V4aFixtures"))
        }
    }
}

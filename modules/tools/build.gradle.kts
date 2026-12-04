// The tools the model calls. Each is a `cox.protocol.Tool`. A tool that touches a file is handed the confined file
// access of `:sandbox` instead of opening anything itself, so it runs the same on every target and under test.
import cox.buildlogic.embeddedFixtures

plugins {
    id("cox.module")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(project(":protocol"))
            api(project(":sandbox"))
            implementation(project(":patch"))
            implementation(project(":sanitize"))
            implementation(project(":search"))
            implementation(project(":syntax"))
            implementation(libs.kotlin.multiplatform.diff)
            implementation(libs.kotlincrypto.hash.sha2)
        }
        nativeMain.dependencies {
            // Git for checkpoints runs on plain pipes: a terminal would rewrite the bytes of a pre-image.
            implementation(libs.pyrlyn.kit.process)
            implementation(libs.kotlinx.io.core)
        }
        commonTest {
            // The archive's golden patches, run through the tool: the one place confinement, the archive and the
            // atomic write are exercised together.
            kotlin.srcDir(embeddedFixtures("fixtures/v4a", "cox.tools", "V4aFixtures"))
            dependencies {
                implementation(project(":sandbox-testkit"))
                implementation(libs.kotlinx.coroutines.test)
            }
        }
        nativeTest {
            // A long source file for the outline, which needs a grammar and so a native target.
            kotlin.srcDir(embeddedFixtures("fixtures/outline", "cox.tools", "OutlineFixtures"))
        }
    }
}

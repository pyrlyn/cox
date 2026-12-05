// Cursor's Cloud Agents API: the one place a request to `api.cursor.com` is made. Its own module because the rules
// here belong to a paid, non-idempotent API (a create is never retried, a dropped stream resumes), not to a model wire.
import cox.buildlogic.GenerateBuildInfo
import cox.buildlogic.embeddedFixtures

plugins {
    id("cox.module")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// The User-Agent names cox's version and nothing else about the machine or the user.
val generateBuildInfo =
    tasks.register<GenerateBuildInfo>("generateBuildInfo") {
        packageName.set("cox.cloudagents")
        version.set(project.version.toString())
        outputDirectory.set(layout.buildDirectory.dir("generated/buildInfo/commonMain/kotlin"))
    }

kotlin {
    sourceSets {
        commonMain {
            kotlin.srcDir(generateBuildInfo.map { it.outputDirectory })
            dependencies {
                api(project(":protocol"))
                // The HTTP seam, SSE framing, the retry policy and the Bearer header every wire shares.
                api(project(":provider"))
            }
        }
        commonTest {
            // The archive's recorded Cloud Agents answers.
            kotlin.srcDir(embeddedFixtures("fixtures/cloud-agents", "cox.cloudagents", "CloudFixtures"))
            dependencies {
                implementation(project(":provider-testkit"))
                implementation(libs.kotlinx.coroutines.test)
            }
        }
    }
}

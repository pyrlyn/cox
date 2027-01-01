// The optional OpenTelemetry export: a session's events folded into spans and sent to the collector the user names,
// as OTLP/HTTP with a JSON body. Written by hand over cox's own HTTP seam, so no SDK is linked; nothing here runs
// unless the config turns it on.
import cox.buildlogic.GenerateBuildInfo

plugins {
    id("cox.module")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// A span says which cox made it: `service.version` and the instrumentation scope.
val generateBuildInfo =
    tasks.register<GenerateBuildInfo>("generateBuildInfo") {
        packageName.set("cox.telemetry")
        version.set(project.version.toString())
        outputDirectory.set(layout.buildDirectory.dir("generated/buildInfo/commonMain/kotlin"))
    }

kotlin {
    sourceSets {
        commonMain {
            kotlin.srcDir(generateBuildInfo.map { it.outputDirectory })
            dependencies {
                // The events a span is made of and the `EventTap` a session offers them to.
                api(project(":protocol"))
                // The HTTP seam, so a collector is reached through the one HTTP stack cox has.
                api(project(":provider"))
            }
        }
        commonTest.dependencies {
            implementation(project(":provider-testkit"))
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}

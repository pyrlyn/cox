// Convention for a cox program that runs on the JVM: only the provider sidecar, which needs Koog. Explicit API,
// warnings as errors and kotlin.test, as in every `cox.module`.
import org.gradle.api.tasks.testing.logging.TestExceptionFormat

plugins {
    id("org.jetbrains.kotlin.jvm")
    application
}

val libs = the<VersionCatalogsExtension>().named("libs")

kotlin {
    explicitApi()
    compilerOptions {
        allWarningsAsErrors.set(true)
    }
}

dependencies {
    "testImplementation"(kotlin("test"))
    "testRuntimeOnly"(libs.findLibrary("junit-jupiter-engine").get())
    "testRuntimeOnly"(libs.findLibrary("junit-platform-launcher").get())
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    testLogging {
        exceptionFormat = TestExceptionFormat.FULL
    }
}

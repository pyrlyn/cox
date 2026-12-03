// Convention for every cox module: the shipped Kotlin/Native targets, explicit API, warnings as errors, kotlin.test.
import org.jetbrains.kotlin.gradle.tasks.KotlinNativeCompile
import org.jetbrains.kotlin.gradle.tasks.KotlinNativeLink

plugins {
    id("org.jetbrains.kotlin.multiplatform")
}

kotlin {
    // A module's public surface is what other modules may build on, so it is always spelled out.
    explicitApi()

    macosArm64()
    linuxX64()
    mingwX64()

    compilerOptions {
        allWarningsAsErrors.set(true)
    }

    sourceSets {
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}

// Tests run only for the host, but `check` must prove that every target still compiles (main and test code) and
// that every debug executable links: a break on Windows or Linux has to show up on a Mac and the reverse.
tasks.named("check") {
    dependsOn(tasks.withType<KotlinNativeCompile>())
    dependsOn(tasks.withType<KotlinNativeLink>().matching { it.name.startsWith("linkDebugExecutable") })
}

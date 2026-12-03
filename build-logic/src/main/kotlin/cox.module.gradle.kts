// Convention for every cox module: the shipped Kotlin/Native targets, a JVM target for fast tests, explicit API,
// warnings as errors, kotlin.test.
import org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi
import org.jetbrains.kotlin.gradle.tasks.KotlinNativeCompile
import org.jetbrains.kotlin.gradle.tasks.KotlinNativeLink

plugins {
    id("org.jetbrains.kotlin.multiplatform")
}

val libs = the<VersionCatalogsExtension>().named("libs")

kotlin {
    // A module's public surface is what other modules may build on, so it is always spelled out.
    explicitApi()

    macosArm64()
    linuxX64()
    mingwX64()

    // Never shipped: it runs the common tests without a native link, which is the fast loop while developing.
    jvm()

    // macOS and Linux share the POSIX calls (descriptors, `realpath`, `stat`), so their code is written once in
    // posixMain, above macosMain and linuxMain; Windows stays apart in mingwMain.
    @OptIn(ExperimentalKotlinGradlePluginApi::class)
    applyDefaultHierarchyTemplate {
        common {
            group("native") {
                group("posix") {
                    group("macos")
                    group("linux")
                }
            }
        }
    }

    compilerOptions {
        allWarningsAsErrors.set(true)
    }

    sourceSets {
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
        jvmTest.dependencies {
            runtimeOnly(libs.findLibrary("junit-jupiter-engine").get())
            runtimeOnly(libs.findLibrary("junit-platform-launcher").get())
        }
    }
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
}

// Native tests run only for the host, but `check` must prove that every target still compiles (main and test code) and
// that every debug executable links: a break on Windows or Linux has to show up on a Mac and the reverse.
tasks.named("check") {
    dependsOn(tasks.withType<KotlinNativeCompile>())
    dependsOn(tasks.withType<KotlinNativeLink>().matching { it.name.startsWith("linkDebugExecutable") })
}

// The WebAssembly plugin host on kwa. kwa builds only for macOS and Linux, and plugins are off on Windows until it
// gains mingwX64 (k7-extensions.md), so only the macOS and Linux code sees the engine; the module keeps the
// convention's targets so every other module can depend on it, and there it says plugins are not available.
import cox.buildlogic.embeddedFixtures
import org.jetbrains.kotlin.gradle.plugin.mpp.NativeBuildType
import org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeTest

plugins {
    id("cox.module")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// The readiness benchmark (K7b): an executable of the test code, so it reaches the fixtures and the harness, linked
// in release mode, which is how cox ships. `check` never links it; `mise run bench:plugins` does.
val benchBinary = "pluginBench"

kotlin {
    sourceSets {
        commonMain {
            // `/plugin new`'s package templates, compiled in so a scaffold needs nothing on disk.
            kotlin.srcDir(embeddedFixtures("data/plugin-templates", "cox.pluginhost", "PluginTemplateData"))
            dependencies {
                api(project(":plugin-api"))
                // `api`: the host-function seams speak the session's types (events, tool results, requests), and the
                // lifecycle reads and writes the grant and plugin-data store.
                api(project(":protocol"))
                // `api`: `cox_http` goes out through the session's `HttpTransport`, so cox has one HTTP stack.
                api(project(":provider"))
                // Plugin text leaving the host is cleaned and scrubbed as the archive's `clean` did.
                implementation(project(":sanitize"))
                // Capability lines and package files sort in the archive's UTF-8 byte order.
                implementation(project(":glob"))
                implementation(libs.kotlinx.coroutines.core)
                implementation(libs.kotlincrypto.hash.sha2)
            }
        }
        named("nativeMain") {
            dependencies {
                // Discovery, the package digest and the install layout read and write the plugin directories.
                implementation(libs.pyrlyn.kit.fs)
                // Install from git or an archive runs `git` and `tar` as bounded children.
                implementation(libs.pyrlyn.kit.process)
                implementation(libs.kotlinx.io.core)
            }
        }
        commonTest {
            dependencies {
                // The scripted transport `cox_http` is tested over.
                implementation(project(":provider-testkit"))
            }
        }
        // The engine binding is compiled into each platform source set from one directory rather than written in
        // posixMain: a shared source set would pull kwa's shared native metadata, which kwa's own build cannot compile
        // at 0e1977c (HostFileSystem.kt uses a platform-width number there, pyrlyn/kwa#18).
        listOf("macosArm64Main", "linuxX64Main").forEach { platform ->
            named(platform) {
                kotlin.srcDir("src/kwaMain/kotlin")
                dependencies {
                    api(libs.kwa.runtime)
                }
            }
        }
        // The tests of the binding itself see kwa's types the same way.
        listOf("macosArm64Test", "linuxX64Test").forEach { platform ->
            named(platform) { kotlin.srcDir("src/kwaTest/kotlin") }
        }
        named("posixTest") {
            dependencies {
                // The plugin binaries are read from fixtures/plugins.
                implementation(libs.kotlinx.io.core)
                // The mounts are checked against the real path guard, as a session confines them.
                implementation(project(":sandbox"))
            }
        }
    }
    listOf(macosArm64(), linuxX64()).forEach { target ->
        target.binaries.executable(benchBinary, listOf(NativeBuildType.RELEASE)) {
            compilation = target.compilations.getByName("test")
            entryPoint = "cox.pluginhost.bench.main"
        }
    }
}

// The plugin binaries are too large to embed as source (embedFixtures holds text), so the native tests read them
// from the repository; a change to them must rerun the tests.
val pluginFixtures = rootProject.layout.projectDirectory.dir("fixtures/plugins")
tasks.withType<KotlinNativeTest>().configureEach {
    inputs.dir(pluginFixtures).withPathSensitivity(PathSensitivity.RELATIVE)
    environment("COX_PLUGIN_FIXTURES", pluginFixtures.asFile.absolutePath)
}

// Runs on the host only; a benchmark is never cached or skipped.
val benchTarget = if (providers.systemProperty("os.name").get().startsWith("Mac")) "MacosArm64" else "LinuxX64"
tasks.register<Exec>("benchPlugins") {
    group = "benchmark"
    description = "Times decode, validate, instantiate, cox_init and calls of every plugin fixture on kwa."
    dependsOn("link${benchBinary.replaceFirstChar(Char::uppercase)}ReleaseExecutable$benchTarget")
    val folder = "bin/${benchTarget.replaceFirstChar(Char::lowercase)}/${benchBinary}ReleaseExecutable"
    executable =
        layout.buildDirectory
            .file("$folder/$benchBinary.kexe")
            .get()
            .asFile.path
    environment("COX_PLUGIN_FIXTURES", pluginFixtures.asFile.absolutePath)
    outputs.upToDateWhen { false }
}

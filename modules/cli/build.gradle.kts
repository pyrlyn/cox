// The `cox` executable: the command surface and nothing else.
import cox.buildlogic.GenerateBuildInfo
import cox.buildlogic.SmokeTest
import cox.buildlogic.embeddedFixtures
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.NativeBuildType
import org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeTest
import org.jetbrains.kotlin.konan.target.HostManager

plugins {
    id("cox.module")
}

val generateBuildInfo =
    tasks.register<GenerateBuildInfo>("generateBuildInfo") {
        packageName.set("cox.cli")
        version.set(project.version.toString())
        outputDirectory.set(layout.buildDirectory.dir("generated/buildInfo/commonMain/kotlin"))
    }

kotlin {
    targets.withType<KotlinNativeTarget>().configureEach {
        binaries.executable {
            baseName = "cox"
            entryPoint = "cox.cli.main"
        }
        // Ctrl+C reaches the plain surface as a count a C handler keeps, since a signal handler may not run Kotlin.
        compilations.getByName("main").cinterops.create("interrupts") {
            defFile(file("src/nativeInterop/cinterop/interrupts.def"))
        }
    }

    sourceSets.commonMain {
        kotlin.srcDir(generateBuildInfo.map { it.outputDirectory })
        dependencies {
            implementation(project(":store"))
            // `cox run`: the assembled session, and the one redaction every printed event passes through.
            implementation(project(":session"))
            // Claude Code's settings.json joins the config load as the import layer.
            implementation(project(":ext"))
            implementation(project(":sanitize"))
            // `cox expand` picks lines as the `expand` tool does; the terminal UI lists the `@` files through the
            // tools' confined walk.
            implementation(project(":tools"))
            // The terminal UI, whose terminal is POSIX only (tessera has no Windows target, so Windows keeps the
            // message); `cox sessions` indents a child session as its `/resume` picker does on every target.
            implementation(project(":tui"))
        }
    }
    sourceSets.nativeMain.dependencies {
        // The command line itself: clap's parser and help, the config owner, and this process's environment.
        implementation(libs.pyrlyn.kit.cli)
        implementation(libs.pyrlyn.kit.process)
        implementation(project(":config"))
        // `cox app-server --stdio`: the wire and the serving loop.
        implementation(project(":app"))
        // `COX_PROVIDER=scripted`: the archive's end-to-end double, wired here because :session may not depend on it.
        implementation(project(":provider-testkit"))
        // `cox acp`: the ACP server and the stdio it speaks over.
        implementation(project(":acp"))
        implementation(project(":jsonrpc"))
        // `cox plugin` and the doctor's plugin rows: discovery, grants and the install layout.
        implementation(project(":plugin-host"))
    }
    sourceSets.named("posixMain") {
        dependencies {
            // The terminal UI's `/resume` list: the project slug.
            implementation(project(":memory"))
        }
    }
    sourceSets.nativeTest {
        // The archive's trycmd cases of `cox run`, run through the command line, and the scenarios they name.
        kotlin.srcDir(embeddedFixtures("fixtures/cmd", "cox.cli", "CmdFixtures"))
        kotlin.srcDir(embeddedFixtures("fixtures/scenarios", "cox.cli", "ScenarioFixtures"))
        // The archive's `cox --plain` transcript, which the plain surface's test drives the same turn to.
        kotlin.srcDir(embeddedFixtures("fixtures/plain", "cox.cli", "PlainFixtures"))
        dependencies {
            // Jev's end-to-end test answers its `cox_http` calls from a server on 127.0.0.1, as the archive's wiremock.
            implementation(libs.pyrlyn.kit.loopback)
        }
    }
    sourceSets.commonTest {
        // cox's own cases of `cox run`: common tests hold them on a session over fakes, native tests through the
        // command line.
        kotlin.srcDir(embeddedFixtures("fixtures/run", "cox.cli", "RunFixtures"))
        dependencies {
            implementation(libs.kotlinx.coroutines.test)
            implementation(project(":provider-testkit"))
            implementation(project(":sandbox-testkit"))
            implementation(project(":store-testkit"))
            implementation(project(":tools"))
        }
    }
}

// End to end: the binary linked for this host must start and report the version of the build.
val hostExecutable =
    kotlin.targets
        .withType<KotlinNativeTarget>()
        .single { it.konanTarget == HostManager.host }
        .binaries
        .getExecutable(NativeBuildType.DEBUG)

val smokeTest =
    tasks.register<SmokeTest>("smokeTest") {
        group = LifecycleBasePlugin.VERIFICATION_GROUP
        description = "Runs the linked cox executable of the host target with --version."
        executable.fileProvider(hostExecutable.linkTaskProvider.map { it.outputFile.get() })
        arguments.set(listOf("--version"))
        expectedOutput.set("cox ${project.version}\n")
    }

tasks.named("check") {
    dependsOn(smokeTest)
}

// The surface tests start the committed fixture plugins in a real session; their binaries are read from the
// repository, so a change to them must rerun the tests.
val pluginFixtures = rootProject.layout.projectDirectory.dir("fixtures/plugins")
tasks.withType<KotlinNativeTest>().configureEach {
    inputs.dir(pluginFixtures).withPathSensitivity(PathSensitivity.RELATIVE)
    environment("COX_PLUGIN_FIXTURES", pluginFixtures.asFile.absolutePath)
}

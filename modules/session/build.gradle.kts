// Session assembly as a library: the provider a config names, the built-in tools over this machine's files, shell
// and sandbox, the store, checkpoints and memory, put together into one `cox.core.Session`. Every surface that opens
// a session (`cox run`, then ACP and the app server) goes through here, so they all get the same session.
import cox.buildlogic.embeddedFixtures
import org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeTest

plugins {
    id("cox.module")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(project(":protocol"))
            api(project(":core"))
            api(project(":store"))
            api(project(":sandbox"))
            api(project(":provider"))
            // The provider sidecar a surface may hand in; its calls are made by Koog in a JVM beside cox.
            api(project(":provider-sidecar"))
            // MCP servers become tools of the session; the machine carries the MCP platform, so it is API.
            api(project(":mcp"))
            // `--on` and the desktop name run targets from the config; the resolved target is part of the API.
            api(project(":target"))
            implementation(project(":models"))
            implementation(project(":provider-anthropic"))
            implementation(project(":provider-openai"))
            implementation(project(":tools"))
            implementation(project(":memory"))
            // A plugin provider floors the usage it reports to cox's own estimate.
            implementation(project(":tokens"))
            // The parse tree behind `read`'s outlines and the shell risk classifier; the session picks the parser.
            api(project(":syntax"))
            // Instruction files, skills, commands and agents; the opened session hands the surface what it read.
            api(project(":ext"))
            // Granted plugins add hooks and tools to the session; the machine carries the plugin parts, so it is API.
            api(project(":plugin-host"))
            // An external agent is a child on pipes, and `AgentProcess` is a `Pipe` its ACP driver speaks JSON-RPC on.
            api(project(":jsonrpc"))
            // An external agent's stderr and error text are agent-written strings, made terminal-safe before shown.
            implementation(project(":sanitize"))
            // The optional export of a session's spans, which the assembly offers the session's events.
            implementation(project(":telemetry"))
            // A plugin's cloud agents run on Cursor's Cloud Agents API through its client.
            implementation(project(":cloud-agents"))
        }
        nativeMain.dependencies {
            // The presence records are replaced whole through the kit, as every other file cox rewrites.
            implementation(libs.pyrlyn.kit.fs)
            // The status line and the user's hook commands run on pipes.
            implementation(libs.pyrlyn.kit.process)
        }
        commonTest {
            // One whole Cloud Agents run as the archive recorded it, create to usage, served to the cloud driver.
            kotlin.srcDir(embeddedFixtures("fixtures/cloud-agents-run", "cox.session", "CloudRunFixtures"))
            // The archive's token bench: written sessions and the workspace their tools read.
            kotlin.srcDir(embeddedFixtures("fixtures/token", "cox.session", "TokenFixtures"))
            dependencies {
                implementation(project(":provider-testkit"))
                implementation(project(":sandbox-testkit"))
                implementation(project(":store-testkit"))
                implementation(libs.kotlinx.coroutines.test)
            }
        }
    }
}

// The plugin tests run the committed fixture plugins in a real session; their binaries are read from the repository,
// so a change to them must rerun the tests.
val pluginFixtures = rootProject.layout.projectDirectory.dir("fixtures/plugins")
tasks.withType<KotlinNativeTest>().configureEach {
    inputs.dir(pluginFixtures).withPathSensitivity(PathSensitivity.RELATIVE)
    environment("COX_PLUGIN_FIXTURES", pluginFixtures.asFile.absolutePath)
}

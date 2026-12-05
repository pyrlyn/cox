// Session assembly as a library: the provider a config names, the built-in tools over this machine's files, shell
// and sandbox, the store, checkpoints and memory, put together into one `cox.core.Session`. Every surface that opens
// a session (`cox run`, then ACP and the app server) goes through here, so they all get the same session.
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
            // The parse tree behind `read`'s outlines and the shell risk classifier; the session picks the parser.
            api(project(":syntax"))
            // Instruction files, skills, commands and agents; the opened session hands the surface what it read.
            api(project(":ext"))
        }
        nativeMain.dependencies {
            // The presence records are replaced whole through the kit, as every other file cox rewrites.
            implementation(libs.pyrlyn.kit.fs)
            // The status line and the user's hook commands run on pipes.
            implementation(libs.pyrlyn.kit.process)
        }
        commonTest.dependencies {
            implementation(project(":provider-testkit"))
            implementation(project(":sandbox-testkit"))
            implementation(project(":store-testkit"))
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}


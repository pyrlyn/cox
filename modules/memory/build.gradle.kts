// Cross-session memory: one Markdown file per fact plus a `MEMORY.md` index under the cox home, mirrored into the
// store's full-text rows. Recall costs no model call: the index rides in the system prompt and the tools search the
// store and the files. The memory tools live here, not in `:tools`, because they need the store and own the format.
plugins {
    id("cox.module")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(project(":protocol"))
            api(project(":store"))
            // A fact links the workspace files its body names; every one passes the tools' confinement first.
            api(project(":sandbox"))
        }
        commonTest.dependencies {
            implementation(project(":store-testkit"))
            implementation(project(":sandbox-testkit"))
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}

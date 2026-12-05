// The extension points a user or a repository supplies: instruction files, skills, slash commands, subagent
// definitions, path rules, output styles, hooks and Claude Code's settings, read as Claude Code reads them so a
// Claude Code setup works unchanged.
// Files are read with kotlinx-io on every target; the YAML of a front matter is read natively by the kit's
// `yaml-aot`, which has no JVM target, so the JVM tests hand in headers written as flow YAML (JSON) instead.
import cox.buildlogic.embeddedFixtures

plugins {
    id("cox.module")
    // Claude Code's settings.json is read into typed classes.
    id("org.jetbrains.kotlin.plugin.serialization")
}

kotlin {
    sourceSets {
        commonMain {
            // The `explore` and `shell` presets ship in the binary, so they are there with no files on disk.
            kotlin.srcDir(embeddedFixtures("data/agents", "cox.ext", "AgentPresetData"))
            dependencies {
                api(project(":protocol"))
                api(libs.kotlinx.io.core)
                // A path rule's globs are read the way permission rules and the file search read theirs.
                implementation(project(":glob"))
                // A path rule's body is repository text the model sees, so its escapes are stripped first.
                implementation(project(":sanitize"))
            }
        }
        nativeMain.dependencies {
            implementation(libs.pyrlyn.kit.yaml.aot)
        }
        commonTest {
            kotlin.srcDir(embeddedFixtures("fixtures/ext", "cox.ext", "ExtFixtures"))
            kotlin.srcDir(embeddedFixtures("fixtures/ext-snapshots", "cox.ext", "ExtSnapshots"))
            dependencies {
                implementation(libs.kotlinx.coroutines.test)
            }
        }
    }
}

// The plugin contract every plugin consumer shares: the `plugin.toml` manifest with its validation, the ABI `api = 1`
// payloads and the TUI widget tree. No other cox module and no I/O, so a guest SDK can build on it. The manifest is
// decoded from a tree, which every target can do; reading the TOML text is native, because the kit's TOML has no
// JVM target.
import cox.buildlogic.embeddedFixtures

plugins {
    id("cox.module")
    id("org.jetbrains.kotlin.plugin.serialization")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(libs.kotlinx.serialization.json)
        }
        nativeMain.dependencies {
            implementation(libs.pyrlyn.kit.toml)
        }
        commonTest {
            // The archive's two JSON Schemas, vendored by scripts/archive_fixtures.py: the drift tests hold the Kotlin
            // types to them, as the archive's own tests held its Rust types.
            kotlin.srcDir(embeddedFixtures("data/plugin-schema", "cox.pluginapi", "PluginSchemaData"))
        }
    }
}

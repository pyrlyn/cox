// The one config owner: the layers (defaults, user, project, the Claude Code import, COX_* variables, flags), the
// archive's schema every layer is checked against, the project guard list and provenance. Layering works on JSON
// trees in common code; reading and editing TOML files is native, because the kit's TOML has no JVM target.
import cox.buildlogic.embeddedFixtures

plugins {
    id("cox.module")
}

kotlin {
    sourceSets {
        commonMain {
            // The shipped defaults (as their generated JSON twin) and the schema, compiled in: a config file is
            // checked the same way wherever cox runs, with nothing to find on disk.
            kotlin.srcDir(embeddedFixtures("data/config", "cox.config", "DefaultConfigData"))
            kotlin.srcDir(embeddedFixtures("data/config-schema", "cox.config", "ConfigSchemaData"))
            dependencies {
                api(project(":protocol"))
            }
        }
        nativeMain.dependencies {
            implementation(libs.pyrlyn.kit.toml)
            implementation(libs.pyrlyn.kit.toml.aot)
            // The lock and the temp-file-and-rename that `cox config set` and the allow-rule append write through.
            implementation(libs.pyrlyn.kit.fs)
            implementation(libs.kotlinx.io.core)
        }
        commonTest.dependencies {
            implementation(libs.kotlinx.coroutines.test)
        }
        nativeTest.dependencies {
            // Scratch folders for the file-based tests.
            implementation(project(":store-testkit"))
        }
    }
}

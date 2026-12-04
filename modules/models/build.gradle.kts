// What cox knows about models: context windows, prices, capabilities, and which effort each wire sends.
import cox.buildlogic.embeddedFixtures

plugins {
    id("cox.module")
    id("org.jetbrains.kotlin.plugin.serialization")
}

kotlin {
    sourceSets {
        commonMain {
            // The built-in rows, written only by scripts/models_data.py; common code has no file API, so they ship as
            // source.
            kotlin.srcDir(embeddedFixtures("data/models", "cox.models", "ModelData"))
            dependencies {
                api(project(":protocol"))
            }
        }
    }
}

// The terminal UI. What does not draw (keys, slash commands, the composer, terminal capabilities and escapes) is
// common code with JVM tests; the loop and everything that touches tessera is POSIX code, since tessera has no
// Windows or JVM target (k6-tui.md).
import cox.buildlogic.embeddedFixtures

plugins {
    id("cox.module")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(project(":protocol"))
            // Cells draw through the shared renderer, so the TUI and a later desktop surface show the same lines.
            api(project(":render"))
            // Model and tool text reaches the terminal only through the trust guard; its column measure is in the
            // state's API.
            api(project(":sanitize"))
            // The pickers rank with the fuzzy scorer `glob` uses, as the archive's picker shared nucleo's config.
            implementation(project(":search"))
        }
        named("posixMain") {
            dependencies {
                api(libs.tessera.widgets)
                // ~/.cox/keybindings.toml; the kit's TOML reader has no JVM target, so the file is read here.
                implementation(libs.pyrlyn.kit.toml)
            }
        }
        commonTest {
            // The archive's 107 screen snapshots: the ledger places every one of them.
            kotlin.srcDir(embeddedFixtures("fixtures/tui", "cox.tui", "TuiFixtures"))
            // The archive's golden event stream, which its cell snapshots replay.
            kotlin.srcDir(embeddedFixtures("fixtures/tui-events", "cox.tui", "TuiEventFixtures"))
        }
    }
}

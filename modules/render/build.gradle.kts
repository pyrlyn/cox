// The UI-neutral rendering model the terminal UI and the desktop clients draw: themes, colour depth, glyphs, the
// styled document markdown becomes, highlighting, the diff model and its lines, link marks. No terminal type: `:tui`
// maps these lines onto tessera. Theme files are read and edited natively, because the kit's TOML has no JVM target;
// the built-in themes are read from their JSON twins everywhere.
import cox.buildlogic.embeddedFixtures

plugins {
    id("cox.module")
}

kotlin {
    sourceSets {
        commonMain {
            // The built-in themes, compiled in: `/theme` always has them, and an edit of one starts from its text.
            kotlin.srcDir(embeddedFixtures("data/themes", "cox.render", "BuiltInThemeData"))
            dependencies {
                api(project(":protocol"))
                api(project(":sanitize"))
                api(project(":syntax"))
                implementation(project(":patch"))
                implementation(libs.jetbrains.markdown)
                implementation(libs.kotlin.multiplatform.diff)
            }
        }
        nativeMain.dependencies {
            implementation(libs.pyrlyn.kit.toml)
            implementation(libs.pyrlyn.kit.toml.aot)
            implementation(libs.kotlinx.io.core)
            // The theme editor's save replaces the file whole, so a crash never leaves half a theme behind.
            implementation(libs.pyrlyn.kit.fs)
        }
        nativeTest.dependencies {
            // Scratch folders for the theme catalog.
            implementation(project(":store-testkit"))
        }
    }
}

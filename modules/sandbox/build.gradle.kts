// The filesystem and process trust guards: path confinement, the argv that confines a command, and the runner that
// starts it on a terminal. Every fact about the real machine comes in through an interface, so the guards run under
// test on every target without touching one.
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.konan.target.Family

plugins {
    id("cox.module")
}

kotlin {
    // Between fork and exec only async-signal-safe code may run, so the child's side of a spawn is C; Windows has
    // neither fork nor a PTY of this kind and gets no runner yet.
    targets.withType<KotlinNativeTarget>().matching { it.konanTarget.family != Family.MINGW }.configureEach {
        compilations.getByName("main").cinterops.create("spawn") {
            defFile(file("src/nativeInterop/cinterop/spawn.def"))
        }
    }

    sourceSets {
        commonMain.dependencies {
            api(project(":protocol"))
            // A listing is sorted in UTF-8 order, the order the glob matcher's ranges already use.
            implementation(project(":glob"))
            implementation(libs.kotlinx.coroutines.core)
        }
        commonTest.dependencies {
            // The in-memory tree lives with the other filesystem doubles, which build on this module.
            implementation(project(":sandbox-testkit"))
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}

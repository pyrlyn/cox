// The resident-session supervisor behind `cox serve`: the restart policy, the worker processes and the socket with
// who may reach it. Its own module because it owns process supervision and a trust boundary, which stay out of the
// app core every surface links and out of the command line.
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.konan.target.Family

plugins {
    id("cox.module")
}

kotlin {
    // `sockaddr_un` and the peer's credentials differ between macOS and Linux, so those calls are C; Windows has no
    // supervisor socket yet.
    targets.withType<KotlinNativeTarget>().matching { it.konanTarget.family != Family.MINGW }.configureEach {
        compilations.getByName("main").cinterops.create("unix") {
            defFile(file("src/nativeInterop/cinterop/unix.def"))
        }
    }

    sourceSets {
        commonMain.dependencies {
            api(project(":protocol"))
        }
        nativeMain.dependencies {
            // The two wire lines the supervisor sends a worker and the one reply it reads.
            implementation(project(":app"))
            // The singleton lock shares the session locks' claim.
            implementation(project(":store"))
            // Workers run with piped stdin and stdout.
            implementation(libs.pyrlyn.kit.process)
        }
        named("posixTest").dependencies {
            // Another process's hold on the singleton lock, and scratch homes.
            implementation(libs.pyrlyn.kit.fs)
        }
    }
}

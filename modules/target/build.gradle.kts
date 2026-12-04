// Run targets (ssh, Docker, Lima, Colima): the machine a session runs on, and the checks on every string that becomes
// an argument of the launcher program. The desktop link, the `--on` flag and the agent presets all build these
// commands, so the argv rules are a trust guard with one owner. Nothing here starts a process or reads the
// environment: callers pass what they read, so the module depends on no other module.
plugins {
    id("cox.module")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            // Only to read the JSON that `docker ps` and `limactl list` print.
            implementation(libs.kotlinx.serialization.json)
        }
    }
}

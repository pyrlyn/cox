// A store in a scratch folder for tests: opened on a clock that ticks per reading, removed when the test ends.
plugins {
    id("cox.module")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(project(":protocol"))
            api(project(":store"))
            api(libs.kotlinx.coroutines.test)
        }
    }
}

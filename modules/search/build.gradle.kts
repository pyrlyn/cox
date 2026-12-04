// The engine behind grep and glob: an ignore-aware walk, the match and the rank. Pure: the directory tree comes in
// through an interface, so it never touches a path and is tested against a tree held in memory.
plugins {
    id("cox.module")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(project(":glob"))
        }
        commonTest.dependencies {
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}

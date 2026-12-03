pluginManagement {
    includeBuild("build-logic")
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
    }
}

rootProject.name = "cox"

// Every directory under modules/ with a build file is a module, addressed as `:<name>`.
file("modules")
    .listFiles()
    ?.filter { it.resolve("build.gradle.kts").isFile }
    ?.sortedBy { it.name }
    ?.forEach { directory ->
        include(":${directory.name}")
        project(":${directory.name}").projectDir = directory
    }

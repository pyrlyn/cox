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
        // androidx.sqlite (the bundled SQLite of `:store`) is published only here; nothing else is taken from it.
        google {
            content { includeGroupByRegex("androidx\\..*") }
        }
    }
}

rootProject.name = "cox"

// The pyrlyn libraries are built from source at the commits data/shared-builds.json pins (dependencies.md §5);
// the script checks them out under build/shared, so every machine and CI build the same sources. A module names
// one as `pyrlyn.kit:<module>` and Gradle substitutes the included project.
val sharedBuilds = settingsDir.resolve("build/shared")
val sharedFetch =
    providers.exec {
        commandLine(
            "python3",
            settingsDir.resolve("scripts/shared_builds.py").path,
            "fetch",
            "--out",
            sharedBuilds.path,
        )
        isIgnoreExitValue = true
    }
if (sharedFetch.result.get().exitValue != 0) {
    throw GradleException(
        "Could not check out the pinned shared builds (scripts/shared_builds.py):\n" +
            sharedFetch.standardError.asText.get(),
    )
}
@Suppress("UNCHECKED_CAST")
val sharedPins =
    groovy.json.JsonSlurper().parse(
        settingsDir.resolve("data/shared-builds.json"),
    ) as Map<String, List<Map<String, Any>>>
sharedPins.getValue("builds").forEach { build ->
    (build["include"] as List<*>).forEach { includeBuild(sharedBuilds.resolve("${build["name"]}/$it")) }
}

// Every directory under modules/ with a build file is a module, addressed as `:<name>`.
file("modules")
    .listFiles()
    ?.filter { it.resolve("build.gradle.kts").isFile }
    ?.sortedBy { it.name }
    ?.forEach { directory ->
        include(":${directory.name}")
        project(":${directory.name}").projectDir = directory
    }

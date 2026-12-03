// Convention for the root project: the repository-wide checks behind `./gradlew check`.
import cox.buildlogic.CheckModuleGraph
import cox.buildlogic.CheckSourcesTracked
import cox.buildlogic.CheckToolchainPins
import cox.buildlogic.ModuleGraph
import cox.buildlogic.ModuleGraphSelfTest

plugins {
    base
}

apply(from = "gradle/mise-pins.gradle.kts")

@Suppress("UNCHECKED_CAST")
val misePins = extra["misePins"] as Map<String, String>

// Every Kotlin source and build script of the repository, without build output and tool folders.
val kotlinSources =
    fileTree(rootDir) {
        include("**/*.kt", "**/*.kts")
        exclude("**/build/**", "**/.gradle/**", "**/.kotlin/**", ".rtok/**", ".claude/**")
    }
val reports = layout.buildDirectory.dir("reports")

// ktlint and detekt are the command-line tools pinned in mise.toml, not Gradle plugins, so their versions live in
// one place. Run Gradle with mise active (`mise exec -- ./gradlew check`) so they are on PATH.
val ktlint =
    tasks.register<Exec>("ktlint") {
        group = LifecycleBasePlugin.VERIFICATION_GROUP
        description = "Checks Kotlin formatting with the ktlint pinned in mise.toml."
        val marker = reports.map { it.file("ktlint/ok") }
        inputs.files(kotlinSources).withPathSensitivity(PathSensitivity.RELATIVE)
        inputs.file(".editorconfig")
        outputs.file(marker)
        // ktlint walks the whole tree before it applies the exclusions, build output included, and dies when a
        // file vanishes under it. So it never runs beside a task that writes there.
        mustRunAfter(subprojects.map { it.tasks })
        commandLine(
            "ktlint",
            "--relative",
            "**/*.kt",
            "**/*.kts",
            "!**/build/**",
            "!**/.gradle/**",
            "!**/.kotlin/**",
            "!.rtok/**",
            "!.claude/**",
        )
        doLast { marker.get().asFile.writeText("") }
    }

val detekt =
    tasks.register<Exec>("detekt") {
        group = LifecycleBasePlugin.VERIFICATION_GROUP
        description = "Runs static analysis (MagicNumber on, no baseline) with the detekt pinned in mise.toml."
        val marker = reports.map { it.file("detekt/ok") }
        inputs.files(kotlinSources).withPathSensitivity(PathSensitivity.RELATIVE)
        inputs.file("config/detekt.yml")
        outputs.file(marker)
        commandLine(
            "detekt-cli",
            "--input",
            "modules,build-logic,gradle,build.gradle.kts,settings.gradle.kts",
            "--excludes",
            "**/build/**",
            "--config",
            "config/detekt.yml",
            "--build-upon-default-config",
            "--base-path",
            rootDir.absolutePath,
        )
        doLast { marker.get().asFile.writeText("") }
    }

val checkModuleGraph =
    tasks.register<CheckModuleGraph>("checkModuleGraph") {
        group = LifecycleBasePlugin.VERIFICATION_GROUP
        description = "Checks module dependencies against the table in ${ModuleGraph.RULES_FILE}."
        rulesFile.set(layout.projectDirectory.file(ModuleGraph.RULES_FILE))
        // Read when the task graph is built, after every module has declared its dependencies. Test source sets
        // are left out: a test may use a testkit module the main code must not link.
        edges.set(
            provider {
                subprojects.associate { module ->
                    module.path to
                        module.configurations
                            .filterNot { it.name.contains("test", ignoreCase = true) }
                            .flatMap { it.dependencies.withType<ProjectDependency>() }
                            .map { it.path }
                            .distinct()
                            .sorted()
                }
            },
        )
    }

val moduleGraphSelfTest =
    tasks.register<ModuleGraphSelfTest>("moduleGraphSelfTest") {
        group = LifecycleBasePlugin.VERIFICATION_GROUP
        description = "Runs the module graph checker on graphs with known answers."
    }

val checkToolchainPins =
    tasks.register<CheckToolchainPins>("checkToolchainPins") {
        group = LifecycleBasePlugin.VERIFICATION_GROUP
        description = "Checks that the Gradle wrapper matches the version pinned in mise.toml."
        pinnedGradle.set(misePins.getValue("gradle"))
        runningGradle.set(gradle.gradleVersion)
    }

val checkSourcesTracked =
    tasks.register<CheckSourcesTracked>("checkSourcesTracked") {
        group = LifecycleBasePlugin.VERIFICATION_GROUP
        description = "Checks that git does not ignore a file under a src directory."
        repository.set(layout.projectDirectory)
    }

tasks.named("check") {
    dependsOn(ktlint, detekt, checkModuleGraph, moduleGraphSelfTest, checkToolchainPins, checkSourcesTracked)
}

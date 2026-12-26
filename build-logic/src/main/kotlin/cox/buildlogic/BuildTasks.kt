package cox.buildlogic

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import java.io.ByteArrayOutputStream
import javax.inject.Inject

/** Fails when the Gradle running the build is not the version pinned in mise.toml. */
abstract class CheckToolchainPins : DefaultTask() {
    @get:Input
    abstract val pinnedGradle: Property<String>

    @get:Input
    abstract val runningGradle: Property<String>

    @TaskAction
    fun check() {
        if (pinnedGradle.get() != runningGradle.get()) {
            throw GradleException(
                "mise.toml pins gradle ${pinnedGradle.get()} but the wrapper runs ${runningGradle.get()}. " +
                    "Regenerate the wrapper: mise exec -- gradle wrapper --gradle-version ${pinnedGradle.get()}",
            )
        }
    }
}

/**
 * Fails when git ignores a file under a `src` directory. Such a file builds on the machine that has it and is
 * missing everywhere else: a package directory named `build` once vanished from CI this way.
 */
abstract class CheckSourcesTracked : DefaultTask() {
    @get:Internal
    abstract val repository: DirectoryProperty

    @get:Inject
    abstract val execOperations: ExecOperations

    @TaskAction
    fun check() {
        val output = ByteArrayOutputStream()
        val result =
            execOperations.exec {
                workingDir = repository.get().asFile
                commandLine(
                    "git",
                    "ls-files",
                    "--others",
                    "--ignored",
                    "--exclude-standard",
                    "--",
                    ":(glob)**/src/**",
                )
                standardOutput = output
                errorOutput = ByteArrayOutputStream()
                isIgnoreExitValue = true
            }
        if (result.exitValue != 0) {
            // A source archive has no git; the check only matters where commits are made.
            logger.warn("checkSourcesTracked skipped: git ls-files exited with ${result.exitValue}")
            return
        }
        val ignored =
            output.toString(Charsets.UTF_8).lines().filter {
                it.isNotBlank() && !insideBuildOutput(it) && !it.startsWith(FETCHED_CI_CONFIG)
            }
        if (ignored.isNotEmpty()) {
            throw GradleException(
                "git ignores these source files, so they would be missing from every other checkout:\n" +
                    ignored.joinToString("\n") { "  - $it" } +
                    "\nRename the directory or change .gitignore.",
            )
        }
    }

    // A tree fetched or generated into a build directory may bring a `src` of its own (the grammar sources do), and a
    // checkout there (the shared builds) is listed as one directory with no `src` in its path. Only a `build` below a
    // `src` is the case this guards against, so anything below a `build` that no `src` precedes is left alone.
    private fun insideBuildOutput(path: String): Boolean {
        val segments = path.split('/')
        val build = segments.indexOf("build")
        val src = segments.indexOf("src")
        return build >= 0 && (src < 0 || build < src)
    }

    private companion object {
        // ci/cue/gen.sh checks pyrlyn/ci out here. Git lists a nested checkout as one path, with or without a `src`,
        // and no pathspec excludes it.
        const val FETCHED_CI_CONFIG = "ci/cue/.deps/"
    }
}

/** Writes `BuildInfo.kt` so the code can name the version of the build it belongs to. */
abstract class GenerateBuildInfo : DefaultTask() {
    @get:Input
    abstract val packageName: Property<String>

    @get:Input
    abstract val version: Property<String>

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun generate() {
        val packageDirectory = packageName.get().replace('.', '/')
        val file = outputDirectory.get().asFile.resolve("$packageDirectory/BuildInfo.kt")
        file.parentFile.mkdirs()
        file.writeText(
            """
            |package ${packageName.get()}
            |
            |/** The version of this build, from `version` in gradle.properties. */
            |internal const val COX_VERSION: String = "${version.get()}"
            |
            """.trimMargin(),
        )
    }
}

/** Runs a linked executable and fails unless it exits with 0 and prints exactly [expectedOutput]. */
abstract class SmokeTest : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val executable: RegularFileProperty

    @get:Input
    abstract val arguments: ListProperty<String>

    @get:Input
    abstract val expectedOutput: Property<String>

    @get:Inject
    abstract val execOperations: ExecOperations

    @TaskAction
    fun run() {
        val output = ByteArrayOutputStream()
        val command = listOf(executable.get().asFile.absolutePath) + arguments.get()
        val result =
            execOperations.exec {
                commandLine(command)
                standardOutput = output
                isIgnoreExitValue = true
            }
        val printed = output.toString(Charsets.UTF_8).replace("\r\n", "\n")
        if (result.exitValue != 0 || printed != expectedOutput.get()) {
            throw GradleException(
                "${command.joinToString(" ")} exited with ${result.exitValue} and printed:\n$printed" +
                    "expected exit 0 and:\n${expectedOutput.get()}",
            )
        }
    }
}

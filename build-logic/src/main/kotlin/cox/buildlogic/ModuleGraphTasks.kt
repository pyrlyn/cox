package cox.buildlogic

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

/** Fails when a module depends on something the table in [ModuleGraph.RULES_FILE] does not allow. */
abstract class CheckModuleGraph : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val rulesFile: RegularFileProperty

    /** Module path to the module paths its main (non-test) code depends on directly. */
    @get:Input
    abstract val edges: MapProperty<String, List<String>>

    @TaskAction
    fun check() {
        val rules = ModuleGraph.parseRules(rulesFile.get().asFile.readText())
        val problems = ModuleGraph.violations(rules, edges.get().mapValues { it.value.toSet() })
        if (problems.isNotEmpty()) {
            throw GradleException("Module graph check failed:\n" + problems.joinToString("\n") { "  - $it" })
        }
    }
}

/**
 * Runs [ModuleGraph] on small graphs with known answers, so a checker that stops reporting cannot pass silently.
 * It is a task and not a unit test because build-logic has no test framework until one is approved.
 */
abstract class ModuleGraphSelfTest : DefaultTask() {
    @TaskAction
    fun run() {
        val rules =
            ModuleGraph.parseRules(
                """
                | Module | May depend on | Why |
                |---|---|---|
                | `:protocol` | - | contract |
                | `:core` | `:protocol` | loop |
                | `:cli` | any module | wiring |
                """.trimIndent(),
            )
        expect(rules.keys == setOf(":protocol", ":core", ":cli")) { "parsed rows: ${rules.keys}" }
        expectProblems("allowed graph", rules, mapOf(":core" to setOf(":protocol"), ":cli" to setOf(":core")), 0)
        expectProblems("forbidden edge", rules, mapOf(":protocol" to setOf(":core")), 1)
        expectProblems("module without a row", rules, mapOf(":tui" to emptySet()), 1)

        val cyclic = rules + (":protocol" to ModuleRule(setOf(":core")))
        expectProblems("cycle in the table", cyclic, emptyMap(), 1)
        val unknown = rules + (":core" to ModuleRule(setOf(":missing")))
        expectProblems("unknown module in the table", unknown, emptyMap(), 1)
        val onTop = rules + (":core" to ModuleRule(setOf(":cli")))
        expectProblems("dependency on a wiring module", onTop, emptyMap(), 1)

        val declared = listOf("commonMainApi", "nativeMainImplementation", "commonMainCompileOnly", "implementation")
        val ignored =
            listOf(
                "commonTestImplementation",
                // The Kotlin plugin's lock-file aggregate in the first module lists every module of the build.
                "swiftPMDependenciesForLockFilesMetadataClasspathDependencies",
            )
        expect(declared.all(ModuleGraph::declaresMainDependencies)) { "main configurations: $declared" }
        expect(ignored.none(ModuleGraph::declaresMainDependencies)) { "other configurations: $ignored" }
    }

    private fun expectProblems(
        case: String,
        rules: Map<String, ModuleRule>,
        edges: Map<String, Set<String>>,
        count: Int,
    ) {
        val problems = ModuleGraph.violations(rules, edges)
        expect(problems.size == count) { "$case: expected $count problem(s), got $problems" }
    }

    private fun expect(
        condition: Boolean,
        message: () -> String,
    ) {
        if (!condition) throw GradleException("Module graph self-test failed: ${message()}")
    }
}

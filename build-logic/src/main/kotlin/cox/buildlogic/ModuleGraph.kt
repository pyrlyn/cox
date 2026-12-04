package cox.buildlogic

/** What one module may depend on: a fixed set of modules, or any module (`:cli` wires everything together). */
data class ModuleRule(
    val mayDependOn: Set<String>,
    val anyModule: Boolean = false,
)

/**
 * The module dependency rules of cox. The table in `docs/design/modules.md` is their only source, so the design
 * doc and the build cannot drift apart: a new edge is a visible change to that table.
 */
object ModuleGraph {
    const val RULES_FILE = "docs/design/modules.md"

    private const val ANY_MODULE = "any module"
    private const val CELL_SEPARATOR = '|'
    private const val NAME_CELL = 1
    private const val DEPENDENCIES_CELL = 2
    private val modulePath = Regex("`(:[a-z0-9-]+)`")
    private val mainDeclaration = Regex("(^|Main)(api|Api|implementation|Implementation|compileOnly|CompileOnly)$")

    /**
     * Whether a configuration is one a build script declares main-code dependencies in (`commonMainApi`,
     * `nativeMainImplementation`, plain `implementation`). Test configurations are left out, and so are the ones
     * plugins build: the Kotlin plugin keeps an aggregate of every module of the build in the first module.
     */
    fun declaresMainDependencies(configurationName: String): Boolean =
        !configurationName.contains("test", ignoreCase = true) && mainDeclaration.containsMatchIn(configurationName)

    /** Reads every table row whose first cell is a module path such as `` `:core` ``. */
    fun parseRules(markdown: String): Map<String, ModuleRule> =
        markdown
            .lineSequence()
            .map { line -> line.split(CELL_SEPARATOR).map { it.trim() } }
            .filter { cells -> cells.size > DEPENDENCIES_CELL && modulePath.matches(cells[NAME_CELL]) }
            .associate { cells ->
                val name = modulePath.matchEntire(cells[NAME_CELL])!!.groupValues[1]
                val dependencies = cells[DEPENDENCIES_CELL]
                val rule =
                    ModuleRule(
                        mayDependOn = modulePath.findAll(dependencies).map { it.groupValues[1] }.toSet(),
                        anyModule = dependencies.contains(ANY_MODULE),
                    )
                name to rule
            }

    /**
     * Returns one message per broken rule; an empty list means the graph is allowed.
     * [edges] maps each existing module to the modules its main code depends on directly.
     */
    fun violations(
        rules: Map<String, ModuleRule>,
        edges: Map<String, Set<String>>,
    ): List<String> = ruleTableProblems(rules) + edgeProblems(rules, edges)

    private fun ruleTableProblems(rules: Map<String, ModuleRule>): List<String> {
        val unknown =
            rules.flatMap { (module, rule) ->
                (rule.mayDependOn - rules.keys).map { "$RULES_FILE: $module may depend on $it, which has no row" }
            }
        val onTop =
            rules.flatMap { (module, rule) ->
                rule.mayDependOn
                    .filter { rules[it]?.anyModule == true }
                    .map { "$RULES_FILE: $module may depend on $it, which itself may depend on any module" }
            }
        val cycle = findCycle(rules.mapValues { it.value.mayDependOn })
        val cyclic = cycle?.let { listOf("$RULES_FILE: the allowed graph has a cycle: ${it.joinToString(" -> ")}") }
        return unknown + onTop + cyclic.orEmpty()
    }

    private fun edgeProblems(
        rules: Map<String, ModuleRule>,
        edges: Map<String, Set<String>>,
    ): List<String> =
        edges.toSortedMap().flatMap { (module, dependencies) ->
            val rule = rules[module] ?: return@flatMap listOf("$module has no row in $RULES_FILE")
            if (rule.anyModule) return@flatMap emptyList()
            (dependencies - rule.mayDependOn).sorted().map {
                "$module depends on $it, which $RULES_FILE does not allow"
            }
        }

    /** Depth-first search for a cycle; returns its path (first module repeated at the end) or null. */
    private fun findCycle(graph: Map<String, Set<String>>): List<String>? {
        val finished = mutableSetOf<String>()

        fun visit(
            module: String,
            path: List<String>,
        ): List<String>? =
            when {
                module in path -> path.dropWhile { it != module } + module
                !finished.add(module) -> null
                else -> graph[module].orEmpty().sorted().firstNotNullOfOrNull { visit(it, path + module) }
            }
        return graph.keys.sorted().firstNotNullOfOrNull { visit(it, emptyList()) }
    }
}

package cox.pluginapi

// The per-table checks of `validate`, apart so each file stays readable: processes the host spawns, hosted agents,
// and the data files a package ships.

internal fun PluginManifest.checkLanguageServers(): ManifestError? {
    val seen = mutableSetOf<String>()
    return languageServers.firstNotNullOfOrNull { ls ->
        when {
            // Same "fits after prefixing" rule as an `[[external_agents]]` name.
            "__" in ls.name || !isToolName("$id-${ls.name}") -> ManifestError.ToolName(ls.name)

            !seen.add(ls.name) -> ManifestError.DuplicateLanguageServer(ls.name)

            ls.command.isBlank() -> ManifestError.EmptyCommand(ls.name)

            else -> badEnvName(ls.env) ?: unroutedServer(ls)
        }
    }
}

private fun unroutedServer(ls: LanguageServerDecl): ManifestError? =
    if (ls.languages.isEmpty() && ls.globs.isEmpty()) ManifestError.LanguageServerUnrouted(ls.name) else null

private fun badEnvName(env: Map<String, String>): ManifestError? =
    env.keys.firstOrNull { !isEnvVarName(it) }?.let(ManifestError::EnvName)

internal fun PluginManifest.checkDebugAdapters(): ManifestError? {
    val seen = mutableSetOf<String>()
    return debugAdapters.firstNotNullOfOrNull { dap ->
        when {
            "__" in dap.name || !isToolName("$id-${dap.name}") -> {
                ManifestError.ToolName(dap.name)
            }

            !seen.add(dap.name) -> {
                ManifestError.DuplicateDebugAdapter(dap.name)
            }

            dap.command.isBlank() -> {
                ManifestError.EmptyCommand(dap.name)
            }

            else -> {
                badEnvName(dap.env)
                    ?: if (dap.languages.isEmpty()) ManifestError.DebugAdapterUnrouted(dap.name) else null
            }
        }
    }
}

internal fun PluginManifest.checkExternalAgents(): ManifestError? =
    externalAgents.firstNotNullOfOrNull { agent ->
        // Same "fits after prefixing" rule as an `[[mcp]]` server name: the id-joined form must still be a tool name.
        when {
            !isToolName("$id-${agent.name}") -> ManifestError.ToolName(agent.name)
            !isEnvVarName(agent.keyEnv) -> ManifestError.KeyEnv(agent.keyEnv)
            else -> null
        }
    }

internal fun PluginManifest.checkCloudAgents(): ManifestError? =
    cloudAgents.firstNotNullOfOrNull { agent ->
        when {
            !isToolName("$id-${agent.name}") -> ManifestError.ToolName(agent.name)
            !isEnvVarName(agent.keyEnv) -> ManifestError.KeyEnv(agent.keyEnv)
            else -> null
        }
    }

internal fun PluginManifest.checkAgents(): ManifestError? {
    val seen = mutableSetOf<String>()
    return agents.firstNotNullOfOrNull { agent ->
        when {
            !isToolName("$id-${agent.name}") -> ManifestError.ToolName(agent.name)
            !isPackageMd(agent.file) -> ManifestError.AgentFile(agent.file)
            !seen.add(agent.name) -> ManifestError.DuplicateAgent(agent.name)
            else -> null
        }
    }
}

internal fun PluginManifest.checkSkills(): ManifestError? {
    val seen = mutableSetOf<String>()
    return skills.firstNotNullOfOrNull { skill ->
        // Approval must not show a folder the loader would refuse.
        val named = skill.dir.substringAfterLast('/') == skill.name
        when {
            !isSkillName(skill.name) -> ManifestError.SkillName(skill.name)
            !isPackagePath(skill.dir) || !named -> ManifestError.SkillDir(skill.dir)
            !seen.add(skill.name) -> ManifestError.DuplicateSkill(skill.name)
            else -> null
        }
    }
}

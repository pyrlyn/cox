package cox.pluginapi

/**
 * The structural checks that need nothing but the manifest: the first [ManifestError] in the order the archive
 * checked, or `null` when it is sound. The checks that need the filesystem (the `id` matches its directory) stay
 * with the loader.
 */
public fun PluginManifest.validate(): ManifestError? =
    checkHeader()
        ?: checkSurfaces()
        ?: checkCapabilities()
        ?: checkMcp()
        ?: checkLanguageServers()
        ?: checkDebugAdapters()
        ?: checkExternalAgents()
        ?: checkCloudAgents()
        ?: checkAgents()
        ?: checkSkills()

private fun PluginManifest.checkHeader(): ManifestError? =
    when {
        api != API_MAJOR -> ManifestError.ApiMajor(api)

        !isPluginId(id) -> ManifestError.Id(id)

        // `[[mcp]]`, `[[language_servers]]`, `[[debug_adapters]]`, `[[agents]]` and `[[skills]]` need no wasm export
        // to back them; anything else does.
        wasm == null && !dataOnly() -> ManifestError.MissingWasm

        else -> null
    }

private fun PluginManifest.dataOnly(): Boolean =
    capabilities == Capabilities() &&
        provider.isEmpty() &&
        models.isEmpty() &&
        externalAgents.isEmpty() &&
        cloudAgents.isEmpty()

private fun PluginManifest.checkSurfaces(): ManifestError? {
    if (surfaces?.isEmpty() == true) return ManifestError.NoSurfaces
    val asks =
        listOf(
            Surface.Terminal to (capabilities.terminal != TerminalCaps() || capabilities.ui.keys),
            Surface.Desktop to (capabilities.desktop != DesktopCaps()),
        )
    return asks
        .firstOrNull { (surface, asked) -> asked && !runsOn(surface) }
        ?.let { ManifestError.SurfaceTable(it.first.wireName) }
}

private fun PluginManifest.checkCapabilities(): ManifestError? {
    val caps = capabilities
    return caps.tools.firstOrNull { !isToolName("wasm__${id}__$it") }?.let(ManifestError::ToolName)
        ?: caps.invoke.firstOrNull { !isToolName(it) }?.let(ManifestError::ToolName)
        ?: caps.net.firstOrNull { !isHostPattern(it) }?.let(ManifestError::NetHost)
        ?: (caps.fs.read + caps.fs.write).firstOrNull { !isFsRoot(it) }?.let(ManifestError::FsRoot)
        ?: caps.ui.render
            .firstOrNull { !isRenderTarget(it) }
            ?.let(ManifestError::RenderTarget)
}

private fun isRenderTarget(target: String): Boolean =
    target == "item:assistant_message" || (target.startsWith("tool:") && isToolName(target.removePrefix("tool:")))

private fun PluginManifest.checkMcp(): ManifestError? =
    mcp.firstNotNullOfOrNull { server ->
        // The host splits `mcp__<server>__<tool>` at the first `__`, so the server part must not contain one; a
        // one-char tool must still fit.
        val prefixed = "mcp__$id-${server.name}__x"
        when {
            "__" in server.name || !isToolName(prefixed) -> ManifestError.ToolName(server.name)
            (server.command != null) == (server.url != null) -> ManifestError.McpTransport(server.name)
            else -> null
        }
    }

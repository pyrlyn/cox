package cox.pluginhost

import cox.pluginapi.PluginManifest
import cox.protocol.Providers

/**
 * The host of a provider section that [manifest]'s `net` grant covers, or `null` (the archive's
 * `refuse_provider_hosts`). `cox_http` to a provider would skip the usage ledger and the budget, and need the key
 * inside the guest, so a plugin whose `net` covers the host of a built-in or configured provider section, or of its own
 * `[[provider]]` rows, is not loaded. A base URL that does not parse names no host.
 */
public fun providerHostInNet(
    manifest: PluginManifest,
    providers: Providers,
): String? {
    val sections = Providers.BUILTIN + providers.sections
    val bases = sections.values.map { it.baseUrl } + manifest.provider.map { it.baseUrl }
    return bases
        .mapNotNull { base -> runCatching { WebTarget.parse(base).host }.getOrNull() }
        .firstOrNull { manifest.capabilities.netAllows(it) }
}

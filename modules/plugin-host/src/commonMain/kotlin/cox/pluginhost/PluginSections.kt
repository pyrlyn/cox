package cox.pluginhost

import cox.glob.Utf8Order
import cox.pluginapi.ProviderApi
import cox.pluginapi.ProviderAuth
import cox.pluginapi.ProviderDecl
import cox.protocol.ProviderSection
import cox.protocol.Providers
import cox.protocol.Request

/**
 * The provider sections granted plugins declare (the archive's `provider::merge` and `provider::backends`). A
 * plugin's `[[provider]]` row with `api = "chat"` or `"responses"` becomes one more compatible section cox drives with
 * its own clients, no WebAssembly on that path; a row with `api = "plugin"` becomes a [PluginProvider]. Two plugins
 * claiming one name: the lower plugin id wins, so load order never decides. Every row that is skipped is a warning,
 * never a failed session.
 */
public object PluginSections {
    /**
     * The new compatible sections of [plugins]' declarative rows, by name, and a warning per row skipped. A name the
     * configuration already has, built in or added, wins over the plugin's: those sections carry knobs a plugin's row
     * cannot express.
     */
    public fun declarative(
        providers: Providers,
        plugins: List<Pair<String, List<ProviderDecl>>>,
    ): Pair<Map<String, ProviderSection>, List<String>> {
        val sections = LinkedHashMap<String, ProviderSection>()
        val owners = HashMap<String, String>()
        val warnings = ArrayList<String>()
        for ((plugin, decls) in plugins.sortedWith(compareBy(Utf8Order) { it.first })) {
            for (decl in decls) {
                val api =
                    when (decl.api) {
                        ProviderApi.Chat -> ProviderSection.API_CHAT
                        ProviderApi.Responses -> ProviderSection.API_RESPONSES
                        ProviderApi.Plugin -> continue
                    }
                val name = decl.name
                val owner = owners[name]
                when {
                    name in Providers.BUILTIN || name in providers.sections -> {
                        warnings +=
                            "plugin $plugin's provider section `$name` is shadowed by an existing `providers.$name` " +
                            "config section"
                    }

                    owner != null -> {
                        warnings += "plugin $plugin also declares provider $name; plugin $owner's section is kept"
                    }

                    // The declarative clients only ever send `Authorization: Bearer`; a section that needs
                    // `x-api-key` must use the ABI form rather than get the wrong header.
                    decl.auth == ProviderAuth.XApiKey -> {
                        warnings +=
                            "plugin $plugin's provider section `$name` asks for x-api-key auth, which the " +
                            "declarative chat/responses client cannot send; skipped"
                    }

                    else -> {
                        owners[name] = plugin
                        sections[name] =
                            ProviderSection(baseUrl = decl.baseUrl, apiKeyEnv = decl.apiKeyEnv.orEmpty(), api = api)
                    }
                }
            }
        }
        return sections to warnings
    }

    /**
     * One [PluginProvider] per `api = "plugin"` row of the started [plugins], by section name, and the warnings. A
     * missing key is a warning and a provider without auth, not a failed session. [table] is the user's
     * `[providers.<section>]` table, which replaces the row's URL, key variable, timeout and default model; [key]
     * finds a key by variable and section, `null` when there is none.
     */
    public fun served(
        plugins: List<LivePlugin>,
        key: (envVar: String, section: String) -> String?,
        table: (section: String) -> SectionTable?,
        estimate: (Request) -> Int,
    ): Pair<Map<String, PluginProvider>, List<String>> {
        val served = LinkedHashMap<String, PluginProvider>()
        val owners = HashMap<String, String>()
        val warnings = ArrayList<String>()
        for (plugin in plugins.sortedWith(compareBy(Utf8Order) { it.id })) {
            for (decl in plugin.manifest.provider.filter { it.api == ProviderApi.Plugin }) {
                val name = decl.name
                val owner = owners[name]
                val user = table(name)
                val url = user?.baseUrl?.ifEmpty { null } ?: decl.baseUrl
                val bound =
                    owner == null &&
                        plugin.env.bindProvider(name, url, header(plugin.id, decl, user, key, warnings), user?.timeout)
                when {
                    owner != null -> {
                        warnings += "plugin ${plugin.id} also declares provider $name; plugin $owner's section is kept"
                    }

                    !bound -> {
                        warnings += "plugin ${plugin.id}'s provider section `$name` has no usable base_url; skipped"
                    }

                    else -> {
                        owners[name] = plugin.id
                        served[name] = PluginProvider(name, url, plugin.host, plugin.env, estimate, user)
                    }
                }
            }
        }
        return served to warnings
    }

    // The auth header the host adds to the section's calls; a missing key variable or key is a warning and no header.
    private fun header(
        plugin: String,
        decl: ProviderDecl,
        user: SectionTable?,
        key: (String, String) -> String?,
        warnings: MutableList<String>,
    ): Pair<String, String>? {
        val keyEnv = user?.apiKeyEnv?.ifEmpty { null } ?: decl.apiKeyEnv
        val found = keyEnv?.ifEmpty { null }?.let { key(it, decl.name) }
        val section = "plugin $plugin's provider section `${decl.name}`"
        when {
            decl.auth == ProviderAuth.None -> Unit
            keyEnv.isNullOrEmpty() -> warnings += "$section has no api_key_env; built without auth"
            found == null -> warnings += "$section has no API key; built without auth"
        }
        return found?.let {
            when (decl.auth) {
                ProviderAuth.Bearer -> "authorization" to "Bearer $it"
                ProviderAuth.XApiKey -> "x-api-key" to it
                ProviderAuth.None -> null
            }
        }
    }
}

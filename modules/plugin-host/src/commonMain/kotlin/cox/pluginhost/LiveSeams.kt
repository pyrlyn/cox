package cox.pluginhost

import cox.pluginapi.Effects
import cox.pluginapi.EventBatch
import cox.pluginapi.ModelDecl
import cox.pluginapi.ProviderDecl
import cox.protocol.Advisor
import cox.protocol.Level
import cox.protocol.Request

// What the started plugins give the session besides their hooks and tools: providers, advisors and the event tap.

private val ON_EVENT = PluginExport(PluginTap.ON_EVENT, EventBatch.serializer(), Effects.serializer())

/**
 * Each started plugin that holds a `decide:` grant line as a decision-point source, by plugin id. Its call-outs run
 * through [caller], the session's.
 */
public fun LivePlugins.advisors(caller: ModelCaller?): Map<String, Advisor> =
    started
        .filter { plugin -> plugin.granted.any { it.startsWith(PluginAdvisor.GRANT_PREFIX) } }
        .associate { it.id to PluginAdvisor(it.id, it.host, it.granted, it.env, caller) }

/** Each started plugin's `[[provider]]` rows, by plugin id. */
public fun LivePlugins.providerRows(): List<Pair<String, List<ProviderDecl>>> =
    started.filter { it.manifest.provider.isNotEmpty() }.map { it.id to it.manifest.provider }

/** Each started plugin's `[[models]]` rows, by plugin id: the catalog's plugin layer. */
public fun LivePlugins.modelRows(): List<Pair<String, List<ModelDecl>>> =
    started.filter { it.manifest.models.isNotEmpty() }.map { it.id to it.manifest.models }

/**
 * The provider sections the started plugins serve (`api = "plugin"`), by name, and a warning for each row that
 * is skipped. See [PluginSections.served].
 */
public fun LivePlugins.providers(
    key: (envVar: String, section: String) -> String?,
    table: (section: String) -> SectionTable?,
    estimate: (Request) -> Int,
): Pair<Map<String, PluginProvider>, List<String>> = PluginSections.served(started, key, table, estimate)

/**
 * The session's event tap over the started plugins: each gets the kinds it subscribed to and was granted, an
 * `Effects.redraw` asks [redraw] with its id, and after each event the queued notices go to [notices]. Offers
 * only fold [context] until [PluginTap.start].
 */
public fun LivePlugins.tap(
    redraw: (String) -> Unit,
    notices: (List<Pair<Level, String>>) -> Unit,
): PluginTap {
    val tap = PluginTap(context, ::takeNotices, notices)
    for (plugin in started) {
        val kinds = PluginTap.subscriptions(plugin.init?.subscribe.orEmpty(), plugin.granted)
        val consumer = Consumer { plugin.host.call(Lane.EVENT, ON_EVENT, it, PluginTap.BATCH_DEADLINE) }
        tap.attach(plugin.id, consumer, plugin.env, kinds, redraw)
    }
    return tap
}

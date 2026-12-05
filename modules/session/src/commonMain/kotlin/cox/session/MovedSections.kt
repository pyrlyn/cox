package cox.session

import cox.protocol.Config
import cox.protocol.Providers
import cox.protocol.TierConfig
import cox.protocol.Tiers

/**
 * Provider sections that were built in and now belong to a plugin (the archive's `legacy_tier.rs`): a config written
 * while Jev was built in names `typesafe`, which without the `jev` plugin has no client, and opening would fail on it.
 * Here and not in the router, which stays a pure function of a settled config.
 */
internal object MovedSections {
    private class Moved(
        val section: String,
        val plugin: String,
        val name: String,
    )

    private val MOVED = listOf(Moved(Providers.TYPESAFE, "jev", "Jev"))

    /** Why [section], which moved to a plugin, has no client: that plugin is not loaded. */
    fun notLoaded(section: String): SessionError =
        SessionError.PluginNotLoaded(section, MOVED.firstOrNull { it.section == section }?.plugin ?: section)

    /**
     * [config] with every tier that names a moved section no loaded plugin serves put on [defaults]' provider and
     * model; the tier's effort, thinking and limits stay the user's. One notice per section moved.
     */
    fun fallBack(
        config: Config,
        served: Set<String>,
        defaults: Tiers = Tiers(),
    ): Pair<Config, List<String>> {
        var tiers = config.tiers
        val notices = ArrayList<String>()
        for (moved in MOVED.filter { it.section !in served }) {
            val cheap = taken(tiers.cheap, defaults.cheap, moved.section)
            val code = taken(tiers.code, defaults.code, moved.section)
            val think = taken(tiers.think, defaults.think, moved.section)
            if (cheap != tiers.cheap || code != tiers.code || think != tiers.think) {
                tiers = tiers.copy(cheap = cheap, code = code, think = think)
                notices += "${moved.name} moved to a plugin: ${installPointer(moved.plugin)}"
            }
        }
        return config.copy(tiers = tiers) to notices
    }

    private fun taken(
        tier: TierConfig,
        default: TierConfig,
        section: String,
    ): TierConfig =
        if (tier.provider != section || default.provider == section) {
            tier
        } else {
            tier.copy(provider = default.provider, model = default.model)
        }
}

/** What to do when a moved section's [plugin] is not loaded: build its package and install it. */
internal fun installPointer(plugin: String): String = "build `plugins/$plugin` and run `cox plugin install <dir>`"

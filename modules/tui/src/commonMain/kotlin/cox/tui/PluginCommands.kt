package cox.tui

private const val PLUGIN_USAGE = "/plugin <new|update|remove|list|reload> ..."
private const val PLUGIN_NEW_USAGE = "/plugin new <name> [--lang <lang>] [--with <cap,...>]"
private const val PLUGIN_UPDATE_USAGE = "/plugin update [<id>...] [--all] [--check] [--rollback]"
private const val PLUGIN_REMOVE_USAGE = "/plugin remove <id> [--keep-data]"
internal const val FLAG_AND_VALUE = 2

/**
 * `/plugin <action> ...`. The flags mirror `cox plugin`'s. An unknown flag is ignored rather than refused: the code
 * that scaffolds or updates a plugin is the one place that validates names, languages and capabilities.
 */
internal object PluginCommands {
    fun parse(args: List<String>): CommandAction {
        val rest = args.drop(1)
        return when (args.firstOrNull()) {
            "new" -> {
                new(rest)
            }

            "update" -> {
                update(rest)
            }

            "remove" -> {
                rest.firstOrNull()?.let { CommandAction.PluginRemove(it, "--keep-data" in rest) }
                    ?: CommandAction.Notice(PLUGIN_REMOVE_USAGE)
            }

            "list" -> {
                CommandAction.PluginList("--json" in rest)
            }

            "reload" -> {
                CommandAction.Screen.PluginReload
            }

            else -> {
                CommandAction.Notice(PLUGIN_USAGE)
            }
        }
    }

    /** `--lang` and `--with` may come in either order after the name. */
    private fun new(args: List<String>): CommandAction {
        val name = args.firstOrNull() ?: return CommandAction.Notice(PLUGIN_NEW_USAGE)
        var lang: String? = null
        var with = emptyList<String>()
        var i = 1
        while (i < args.size) {
            val value = args.getOrNull(i + 1)
            i +=
                when (args[i]) {
                    "--lang" -> {
                        lang = value
                        FLAG_AND_VALUE
                    }

                    "--with" -> {
                        with = value?.split(',').orEmpty()
                        FLAG_AND_VALUE
                    }

                    else -> {
                        1
                    }
                }
        }
        return CommandAction.PluginNew(name, lang, with)
    }

    /** Needs at least one id or `--all`, and not both, the same shape `cox plugin update` enforces. */
    private fun update(args: List<String>): CommandAction {
        val flags = setOf("--all", "--check", "--rollback")
        val ids = args.filter { it !in flags }
        val all = "--all" in args
        return if (all == ids.isEmpty()) {
            CommandAction.PluginUpdate(ids, all, "--check" in args, "--rollback" in args)
        } else {
            CommandAction.Notice(PLUGIN_UPDATE_USAGE)
        }
    }
}

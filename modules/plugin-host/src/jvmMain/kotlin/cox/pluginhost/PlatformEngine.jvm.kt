package cox.pluginhost

// The JVM target only runs common tests; kwa is native only.
internal actual fun platformEngine(): PluginEngine? = null

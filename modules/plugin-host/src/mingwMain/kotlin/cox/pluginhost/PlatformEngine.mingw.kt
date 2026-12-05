package cox.pluginhost

// kwa has no mingwX64 target yet (kwa#16): plugins wait for it on Windows.
internal actual fun platformEngine(): PluginEngine? = null

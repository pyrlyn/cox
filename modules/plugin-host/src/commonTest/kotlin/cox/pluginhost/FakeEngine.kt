package cox.pluginhost

/** An instance whose exports answer through [answer]; any export outside [exports] is absent. */
internal class FakeInstance(
    private val exports: Set<String> = setOf(PluginHost.INIT_EXPORT),
    private val answer: (export: String, input: ByteArray, gas: Long) -> ByteArray = { _, input, _ -> input },
) : PluginInstance {
    override fun exports(export: String): Boolean = export in exports

    override fun call(
        export: String,
        input: ByteArray,
        gas: Long,
    ): ByteArray? = if (export in exports) answer(export, input, gas) else null
}

/** An engine that records what it was asked to load and hands out [instance]. */
internal class FakeEngine(
    private val instance: PluginInstance = FakeInstance(),
) : PluginEngine {
    var setup: InstanceSetup? = null
        private set

    override fun load(
        wasm: ByteArray,
        setup: InstanceSetup,
    ): PluginInstance {
        this.setup = setup
        return instance
    }
}

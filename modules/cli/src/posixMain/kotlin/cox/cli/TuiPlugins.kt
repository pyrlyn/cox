package cox.cli

import cox.pluginapi.RenderItemIn
import cox.pluginhost.PluginError
import cox.pluginhost.PluginNewException
import cox.pluginhost.PluginUi
import cox.pluginhost.capabilityList
import cox.pluginhost.scaffold
import cox.pluginhost.writeGrant
import cox.pluginhost.writeScaffold
import cox.protocol.Config
import cox.protocol.CoxJson
import cox.protocol.GrantScope
import cox.protocol.ItemKind
import cox.protocol.StoreException
import cox.protocol.ToolCall
import cox.protocol.ToolResult
import cox.session.GrantAsk
import cox.session.Opened
import cox.tui.Cmd
import cox.tui.GrantDecision
import cox.tui.Msg
import cox.tui.PluginGrantDialog
import cox.tui.PluginMgmtRequest
import cox.tui.PluginMsg
import cox.tui.PluginRequest
import cox.tui.RenderSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.launch
import kotlinx.io.IOException
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem

/**
 * The terminal's side of the session's plugins (the archive's `plugin_ui::serve` and `run_plugin_mgmt`): it tells
 * the state what each plugin may show, serves the state's [PluginRequest]s one at a time off the loop's thread, and
 * runs the grant dialog's yes and `/plugin`'s management through the code `cox plugin` runs.
 */
internal class TuiPlugins(
    private val opened: Opened,
    private val config: Config,
    private val place: RunPlace,
    private val work: CoroutineScope,
    private val inbox: SendChannel<Msg>,
) {
    private val requests = Channel<PluginRequest>(Channel.UNLIMITED)
    private val asks: Map<String, GrantAsk> = opened.grantAsks.associateBy { it.plugin.id }

    /** Declares the started plugins, binds their redraws, opens the grant asks and starts serving requests. */
    fun start() {
        val ui = opened.pluginUi
        ui?.declares()?.forEach {
            inbox.trySend(Msg.Plugin(PluginMsg.Declare(it.plugin, it.slots, it.commands, it.keys, it.renderers)))
        }
        opened.pluginRedraws?.bind { inbox.trySend(Msg.Plugin(PluginMsg.Redraw(it))) }
        if (asks.isNotEmpty()) inbox.trySend(Msg.PluginGrants(asks.values.map(::dialog)))
        if (ui != null) work.launch { serve(ui) }
    }

    /** Unbinds the redraws, which outlive this loop when the session is reopened, and ends the service. */
    fun close() {
        opened.pluginRedraws?.bind(null)
        requests.close()
    }

    /** Takes [cmd] if it is a plugin's; false leaves it to the other commands. */
    fun perform(cmd: Cmd): Boolean {
        when (cmd) {
            is Cmd.Plugin -> requests.trySend(cmd.request)
            is Cmd.PluginGrant -> work.launch { grant(cmd.decision) }
            is Cmd.PluginMgmt -> work.launch { manage(cmd.request) }
            else -> return false
        }
        return true
    }

    // A slow render holds the next request, so what piled up behind it is served once each, in order.
    private suspend fun serve(ui: PluginUi) {
        for (first in requests) {
            val batch = linkedSetOf(first)
            while (true) batch += requests.tryReceive().getOrNull() ?: break
            for (request in batch) inbox.send(Msg.Plugin(answer(ui, request)))
        }
    }

    private suspend fun answer(
        ui: PluginUi,
        request: PluginRequest,
    ): PluginMsg =
        when (request) {
            is PluginRequest.Render -> {
                val slot = request.input.slot
                ui.render(request.plugin, request.input)?.let { PluginMsg.Rendered(request.plugin, slot, it) }
                    ?: PluginMsg.Missed(request.plugin, slot)
            }

            is PluginRequest.Command -> {
                PluginMsg.Command(request.plugin, ui.command(request.plugin, request.name, request.args))
            }

            is PluginRequest.Key -> {
                PluginMsg.Command(request.plugin, ui.key(request.plugin, request.name))
            }

            is PluginRequest.RenderItem -> {
                PluginMsg.ItemRendered(request.cell, ui.renderItem(request.plugin, itemInput(request)))
            }

            // A stop has no answer of its own; a redraw asks again only for what is on screen, which now misses.
            is PluginRequest.Stop -> {
                ui.stop(request.plugin)
                PluginMsg.Redraw(request.plugin)
            }
        }

    // The state already said the grant was given; only a store that refuses it is worth a line.
    private suspend fun grant(decision: GrantDecision) {
        val ask = asks[decision.pluginId] ?: return
        try {
            PluginCli(config, place).withStore { store ->
                val stored = storedOrNone { store.grantGet(decision.pluginId, decision.scope, decision.digest) }
                val source = stored?.source ?: defaultSource(ask.plugin)
                store.writeGrant(decision.pluginId, decision.scope, decision.digest, decision.capabilities, source)
            }
        } catch (failed: StoreException) {
            inbox.send(Msg.PluginMgmt("could not grant ${decision.pluginId}: ${failed.message}", failed = true))
        }
    }

    private suspend fun manage(request: PluginMgmtRequest) {
        val lines = ArrayList<String>()
        val failed =
            try {
                !run(request, lines)
            } catch (error: PluginCommandException) {
                lines += error.message.orEmpty()
                true
            } catch (error: PluginNewException) {
                lines += error.message.orEmpty()
                true
            } catch (error: StoreException) {
                lines += error.message.orEmpty()
                true
            } catch (error: IOException) {
                lines += error.message.orEmpty()
                true
            }
        inbox.send(Msg.PluginMgmt(lines.joinToString("\n"), failed))
    }

    // What `cox plugin` would print goes to [lines]; a question is never asked, as the state confirmed already.
    private suspend fun run(
        request: PluginMgmtRequest,
        lines: MutableList<String>,
    ): Boolean {
        if (!place.host.devices.plugins) {
            lines += PluginError.Unavailable().message.orEmpty()
            return false
        }
        val console = LinesConsole(lines)
        val host = Host(console, place.host.environment, place.host.cwd, devices = place.host.devices)
        val cli = PluginCli(config, RunPlace(place.cwd, place.home, host))
        return when (request) {
            is PluginMgmtRequest.New -> {
                val dir = Path(SystemFileSystem.resolve(place.cwd), request.name)
                writeScaffold(dir.toString(), scaffold(request.name, request.lang, request.with))
                lines += "scaffolded ${request.name} in $dir"
                true
            }

            is PluginMgmtRequest.Update -> {
                val args = UpdateArgs(request.ids, request.all, request.check, request.rollback, yes = true)
                cli.update(args) == EXIT_OK
            }

            is PluginMgmtRequest.Remove -> {
                (cli.remove(request.id, request.keepData, yes = true) == EXIT_OK).also { removed ->
                    if (removed) requests.trySend(PluginRequest.Stop(request.id))
                }
            }

            is PluginMgmtRequest.Listing -> {
                cli.list(request.json) == EXIT_OK
            }
        }
    }

    private class LinesConsole(
        private val lines: MutableList<String>,
    ) : Console {
        override fun out(line: String) {
            lines += line
        }

        override fun err(line: String) {
            lines += line
        }

        override fun write(text: String) {
            lines += text
        }
    }

    private companion object {
        // The ABI's width is a u16; a terminal is never that wide, so the clamp only guards the conversion.
        fun itemInput(request: PluginRequest.RenderItem): RenderItemIn {
            val (call, result) =
                when (val source = request.source) {
                    is RenderSource.Tool -> {
                        CoxJson.encodeToJsonElement(ToolCall.serializer(), source.call) to
                            CoxJson.encodeToJsonElement(ToolResult.serializer(), source.result)
                    }

                    is RenderSource.Assistant -> {
                        val item: ItemKind = ItemKind.AssistantMessage(source.text)
                        null to CoxJson.encodeToJsonElement(ItemKind.serializer(), item)
                    }
                }
            val width = request.width.coerceIn(0, UShort.MAX_VALUE.toInt()).toUShort()
            return RenderItemIn(request.target, call, result, width)
        }

        fun dialog(ask: GrantAsk): PluginGrantDialog =
            PluginGrantDialog(
                pluginId = ask.plugin.id,
                digest = ask.digest,
                scope = ask.scope,
                capabilities = capabilityList(ask.manifest),
                name = ask.manifest.name,
                description = ask.manifest.description,
                added = ask.added,
                removed = ask.removed,
                repo = (ask.scope as? GrantScope.Project)?.root,
                dev = ask.plugin.dev,
            )
    }
}

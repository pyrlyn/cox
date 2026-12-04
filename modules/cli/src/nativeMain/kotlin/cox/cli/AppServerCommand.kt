package cox.cli

import cli.CommandBuilder
import cox.app.App
import cox.app.ServeMode
import cox.app.ServerHost
import cox.app.ServerStreams
import cox.app.Workspace
import cox.app.serve
import cox.app.thisHost
import cox.config.findGitRoot
import cox.protocol.LinuxBackend
import cox.protocol.StoreException
import cox.sandbox.backend
import cox.session.hostMachine
import cox.store.SqliteStore
import kotlinx.io.files.Path

internal const val APP_SERVER = "app-server"

/**
 * `cox app-server --stdio`: the app-server protocol for one client on stdin and stdout. stdio is the only transport,
 * so the flag is required and a later transport gets its own.
 */
internal fun CommandBuilder.appServerCommand() {
    subcommand(APP_SERVER) {
        doc("Serve this machine's sessions to a remote desktop app (T52.19).")
        flag("stdio") {
            required = true
            doc("Serve on stdin and stdout (what `ssh <host> cox app-server --stdio` runs).")
        }
    }
}

/**
 * Serves the client on [host]'s stdin and stdout until stdin ends. Only protocol lines reach stdout; an error that
 * stops serving goes to stderr as every command's does.
 */
internal suspend fun appServer(
    home: Path,
    host: Host,
): Int {
    val store =
        try {
            SqliteStore.open(home)
        } catch (e: StoreException) {
            return fail(e.message.orEmpty(), host.console)
        }
    try {
        val (serverHost, events) = ServerHost.channel()
        // `auto`, as `doctor` reports it: the per-project `linux_backend` is not known before a session opens.
        val sandbox = backend(hostMachine().host, LinuxBackend.AUTO)?.id
        val app = App(serverHost, Workspace(store, ::projectOf), thisHost(COX_VERSION, sandbox))
        serve(app, ServeMode.CLIENT, events, ServerStreams(host.stdin) { host.console.out(it.removeSuffix("\n")) })
    } finally {
        store.close()
    }
    return EXIT_OK
}

/** The project a working directory belongs to, as the sidebar groups it: its git checkout, else itself. */
private fun projectOf(cwd: String): String = findGitRoot(Path(cwd))?.toString() ?: cwd

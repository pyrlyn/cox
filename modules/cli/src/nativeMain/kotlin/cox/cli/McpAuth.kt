package cox.cli

import cox.mcp.Connections
import cox.mcp.Prompt
import cox.mcp.ToolTrust
import cox.mcp.skippedServer
import cox.protocol.Config
import cox.sanitize.sanitize
import cox.sanitize.scrub
import cox.session.McpServers
import cox.session.StoreTrust
import cox.session.hostMachine
import cox.store.SqliteStore
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import cox.mcp.login as oauthLogin

/**
 * `cox mcp login|logout|trust|list`: the servers this folder has in effect, outside a session, so a headless start
 * never has to log in and a person approves tool definitions before a session offers them.
 */
internal class McpAuth(
    private val config: Config,
    private val place: RunPlace,
) {
    private val console = place.host.console

    private fun servers(login: Prompt? = null): McpServers =
        McpServers(config, place.places(), hostMachine(), place.mcpHost(login))

    /** The OAuth flow in the browser for one HTTP server; the token lands in the keyring. */
    suspend fun login(server: String): Int =
        coroutineScope {
            val host = place.mcpHost()
            val url = httpUrl(server)
            val prompt =
                Prompt { at ->
                    console.err("cox: mcp login: open $at")
                    launch { if (!host.opener.open(at)) console.err("cox: no browser found; open the URL by hand") }
                }
            oauthLogin(url, host.secrets.store(server), prompt, host.platform)
            console.out("logged in to `$server`; the token is in the keyring (cox/mcp/$server)")
            EXIT_OK
        }

    suspend fun logout(server: String): Int {
        place
            .mcpHost()
            .secrets
            .store(server)
            .clear()
        console.out("logged out of `$server`")
        return EXIT_OK
    }

    /**
     * With [server], approves its current tool hashes, a changed one included: this command is the person accepting
     * the definition in front of them. Without, lists the tools not approved yet.
     */
    suspend fun trust(server: String?): Int {
        val servers = servers()
        if (server != null && server !in servers.discovered().servers) throw Refused("no MCP server named `$server`")
        val store = SqliteStore.open(place.home)
        try {
            val connected = servers.connect(store, only = server)
            try {
                if (server == null) pending(connected) else approve(server, connected, StoreTrust(store))
            } finally {
                connected.clients.forEach { it.close() }
            }
        } finally {
            store.close()
        }
        return EXIT_OK
    }

    /** One line per server: its name, `stdio` or `http`, and the file or layer it came from. */
    fun list(): Int {
        val found = servers().discovered()
        found.notices.forEach { console.err("cox: ${shown(it)}") }
        if (found.servers.isEmpty()) console.out("no MCP servers")
        for ((name, server) in found.servers.toList().sortedBy { it.first }) {
            val transport = if (server.url != null) "http" else "stdio"
            console.out("$name $transport ${found.sources[name].orEmpty()}")
        }
        return EXIT_OK
    }

    private fun httpUrl(server: String): String {
        val found = servers().discovered().servers[server] ?: throw Refused("no MCP server named `$server`")
        return found.url ?: throw Refused("`$server` is a stdio server; only HTTP servers use OAuth")
    }

    private suspend fun approve(
        server: String,
        connected: Connections,
        trust: StoreTrust,
    ) {
        val skipped =
            connected.notices.firstNotNullOfOrNull { notice ->
                skippedServer(notice)?.takeIf {
                    it.first ==
                        server
                }
            }
        if (skipped != null) throw Refused("mcp server `${skipped.first}` skipped: ${shown(skipped.second)}")
        connected.listed.forEach { trust.mcpTrustApprove(it.server, it.name, it.hash) }
        console.out("trusted ${connected.listed.size} tools on `$server`")
    }

    private fun pending(connected: Connections) {
        connected.notices.forEach { console.err("cox: ${shown(it)}") }
        val waiting =
            connected.listed
                .filter {
                    it.trust != ToolTrust.APPROVED
                }.sortedWith(compareBy({ it.server }, { it.name }))
        if (waiting.isEmpty()) console.out("no pending or changed MCP tools")
        waiting.forEach { console.out("${it.trust.name.lowercase()} ${it.server} ${it.name}") }
    }
}

// A server's own words reach the terminal: no secrets, no control sequences.
private fun shown(text: String): String = sanitize(scrub(text))

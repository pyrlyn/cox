package cox.mcp

import cox.jsonrpc.Peer
import cox.jsonrpc.RequestHandler
import cox.jsonrpc.RpcTransport
import kotlinx.coroutines.CoroutineScope

/** How MCP withdraws a request either side gave up on. */
private const val CANCELLED = "notifications/cancelled"

/** A JSON-RPC peer that speaks MCP's cancellation; not started yet. */
internal fun mcpPeer(
    transport: RpcTransport,
    scope: CoroutineScope,
    handler: RequestHandler,
): Peer = Peer(transport, scope, handler, CANCELLED)

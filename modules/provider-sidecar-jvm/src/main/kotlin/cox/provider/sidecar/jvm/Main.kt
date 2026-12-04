package cox.provider.sidecar.jvm

import cox.jsonrpc.LineTransport
import cox.jsonrpc.Peer
import cox.jsonrpc.RpcTransport
import cox.provider.sidecar.SidecarProtocol
import io.ktor.client.HttpClient
import io.ktor.client.engine.java.Java
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import java.io.FileDescriptor
import java.io.FileOutputStream
import kotlin.system.exitProcess

/** Serves cox over stdin and stdout until cox closes stdin. */
public fun main() {
    // Stdout is the wire alone: a line a library prints there would break the stream, so it goes to stderr instead.
    val wire = FileOutputStream(FileDescriptor.out)
    System.setOut(System.err)
    HttpClient(Java).use { http -> runBlocking { serve(LineTransport(StdioPipe(System.`in`, wire)), http) } }
    // The JDK HTTP client keeps threads that would hold the JVM up after cox has gone.
    exitProcess(0)
}

/** Answers [transport] until it ends, making the calls with [http]. */
internal suspend fun serve(
    transport: RpcTransport,
    http: HttpClient,
): Unit =
    coroutineScope {
        val server = SidecarServer(http)
        val peer = Peer(transport, this, server, SidecarProtocol.CANCEL)
        server.attach(peer)
        peer.start()
        peer.reader.join()
    }

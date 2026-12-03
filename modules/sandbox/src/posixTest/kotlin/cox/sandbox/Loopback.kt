package cox.sandbox

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UnsafeNumber
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.value
import platform.posix.AF_INET
import platform.posix.SOCK_STREAM
import platform.posix.bind
import platform.posix.getsockname
import platform.posix.listen
import platform.posix.sockaddr_in
import platform.posix.socket
import platform.posix.socklen_tVar

private const val BACKLOG = 4
private const val BYTE = 8
private const val LOW_BYTE = 0xFF

/** 127.0.0.1 and port 0 (the kernel picks one) in [address]; the layout differs between macOS and Linux. */
@OptIn(ExperimentalForeignApi::class)
expect fun loopbackAny(address: sockaddr_in)

/**
 * A TCP listener on 127.0.0.1, so a network test needs no outside host: a command that reaches [port] leaves a
 * connection in the backlog, which [reached] sees without accepting it.
 */
@OptIn(ExperimentalForeignApi::class, UnsafeNumber::class)
class Loopback : AutoCloseable {
    private val fd: Int = socket(AF_INET, SOCK_STREAM, 0)
    val port: Int

    init {
        check(fd >= 0) { "socket" }
        port =
            memScoped {
                val address = alloc<sockaddr_in>()
                loopbackAny(address)
                val size = alloc<socklen_tVar>()
                size.value = sizeOf<sockaddr_in>().convert()
                check(bind(fd, address.ptr.reinterpret(), size.value) == 0) { "bind" }
                check(listen(fd, BACKLOG) == 0) { "listen" }
                check(getsockname(fd, address.ptr.reinterpret(), size.ptr) == 0) { "getsockname" }
                // The port is in network byte order.
                val raw = address.sin_port.toInt()
                ((raw and LOW_BYTE) shl BYTE) or (raw shr BYTE)
            }
    }

    /** Whether a connection is waiting. */
    fun reached(): Boolean = readable(fd, 0)

    override fun close() {
        closeDescriptor(fd)
    }
}

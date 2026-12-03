package cox.sandbox

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.convert
import kotlinx.cinterop.sizeOf
import platform.posix.AF_INET
import platform.posix.sockaddr_in

/** 127.0.0.1 as `s_addr` holds it on a little-endian host: the bytes 127, 0, 0, 1 in memory order. */
private const val LOOPBACK = 0x0100007Fu

@OptIn(ExperimentalForeignApi::class)
actual fun loopbackAny(address: sockaddr_in) {
    address.sin_len = sizeOf<sockaddr_in>().convert()
    address.sin_family = AF_INET.convert()
    address.sin_port = 0u
    address.sin_addr.s_addr = LOOPBACK
}

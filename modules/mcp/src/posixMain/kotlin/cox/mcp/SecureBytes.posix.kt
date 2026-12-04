@file:OptIn(ExperimentalForeignApi::class)

package cox.mcp

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.posix.O_RDONLY
import platform.posix.close
import platform.posix.open
import platform.posix.read

// `/dev/urandom` is the one secure source macOS and Linux both have under the same name.
internal actual fun secureBytes(count: Int): ByteArray {
    val bytes = ByteArray(count)
    val fd = open("/dev/urandom", O_RDONLY)
    check(fd >= 0) { "cannot open /dev/urandom" }
    try {
        var got = 0
        bytes.usePinned { pinned ->
            while (got < count) {
                val n = read(fd, pinned.addressOf(got), (count - got).convert()).toInt()
                check(n > 0) { "cannot read /dev/urandom" }
                got += n
            }
        }
    } finally {
        close(fd)
    }
    return bytes
}

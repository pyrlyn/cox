@file:OptIn(ExperimentalForeignApi::class)

package cox.mcp

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import platform.windows.BCRYPT_USE_SYSTEM_PREFERRED_RNG
import platform.windows.BCryptGenRandom

internal actual fun secureBytes(count: Int): ByteArray {
    val bytes = ByteArray(count)
    val status =
        bytes.usePinned { pinned ->
            BCryptGenRandom(
                null,
                pinned.addressOf(0).reinterpret(),
                count.convert(),
                BCRYPT_USE_SYSTEM_PREFERRED_RNG.convert(),
            )
        }
    check(status == 0) { "BCryptGenRandom failed: $status" }
    return bytes
}

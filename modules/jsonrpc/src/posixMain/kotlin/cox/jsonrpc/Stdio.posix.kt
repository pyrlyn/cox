@file:OptIn(ExperimentalForeignApi::class)

package cox.jsonrpc

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.posix.STDIN_FILENO
import platform.posix.STDOUT_FILENO
import platform.posix.read
import platform.posix.write

internal actual fun stdinRead(buffer: ByteArray): Int =
    buffer.usePinned { read(STDIN_FILENO, it.addressOf(0), buffer.size.convert()).toInt() }

internal actual fun stdoutWrite(
    bytes: ByteArray,
    offset: Int,
): Int = bytes.usePinned { write(STDOUT_FILENO, it.addressOf(offset), (bytes.size - offset).convert()).toInt() }

@file:OptIn(ExperimentalForeignApi::class)

package cox.jsonrpc

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.posix.read
import platform.posix.write

private const val STDIN = 0
private const val STDOUT = 1

internal actual fun stdinRead(buffer: ByteArray): Int =
    buffer.usePinned { read(STDIN, it.addressOf(0), buffer.size.convert()) }

internal actual fun stdoutWrite(
    bytes: ByteArray,
    offset: Int,
): Int = bytes.usePinned { write(STDOUT, it.addressOf(offset), (bytes.size - offset).convert()) }

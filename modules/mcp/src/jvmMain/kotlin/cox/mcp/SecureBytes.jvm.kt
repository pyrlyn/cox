package cox.mcp

import java.security.SecureRandom

private val random = SecureRandom()

internal actual fun secureBytes(count: Int): ByteArray = ByteArray(count).also { random.nextBytes(it) }

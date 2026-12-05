package cox.cli

import fs.joinPath
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import platform.posix.getenv

private const val FIXTURES = "COX_PLUGIN_FIXTURES"

/** The committed fixture plugin [id], built from the archive's sources, as the build hands its folder in. */
@OptIn(ExperimentalForeignApi::class)
internal fun pluginFixture(id: String): String =
    joinPath(getenv(FIXTURES)?.toKString() ?: error("$FIXTURES is not set"), id).toString()

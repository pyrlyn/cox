@file:OptIn(ExperimentalForeignApi::class)

package cox.serve

import cox.serve.unix.cox_connect_unix
import cox.serve.unix.cox_listen_unix
import cox.serve.unix.cox_sun_path_size
import fs.FileLock
import fs.TempDir
import fs.createDir
import fs.linkMode
import fs.listDir
import fs.setMode
import fs.symlink
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.coroutines.runBlocking
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.writeString
import platform.posix.AF_UNIX
import platform.posix.SOCK_STREAM
import platform.posix.close
import platform.posix.socketpair
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val PERMISSIONS = 0x1FF

/** The run directory as `bind` makes it, for the tests that put something in it first. */
private fun runDir(home: TempDir): Path = Path(home.path, "run").also { createDir(it) }.also { setMode(it, 0x1C0) }

/**
 * Another process holding `run/serve.lock`: a second open file description, which flock treats as a separate owner
 * even in this process.
 */
private fun holdServeLock(
    run: Path,
    text: String,
): FileLock {
    val path = Path(run, "serve.lock")
    SystemFileSystem.sink(path).buffered().use { it.writeString(text) }
    return checkNotNull(FileLock.tryExclusive(path.toString()))
}

/** The socket's tests in the archive's `socket.rs`. */
class SocketTest {
    @Test
    fun aSecondSupervisorIsRefusedNamingTheHolder() =
        runBlocking<Unit> {
            TempDir.create().use { home ->
                val run = runDir(home)
                holdServeLock(run, """{"pid":4242,"surface":"serve","since":"2026-10-17T00:00:00Z"}""").use {
                    val error = assertFailsWith<SocketException.Busy> { bind(home.path) }
                    assertEquals(4242, error.holder.pid)
                    assertTrue(error.message.orEmpty().contains("pid 4242"), error.message)
                    assertFalse(SystemFileSystem.exists(Path(run, "serve.sock")), "a loser binds nothing")
                }
            }
        }

    @Test
    fun aStaleSocketIsReplaced() =
        runBlocking<Unit> {
            TempDir.create().use { home ->
                val run = runDir(home)
                // A crashed supervisor's socket: the file outlives its listener.
                close(cox_listen_unix(Path(run, "serve.sock").toString()))
                val bound = bind(home.path)
                val client = cox_connect_unix(bound.path.toString())
                assertTrue(client >= 0, "the new listener answers, not the stale file")
                close(client)
                bound.close()
            }
        }

    @Test
    fun aRunDirOpenToOthersIsRefused() =
        runBlocking<Unit> {
            TempDir.create().use { home ->
                val run = Path(home.path, "run")
                createDir(run)
                setMode(run, 0x1E8)
                val error = assertFailsWith<SocketException.RunDir> { bind(home.path) }
                val message = error.message.orEmpty()
                assertTrue(message.contains(run.toString()), message)
                assertTrue(message.contains("0750"), message)
            }
        }

    @Test
    fun aSymlinkedRunDirIsRefused() =
        runBlocking<Unit> {
            TempDir.create().use { home ->
                TempDir.create().use { elsewhere ->
                    setMode(elsewhere.path, 0x1C0)
                    symlink(elsewhere.path, Path(home.path, "run"))
                    assertFailsWith<SocketException.RunDir> { bind(home.path) }
                    assertTrue(listDir(elsewhere.path).isEmpty(), "nothing was written through the link")
                }
            }
        }

    @Test
    fun aPathOverSunPathIsRefused() =
        runBlocking<Unit> {
            TempDir.create().use { base ->
                val home = Path(base.path, "h".repeat(cox_sun_path_size()))
                val error = assertFailsWith<SocketException.PathTooLong> { bind(home) }
                assertTrue(error.message.orEmpty().contains(cox_sun_path_size().toString()), error.message)
                assertFalse(SystemFileSystem.exists(home), "a refusal creates nothing, and never falls back to /tmp")
            }
        }

    @Test
    fun theSocketIsOwnerOnly() =
        runBlocking<Unit> {
            TempDir.create().use { home ->
                val bound = bind(home.path)
                assertEquals(0x180, linkMode(bound.path)?.and(PERMISSIONS))
                assertEquals(0x1C0, linkMode(Path(home.path, "run"))?.and(PERMISSIONS))
                bound.close()
            }
        }

    @Test
    fun admitRefusesAnotherUid() {
        assertTrue(admit(501u, 501u))
        assertFalse(admit(502u, 501u))
        assertFalse(admit(0u, 501u), "root gets no exception")
    }

    @Test
    fun admitPeerChecksTheConnectedUid() {
        memScoped {
            val pair = allocArray<IntVar>(2)
            assertEquals(0, socketpair(AF_UNIX, SOCK_STREAM, 0, pair))
            assertTrue(admitPeer(pair[0], ownUid()))
            assertFalse(admitPeer(pair[0], ownUid() + 1u))
            close(pair[0])
            close(pair[1])
        }
    }
}

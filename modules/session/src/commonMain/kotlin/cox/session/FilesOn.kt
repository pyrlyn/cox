package cox.session

import cox.sandbox.ConfinedFiles
import cox.sandbox.DirEntry
import cox.sandbox.FileInfo
import cox.sandbox.StagedWrite
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * [files] with every suspending call moved to [dispatcher]. The platform's confined files make blocking system
 * calls, which would otherwise hold the thread the session's events are printed from. [ConfinedFiles.confine] is
 * left where it is called: it is not suspending.
 */
public class FilesOn(
    private val files: ConfinedFiles,
    private val dispatcher: CoroutineDispatcher,
) : ConfinedFiles {
    override fun confine(
        roots: List<String>,
        cwd: String,
        input: String,
    ): String = files.confine(roots, cwd, input)

    override suspend fun read(
        roots: List<String>,
        path: String,
    ): ByteArray = withContext(dispatcher) { files.read(roots, path) }

    override suspend fun write(
        roots: List<String>,
        path: String,
        bytes: ByteArray,
    ): Unit = withContext(dispatcher) { files.write(roots, path, bytes) }

    override suspend fun stage(
        roots: List<String>,
        path: String,
        bytes: ByteArray,
    ): StagedWrite = Staged(withContext(dispatcher) { files.stage(roots, path, bytes) }, dispatcher)

    override suspend fun remove(
        roots: List<String>,
        path: String,
    ): Unit = withContext(dispatcher) { files.remove(roots, path) }

    override suspend fun list(
        roots: List<String>,
        path: String,
    ): List<DirEntry> = withContext(dispatcher) { files.list(roots, path) }

    override suspend fun info(
        roots: List<String>,
        path: String,
    ): FileInfo = withContext(dispatcher) { files.info(roots, path) }

    private class Staged(
        private val staged: StagedWrite,
        private val dispatcher: CoroutineDispatcher,
    ) : StagedWrite {
        override suspend fun commit(): Unit = withContext(dispatcher) { staged.commit() }

        override fun close(): Unit = staged.close()
    }
}

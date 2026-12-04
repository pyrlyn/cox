package cox.config

import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The project a session's presence names: one per repository, whichever of its worktrees the session runs in. */
class MainCheckoutTest {
    @Test
    fun aLinkedWorktreeBelongsToItsMainCheckout() =
        scratch { root ->
            val main = Path(root, "repo")
            // What `git worktree add` leaves: a `.git` file naming the worktree's folder, whose `commondir` leads back.
            write(Path(main, ".git", "worktrees", "wt", "commondir"), "../..\n")
            val worktree = Path(root, "trees", "wt")
            write(Path(worktree, ".git"), "gitdir: $main/.git/worktrees/wt\n")
            val inner = Path(worktree, "src")
            SystemFileSystem.createDirectories(inner)
            assertEquals(SystemFileSystem.resolve(main), findMainCheckout(inner))
            assertEquals(SystemFileSystem.resolve(main), findMainCheckout(main))
        }

    @Test
    fun aSubmoduleIsAProjectOfItsOwnAndOutsideACheckoutThereIsNone() =
        scratch { root ->
            val main = Path(root, "repo")
            SystemFileSystem.createDirectories(Path(main, ".git", "modules", "sub"))
            val sub = Path(main, "sub")
            write(Path(sub, ".git"), "gitdir: ../.git/modules/sub\n")
            assertEquals(SystemFileSystem.resolve(sub), findMainCheckout(sub))
            val plain = Path(root, "plain")
            SystemFileSystem.createDirectories(plain)
            assertNull(findMainCheckout(plain))
        }
}

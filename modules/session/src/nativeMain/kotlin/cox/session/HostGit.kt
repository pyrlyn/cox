package cox.session

import cox.tools.gitOutput

/** [GitRead] through the host's own `git`, bounded in time and output as every read of the user's repository is. */
public object HostGit : GitRead {
    override suspend fun git(
        cwd: String,
        args: List<String>,
    ): String? = gitOutput(cwd, args)
}

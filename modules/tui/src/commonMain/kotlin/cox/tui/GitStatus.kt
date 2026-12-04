package cox.tui

/** What the status line shows of the working tree: the branch and the lines added and removed against `HEAD`. */
public data class GitStatus(
    public val branch: String,
    public val added: Int,
    public val removed: Int,
) {
    public companion object {
        /**
         * The status from `git rev-parse --abbrev-ref HEAD` ([branch]) and `git diff --numstat HEAD` ([numstat]). A
         * binary file's `-` counts are no lines, as the archive counted them.
         */
        public fun of(
            branch: String,
            numstat: String,
        ): GitStatus {
            var added = 0
            var removed = 0
            for (row in numstat.lines()) {
                val fields = row.split('\t')
                if (fields.size < NUMSTAT_FIELDS) continue
                added += fields[0].toIntOrNull() ?: 0
                removed += fields[1].toIntOrNull() ?: 0
            }
            return GitStatus(branch.trim(), added, removed)
        }

        // Added, removed and the path.
        private const val NUMSTAT_FIELDS = 3
    }
}

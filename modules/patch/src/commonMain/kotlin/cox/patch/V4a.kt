package cox.patch

/**
 * The V4A patch engine: Codex's `apply_patch` grammar, adopted verbatim because OpenAI models are trained to emit
 * it and a cox-specific grammar would turn every one of those completions into an edit failure.
 *
 * Pure: no filesystem. A file-backed tool parses, resolves paths itself, supplies current contents to [stage] and
 * writes the returned [Change]s. All failures are `ToolException` carrying a `ToolError`, whose text the model
 * reads and retries against.
 */
public object V4a {
    /**
     * Parses V4A text. Anything before `*** Begin Patch` or after `*** End Patch` is rejected rather than
     * skipped: a patch buried in prose means the model wrapped it in commentary, and accepting that trains the
     * failure in. Throws `ToolException(ToolError.Denied("invalid patch at line N: ..."))`.
     */
    public fun parse(text: String): Patch = PatchParser(text).parse()

    /**
     * Resolves [patch] against the contents [read] returns for a path (`null` when the file does not exist),
     * matching each hunk exactly, then ignoring trailing whitespace, then ignoring all whitespace. A hunk with only
     * `+` lines and a bare `@@` goes to the end of the file. Returns the changes sorted by source path. Throws
     * `ToolException` with `Denied` (stale or ambiguous hunk, clobbering add, a path touched twice, a move's target
     * included) or `NotFound` (an updated or deleted file is missing).
     */
    public fun stage(
        patch: Patch,
        read: (String) -> String?,
    ): List<Change> = PatchStager(read).stage(patch)

    /** [stage] over an in-memory snapshot of the files the patch may read. */
    public fun stage(
        patch: Patch,
        files: Map<String, String>,
    ): List<Change> = stage(patch) { files[it] }
}

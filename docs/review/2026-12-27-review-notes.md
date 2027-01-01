---
title: Review notes (2026-12-27)
tags:
  - cox
  - research
---

# Review notes (2026-12-27)

Remarks from a read-through of `main` at `f79e9d4`. They are not wrong results today, or they are behaviour that
the archive may have had on purpose. The one bug that was found (secret redaction cutting ordinary words such as
`flask-sqlalchemy`) is fixed in a separate pull request.

Covered: `:patch` (parser, stager, hunk locator) and `apply_patch` in `:tools`, `:sanitize` (escape sequences,
redaction), `:jsonrpc` framing, the plugin install path in `:plugin-host` (install sources, archive and git fetch),
`:glob`, `:search` (walk and ignore rules), `:tokens`, `:store` (search, session locks), and the `/loop` change in
`:tui`. Provider wires, the TUI renderer and the MCP client were not reviewed.

## The stdio line framing has no length limit

[Transport.kt](../../modules/jsonrpc/src/commonMain/kotlin/cox/jsonrpc/Transport.kt) line 88: `PipeLines.next`
buffers bytes until it sees a newline, however many there are. A peer that writes a large blob without a newline
(a crashed MCP server dumping binary output, or a log written to stdout) grows the buffer until the process runs
out of memory, and only then does the session end. Suggest a cap of a few MiB per line. Past the cap, skip to the
next newline and drop the line, the way a non-JSON line is already dropped.

Fixed in [#188](https://github.com/pyrlyn/cox/issues/188): a line over 16 MiB is dropped as it arrives, and reading
goes on after the next newline.

## A hunk with only `+` lines can never be placed

[HunkLocator.kt](../../modules/patch/src/commonMain/kotlin/cox/patch/HunkLocator.kt) line 60: with no old lines,
every position from the cursor to the end "matches". A hunk like `@@` followed by `+new line` is therefore
refused as ambiguous whenever the file has more than one position left. Even an empty file fails, with
"matches 2 places (lines 1, 2)". Only the `*** End of File` form works. Codex's `apply_patch`, where the V4A
grammar comes from, appends such a hunk at the end of the file. Check what the archive did. Then either append
the same way, or refuse with a message that says what to add ("a hunk with only `+` lines needs context lines or
`*** End of File`").

Fixed in [#188](https://github.com/pyrlyn/cox/issues/188): under a bare `@@` the lines go to the end of the file, as
in Codex. Under a header that names a place the hunk is refused with what to add, because the end of the file is not
the place the model meant.

## The patch engine does not see a move onto another op's path

[PatchStager.kt](../../modules/patch/src/commonMain/kotlin/cox/patch/PatchStager.kt): `stage` keys changes by
the path each op reads. `*** Update File: a` with `*** Move to: b` next to `*** Delete File: b` gives two
changes that both end at `b`. `ApplyPatchTool.refuseRepeated` catches this before anything is written, so the
tool is safe. `V4a.stage` itself still returns the conflicting set, and any other caller (the golden corpus test
already applies changes itself) would apply them in key order. Suggest moving the check into `stage`, keyed by
each change's final path, so every caller gets it.

Fixed in [#188](https://github.com/pyrlyn/cox/issues/188): `stage` refuses a path that two operations read or write,
a move's target included. The tool keeps its own check, which also sees two spellings of one path.

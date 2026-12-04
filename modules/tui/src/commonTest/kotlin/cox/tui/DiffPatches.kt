package cox.tui

/** The archive's diff test and screenshot patches, byte for byte. */
object DiffPatches {
    /** `tests/it/diff.rs`: two files, one with an `index` line. */
    const val TWO_FILES: String =
        "diff --git a/src/lib.rs b/src/lib.rs\nindex 1111111..2222222 100644\n--- a/src/lib.rs\n+++ b/src/lib.rs\n" +
            "@@ -1,2 +1,2 @@\n-fn old() {}\n+fn new() {}\n fn keep() {}\ndiff --git a/README.md b/README.md\n" +
            "--- a/README.md\n+++ b/README.md\n@@ -1 +1,3 @@\n # cox\n+\n+A coxswain.\n"

    /**
     * A hunk with a replaced pair, an unpaired removal and an addition, numbered from line 10 so the side-by-side
     * gutter has two digits.
     */
    const val WIDE: String =
        "diff --git a/src/loop.rs b/src/loop.rs\n--- a/src/loop.rs\n+++ b/src/loop.rs\n@@ -10,5 +10,5 @@\n" +
            " fn step(&mut self) {\n-    let total = price * count;\n-    self.log(total);\n" +
            "+    let total = price * quantity + tax;\n     self.emit(total);\n+    self.ledger.record(total);\n }\n"

    /** `tests/screenshots.rs`'s `PATCH`. */
    const val SCREENSHOT: String =
        "diff --git a/src/loop.rs b/src/loop.rs\n--- a/src/loop.rs\n+++ b/src/loop.rs\n@@ -12,4 +12,5 @@\n" +
            " fn step(&mut self) {\n-    let ev = self.next();\n+    let ev = self.next_event();\n" +
            "+    self.ledger.record(&ev);\n     self.emit(ev);\n }\ndiff --git a/README.md b/README.md\n" +
            "--- a/README.md\n+++ b/README.md\n@@ -1 +1,3 @@\n # cox\n+\n+The coxswain steers and calls the strokes.\n"
}

/** `Ctrl+G`: asks for the diff, or closes the open view. */
internal fun ctrlG(state: State): List<Cmd> = press(state, Key.char("g", Modifier.Ctrl))

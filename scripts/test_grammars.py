"""Tests of grammars.py. No network: every download is a fake that serves an archive built in memory."""

from __future__ import annotations

import io
import json
import sys
import tarfile
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

import grammars  # noqa: E402

PARSER = b"const int parser = 1;\n"
HEADER = b"#define PARSER_H\n"
COMMIT = "c0ffee"


def archive(files: dict[str, bytes], top: str = f"tree-sitter-demo-{COMMIT}") -> bytes:
    """A GitHub-shaped source archive: every file under one top directory."""
    buffer = io.BytesIO()
    with tarfile.open(fileobj=buffer, mode="w:gz") as tar:
        for path, data in files.items():
            info = tarfile.TarInfo(f"{top}/{path}")
            info.size = len(data)
            tar.addfile(info, io.BytesIO(data))
    return buffer.getvalue()


def entry(files: dict[str, bytes]) -> dict:
    return {
        "name": "demo",
        "repo": "tree-sitter/tree-sitter-demo",
        "tag": "v1.0.0",
        "commit": COMMIT,
        "symbol": "tree_sitter_demo",
        "files": {path: grammars.sha256(data) for path, data in files.items()},
    }


FILES = {"src/parser.c": PARSER, "src/tree_sitter/parser.h": HEADER}
UPSTREAM = archive({**FILES, "README.md": b"not wanted\n"})


class Downloads:
    """Serves the fake archive and the commit lookup, and remembers what was asked for."""

    def __init__(self, data: bytes = UPSTREAM) -> None:
        self.data = data
        self.urls: list[str] = []

    def __call__(self, url: str) -> bytes:
        self.urls.append(url)
        if url.startswith("https://api.github.com/"):
            return json.dumps({"sha": COMMIT}).encode()
        return self.data


class FetchTest(unittest.TestCase):
    def setUp(self) -> None:
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.out = Path(self.tmp.name)
        self.pins = {"grammars": [entry(FILES)]}

    def test_fetch_writes_only_the_pinned_files_under_the_grammar_name(self) -> None:
        get = Downloads()
        self.assertEqual(grammars.fetch(self.pins, self.out, get), ["demo"])
        self.assertEqual((self.out / "demo/src/parser.c").read_bytes(), PARSER)
        self.assertEqual((self.out / "demo/src/tree_sitter/parser.h").read_bytes(), HEADER)
        self.assertFalse((self.out / "demo/README.md").exists())
        self.assertEqual(get.urls, [f"https://codeload.github.com/tree-sitter/tree-sitter-demo/tar.gz/{COMMIT}"])

    def test_fetch_downloads_nothing_when_the_files_are_current(self) -> None:
        grammars.fetch(self.pins, self.out, Downloads())
        again = Downloads()
        self.assertEqual(grammars.fetch(self.pins, self.out, again), [])
        self.assertEqual(again.urls, [])

    def test_a_changed_file_is_stale_and_fetched_again(self) -> None:
        grammars.fetch(self.pins, self.out, Downloads())
        (self.out / "demo/src/parser.c").write_bytes(b"edited\n")
        self.assertEqual(grammars.stale(self.pins, self.out), ["demo"])
        self.assertEqual(grammars.fetch(self.pins, self.out, Downloads()), ["demo"])
        self.assertEqual(grammars.stale(self.pins, self.out), [])

    def test_a_file_whose_hash_differs_from_the_pin_is_refused_and_nothing_is_written(self) -> None:
        tampered = Downloads(archive({**FILES, "src/parser.c": b"int evil;\n"}))
        with self.assertRaisesRegex(grammars.GrammarError, "src/parser.c has sha256"):
            grammars.fetch(self.pins, self.out, tampered)
        self.assertFalse((self.out / "demo").exists())

    def test_a_pinned_file_missing_upstream_is_an_error(self) -> None:
        with self.assertRaisesRegex(grammars.GrammarError, "src/tree_sitter/parser.h is not in"):
            grammars.fetch(self.pins, self.out, Downloads(archive({"src/parser.c": PARSER})))

    def test_a_path_that_leaves_the_grammar_directory_is_refused(self) -> None:
        for path in ("../escape.c", "/etc/passwd", "src/../../escape.c"):
            with self.subTest(path=path):
                pins = {"grammars": [entry({path: PARSER})]}
                with self.assertRaisesRegex(grammars.GrammarError, "unsafe path"):
                    grammars.fetch(pins, self.out, Downloads(archive({path: PARSER})))
        self.assertEqual(list(self.out.iterdir()), [])


class LockTest(unittest.TestCase):
    def test_lock_resolves_the_tag_and_takes_the_hashes_from_that_commit(self) -> None:
        unlocked = {**entry(FILES), "commit": "", "files": dict.fromkeys(FILES, ""), "include": "src"}
        get = Downloads()
        locked = grammars.lock({"comment": "kept", "grammars": [unlocked]}, get)
        self.assertEqual(locked["comment"], "kept")
        self.assertEqual(locked["grammars"], [{**entry(FILES), "include": "src"}])
        self.assertEqual(get.urls[0], "https://api.github.com/repos/tree-sitter/tree-sitter-demo/commits/v1.0.0")

    def test_lock_refuses_a_listed_file_the_tag_does_not_have(self) -> None:
        unlocked = {**entry(FILES), "files": {**dict.fromkeys(FILES, ""), "src/scanner.c": ""}}
        with self.assertRaisesRegex(grammars.GrammarError, "src/scanner.c not in"):
            grammars.lock({"grammars": [unlocked]}, Downloads())

    def test_the_committed_pins_are_what_lock_would_write_and_name_safe_paths(self) -> None:
        text = grammars.PINS.read_text(encoding="utf-8")
        pins = json.loads(text)
        self.assertEqual(grammars.render(pins), text)
        for grammar in pins["grammars"]:
            self.assertRegex(grammar["commit"], r"^[0-9a-f]{40}$")
            self.assertEqual(sorted(grammar["files"]), list(grammar["files"]))
            for path, pinned in grammar["files"].items():
                grammars.checked_path(path)
                self.assertRegex(pinned, r"^[0-9a-f]{64}$")


if __name__ == "__main__":
    unittest.main()

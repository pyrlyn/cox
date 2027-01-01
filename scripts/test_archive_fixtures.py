"""Tests of archive_fixtures.py. Every test works in a temporary directory."""

from __future__ import annotations

import json
import shutil
import sys
import tempfile
import tomllib
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

import archive_fixtures  # noqa: E402

SCENARIO = """\
# a comment the JSON twin does not keep
[[turn]]
text = "echoing"
tool_calls = [{ name = "echo", input = { text = "hi" } }]

[[turn]]
text = "done"
"""

REQUEST = '{ "request": {}, "input_tokens": 12 }\n'


class ToJsonTest(unittest.TestCase):
    def test_keeps_turn_order_and_nested_input(self) -> None:
        turns = json.loads(archive_fixtures.to_json(SCENARIO))["turn"]

        self.assertEqual(["echoing", "done"], [turn["text"] for turn in turns])
        self.assertEqual([{"name": "echo", "input": {"text": "hi"}}], turns[0]["tool_calls"])

    def test_keeps_text_outside_ascii(self) -> None:
        self.assertIn("привет", archive_fixtures.to_json('[[turn]]\ntext = "привет"\n'))

    def test_ends_with_one_newline(self) -> None:
        self.assertTrue(archive_fixtures.to_json(SCENARIO).endswith("}\n"))


class DriftTest(unittest.TestCase):
    def setUp(self) -> None:
        self.directory = Path(self.enterContext(tempfile.TemporaryDirectory()))
        (self.directory / "one_tool.toml").write_text(SCENARIO, encoding="utf-8")

    def test_generated_directory_has_no_drift(self) -> None:
        self.assertEqual(["one_tool.json"], archive_fixtures.generate(self.directory))

        self.assertEqual([], archive_fixtures.drift(self.directory))
        self.assertEqual([], archive_fixtures.generate(self.directory))

    def test_missing_json_is_drift(self) -> None:
        self.assertEqual(["one_tool.json: missing"], archive_fixtures.drift(self.directory))

    def test_edited_json_is_drift(self) -> None:
        archive_fixtures.generate(self.directory)
        (self.directory / "one_tool.json").write_text("{}\n", encoding="utf-8")

        self.assertEqual(["one_tool.json: differs from its .toml"], archive_fixtures.drift(self.directory))

    def test_json_without_toml_is_drift(self) -> None:
        archive_fixtures.generate(self.directory)
        (self.directory / "stray.json").write_text("{}\n", encoding="utf-8")

        self.assertEqual(["stray.json: no .toml to generate it from"], archive_fixtures.drift(self.directory))


class ImportTest(unittest.TestCase):
    def setUp(self) -> None:
        self.archive = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.target = Path(self.enterContext(tempfile.TemporaryDirectory())) / "scenarios"
        source = self.archive / archive_fixtures.ARCHIVE_SCENARIOS
        source.mkdir(parents=True)
        for name in archive_fixtures.SCENARIO_NAMES:
            (source / f"{name}.toml").write_text(SCENARIO, encoding="utf-8")
        for name in archive_fixtures.SNAPSHOT_NAMES:
            (source / f"{name}{archive_fixtures.SNAPSHOT_SUFFIX}").write_text("---\n---\n[]\n", encoding="utf-8")
        (source / "not_listed.toml").write_text(SCENARIO, encoding="utf-8")

    def test_copies_only_the_listed_files_byte_for_byte(self) -> None:
        copied = archive_fixtures.import_from(self.archive, self.target)

        self.assertEqual(sorted(copied), sorted(path.name for path in self.target.iterdir()))
        self.assertNotIn("not_listed.toml", copied)
        self.assertEqual(SCENARIO, (self.target / "one_tool.toml").read_text(encoding="utf-8"))

    def test_a_listed_file_missing_from_the_archive_stops_the_import(self) -> None:
        (self.archive / archive_fixtures.ARCHIVE_SCENARIOS / "one_tool.toml").unlink()

        with self.assertRaises(SystemExit) as raised:
            archive_fixtures.import_from(self.archive, self.target)

        self.assertIn("one_tool.toml", str(raised.exception))


class ImportCountTokensTest(unittest.TestCase):
    def setUp(self) -> None:
        self.archive = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.target = Path(self.enterContext(tempfile.TemporaryDirectory())) / "count_tokens"
        source = self.archive / archive_fixtures.ARCHIVE_COUNT_TOKENS
        source.mkdir(parents=True)
        for name in archive_fixtures.COUNT_TOKENS_NAMES:
            (source / f"{name}.json").write_text(REQUEST, encoding="utf-8")
        (source / "06_not_listed.json").write_text(REQUEST, encoding="utf-8")

    def test_copies_only_the_listed_requests_byte_for_byte(self) -> None:
        copied = archive_fixtures.import_count_tokens(self.archive, self.target)

        self.assertEqual(sorted(copied), sorted(path.name for path in self.target.iterdir()))
        self.assertEqual(REQUEST, (self.target / "01_short_text.json").read_text(encoding="utf-8"))

    def test_a_missing_request_stops_the_import_before_anything_is_copied(self) -> None:
        (self.archive / archive_fixtures.ARCHIVE_COUNT_TOKENS / "05_unicode.json").unlink()

        with self.assertRaises(SystemExit) as raised:
            archive_fixtures.import_count_tokens(self.archive, self.target)

        self.assertIn("05_unicode.json", str(raised.exception))
        self.assertFalse(self.target.exists())


class ImportWiresTest(unittest.TestCase):
    def setUp(self) -> None:
        self.archive = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.root = Path(self.enterContext(tempfile.TemporaryDirectory()))
        for source, _, names in archive_fixtures.WIRE_COPIES:
            (self.archive / source).mkdir(parents=True, exist_ok=True)
            for name in names:
                (self.archive / source / name).write_text(f"{source}/{name}\n", encoding="utf-8")
            (self.archive / source / "not_listed.sse").write_text("data: no\n\n", encoding="utf-8")

    def test_copies_every_listed_file_to_its_own_directory(self) -> None:
        copied = archive_fixtures.import_wires(self.archive, self.root)

        written = sorted(str(path.relative_to(self.root)) for path in self.root.rglob("*") if path.is_file())
        self.assertEqual(sorted(copied), written)
        for source, target, names in archive_fixtures.WIRE_COPIES:
            for name in names:
                self.assertEqual(f"{source}/{name}\n", (self.root / target / name).read_text(encoding="utf-8"))

    def test_a_missing_file_names_itself(self) -> None:
        source, _, names = archive_fixtures.WIRE_COPIES[-1]
        (self.archive / source / names[0]).unlink()

        with self.assertRaises(SystemExit) as raised:
            archive_fixtures.import_wires(self.archive, self.root)

        self.assertIn(names[0], str(raised.exception))


class ImportTreesTest(unittest.TestCase):
    def setUp(self) -> None:
        self.archive = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.root = Path(self.enterContext(tempfile.TemporaryDirectory()))
        for source, _ in archive_fixtures.TREE_COPIES:
            (self.archive / source / "01-case.before" / "deep").mkdir(parents=True)
            (self.archive / source / "01-case.patch").write_text("*** Begin Patch\n", encoding="utf-8")
            (self.archive / source / "01-case.before" / "deep" / "a.txt").write_bytes(b"one\r\n")

    def test_copies_the_whole_tree_byte_for_byte(self) -> None:
        copied = archive_fixtures.import_trees(self.archive, self.root)

        for source, target in archive_fixtures.TREE_COPIES:
            self.assertIn(str(target / "01-case.patch"), copied)
            self.assertEqual(b"one\r\n", (self.root / target / "01-case.before" / "deep" / "a.txt").read_bytes())
            self.assertEqual(
                sorted(path.relative_to(self.archive / source) for path in (self.archive / source).rglob("*")),
                sorted(path.relative_to(self.root / target) for path in (self.root / target).rglob("*")),
            )

    def test_a_file_the_archive_dropped_does_not_survive(self) -> None:
        _, target = archive_fixtures.TREE_COPIES[0]
        (self.root / target).mkdir(parents=True)
        (self.root / target / "stale.patch").write_text("old\n", encoding="utf-8")

        archive_fixtures.import_trees(self.archive, self.root)

        self.assertFalse((self.root / target / "stale.patch").exists())

    def test_a_missing_directory_names_itself_and_copies_nothing(self) -> None:
        source, target = archive_fixtures.TREE_COPIES[0]
        shutil.rmtree(self.archive / source)

        with self.assertRaises(SystemExit) as raised:
            archive_fixtures.import_trees(self.archive, self.root)

        self.assertIn(str(source), str(raised.exception))
        self.assertFalse((self.root / target).exists())


class ListsTest(unittest.TestCase):
    def test_no_wire_directory_is_written_twice(self) -> None:
        targets = [target for _, target, _ in archive_fixtures.WIRE_COPIES]
        self.assertEqual(len(targets), len(set(targets)))

    def test_the_default_config_has_a_twin_and_the_twins_are_current(self) -> None:
        self.assertIn(Path("data/config"), archive_fixtures.TWINS)
        for twins in archive_fixtures.TWINS:
            self.assertEqual([], archive_fixtures.drift(archive_fixtures.ROOT / twins))

    def test_the_run_cases_have_twins(self) -> None:
        self.assertIn(archive_fixtures.RUN_CASES, archive_fixtures.TWINS)
        cases = archive_fixtures.ROOT / archive_fixtures.RUN_CASES
        self.assertTrue(list(cases.glob("run_*.toml")))

    def test_the_built_in_themes_are_copied_and_have_twins(self) -> None:
        self.assertIn(archive_fixtures.THEMES, archive_fixtures.TWINS)
        names = next(names for _, target, names in archive_fixtures.WIRE_COPIES if target == archive_fixtures.THEMES)
        for name in names:
            self.assertTrue((archive_fixtures.ROOT / archive_fixtures.THEMES / name).is_file(), name)
            twin = archive_fixtures.ROOT / archive_fixtures.THEMES / Path(name).with_suffix(".json")
            self.assertTrue(twin.is_file(), twin.name)

    def test_the_plugin_schemas_are_copied_and_are_json_schemas(self) -> None:
        names = next(
            names for _, target, names in archive_fixtures.WIRE_COPIES if target == archive_fixtures.PLUGIN_SCHEMAS
        )
        self.assertEqual(set(archive_fixtures.PLUGIN_SCHEMA_NAMES), set(names))
        for name in names:
            schema = json.loads((archive_fixtures.ROOT / archive_fixtures.PLUGIN_SCHEMAS / name).read_text("utf-8"))
            self.assertTrue(schema["$schema"].startswith("https://json-schema.org/"), name)
            self.assertTrue(schema["$defs"], name)

    def test_every_snapshot_has_a_scenario(self) -> None:
        self.assertLessEqual(set(archive_fixtures.SNAPSHOT_NAMES), set(archive_fixtures.SCENARIO_NAMES))

    def test_every_cmd_case_names_a_scenario_cox_carries(self) -> None:
        cases = sorted((archive_fixtures.ROOT / "fixtures/cmd").glob("*.toml"))
        self.assertTrue(cases)
        for case in cases:
            scenario = tomllib.loads(case.read_text(encoding="utf-8"))["env"]["add"]["COX_SCENARIO"]
            if scenario.startswith(archive_fixtures.CMD_SCENARIO_PREFIX):
                name = scenario.removeprefix(archive_fixtures.CMD_SCENARIO_PREFIX).removesuffix(".toml")
                self.assertIn(name, archive_fixtures.SCENARIO_NAMES, case.name)
            else:
                # A case that runs in a copied folder finds its scenario in that folder.
                self.assertTrue((case.with_suffix(".in") / scenario).is_file(), case.name)


if __name__ == "__main__":
    unittest.main()

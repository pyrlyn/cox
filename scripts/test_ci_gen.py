"""Tests of ci_gen.py. No network and no `cue`: the exporter is a fake."""

from __future__ import annotations

import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

import ci_gen  # noqa: E402


def fake_export(expression: str, out: str) -> str:
    answers = {
        ("workflows", "json"): '{"release": {}, "ci": {}}',
        ('workflows["ci"]', "yaml"): "name: ci\n",
        ('workflows["release"]', "yaml"): "name: release\n",
    }
    return answers[(expression, out)]


class RenderTest(unittest.TestCase):
    def test_every_workflow_becomes_a_file_with_the_generated_header(self) -> None:
        expected = ci_gen.render(fake_export)
        self.assertEqual(["ci.yml", "release.yml"], list(expected))
        self.assertEqual(ci_gen.HEADER + "name: ci\n", expected["ci.yml"])


class DriftTest(unittest.TestCase):
    def setUp(self) -> None:
        self.expected = ci_gen.render(fake_export)

    def test_identical_files_have_no_drift(self) -> None:
        self.assertEqual([], ci_gen.drift(self.expected, dict(self.expected)))

    def test_a_hand_edit_is_reported_as_a_diff(self) -> None:
        actual = dict(self.expected, **{"ci.yml": ci_gen.HEADER + "name: edited\n"})
        (problem,) = ci_gen.drift(self.expected, actual)
        self.assertIn("-name: edited", problem)
        self.assertIn("+name: ci", problem)

    def test_a_missing_file_is_reported(self) -> None:
        actual = {"ci.yml": self.expected["ci.yml"]}
        (problem,) = ci_gen.drift(self.expected, actual)
        self.assertIn("release.yml", problem)

    def test_a_workflow_that_is_not_in_cue_is_reported(self) -> None:
        actual = dict(self.expected, **{"manual.yml": "name: manual\n"})
        (problem,) = ci_gen.drift(self.expected, actual)
        self.assertIn("manual.yml: not generated", problem)


class WriteTest(unittest.TestCase):
    def test_write_creates_updates_and_removes_only_generated_files(self) -> None:
        expected = ci_gen.render(fake_export)
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary) / "workflows"
            self.assertEqual(["ci.yml", "release.yml"], ci_gen.write(expected, directory))
            self.assertEqual(expected, ci_gen.existing(directory))

            (directory / "old.yml").write_text(ci_gen.HEADER + "name: old\n", encoding="utf-8")
            (directory / "manual.yml").write_text("name: manual\n", encoding="utf-8")
            (directory / "ci.yml").write_text("stale\n", encoding="utf-8")

            self.assertEqual(["ci.yml", "old.yml"], ci_gen.write(expected, directory))
            self.assertEqual(["ci.yml", "manual.yml", "release.yml"], sorted(ci_gen.existing(directory)))
            self.assertEqual([], ci_gen.write(expected, directory))

    def test_a_missing_directory_holds_no_files(self) -> None:
        self.assertEqual({}, ci_gen.existing(Path("/nonexistent/workflows")))


if __name__ == "__main__":
    unittest.main()

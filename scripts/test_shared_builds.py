"""Tests of shared_builds.py against a fake git: no network, no real repository."""

from __future__ import annotations

import pathlib
import tempfile
import unittest

import shared_builds

COMMIT = "97f3980216fe87d46036c747152285eca4163df3"
OTHER = "0" * 40


def pins(**changes: object) -> dict:
    entry = {"name": "packages", "repo": "pyrlyn/packages", "commit": COMMIT, "include": ["pyrlyn-kit"]}
    entry.update(changes)
    return {"builds": [entry]}


class FakeGit:
    """A git whose HEAD and working-tree state the test sets; `fetch` + `checkout` move HEAD to what was fetched."""

    def __init__(self, head: str = COMMIT, dirty: str = "", serves: str | None = None) -> None:
        self.head = head
        self.dirty = dirty
        self.serves = serves
        self.calls: list[list[str]] = []
        self.fetched: str | None = None

    def __call__(self, args: list[str], cwd: pathlib.Path) -> str:
        self.calls.append(args)
        match args[0]:
            case "init":
                (cwd / ".git").mkdir()
            case "fetch":
                self.fetched = self.serves or args[-1]
            case "checkout":
                assert self.fetched is not None
                self.head = self.fetched
            case "rev-parse":
                return self.head + "\n"
            case "status":
                return self.dirty
        return ""

    def commands(self) -> list[str]:
        return [args[0] for args in self.calls]


class SharedBuildsTest(unittest.TestCase):
    def setUp(self) -> None:
        self.dir = tempfile.TemporaryDirectory()
        self.out = pathlib.Path(self.dir.name)

    def tearDown(self) -> None:
        self.dir.cleanup()

    def checkout(self) -> pathlib.Path:
        target = self.out / "packages"
        (target / ".git").mkdir(parents=True)
        return target

    def test_a_missing_build_is_fetched_at_its_commit(self) -> None:
        run = FakeGit(head="")
        self.assertEqual(["packages"], shared_builds.fetch(pins(), self.out, run))
        self.assertEqual(["init", "fetch", "checkout", "rev-parse"], run.commands())
        self.assertEqual(
            ["fetch", "--quiet", "--depth", "1", "https://github.com/pyrlyn/packages", COMMIT], run.calls[1]
        )

    def test_a_checkout_at_the_pin_is_left_alone(self) -> None:
        self.checkout()
        run = FakeGit()
        self.assertEqual([], shared_builds.fetch(pins(), self.out, run))
        self.assertEqual(["rev-parse", "status"], run.commands())

    def test_a_checkout_behind_the_pin_moves_to_it(self) -> None:
        self.checkout()
        run = FakeGit(head=OTHER)
        self.assertEqual(["packages"], shared_builds.fetch(pins(), self.out, run))
        self.assertEqual(COMMIT, run.head)

    def test_local_changes_are_never_overwritten(self) -> None:
        self.checkout()
        run = FakeGit(head=OTHER, dirty=" M pyrlyn-kit/http/build.gradle.kts\n")
        with self.assertRaisesRegex(shared_builds.SharedBuildError, "local changes"):
            shared_builds.fetch(pins(), self.out, run)
        self.assertNotIn("checkout", run.commands())

    def test_a_directory_that_is_not_a_checkout_is_refused(self) -> None:
        (self.out / "packages").mkdir()
        (self.out / "packages" / "notes.txt").write_text("mine")
        with self.assertRaisesRegex(shared_builds.SharedBuildError, "not a git checkout"):
            shared_builds.fetch(pins(), self.out, FakeGit(head=""))

    def test_a_commit_other_than_the_pin_fails_the_fetch(self) -> None:
        with self.assertRaisesRegex(shared_builds.SharedBuildError, "the pin says"):
            shared_builds.fetch(pins(), self.out, FakeGit(head="", serves=OTHER))

    def test_entries_that_could_escape_are_refused(self) -> None:
        bad = [
            {"name": "../up"},
            {"name": "Packages"},
            {"repo": "https://evil.example/x"},
            {"repo": "pyrlyn/../x"},
            {"commit": "main"},
            {"commit": COMMIT[:12]},
            {"include": ["../outside"]},
            {"include": ["/abs"]},
            {"include": [""]},
        ]
        for change in bad:
            with self.subTest(change=change), self.assertRaises(shared_builds.SharedBuildError):
                shared_builds.fetch(pins(**change), self.out, FakeGit(head=""))

    def test_a_build_at_the_repository_root_is_included_as_dot(self) -> None:
        # tessera is one Gradle build at the top of its repository, not a folder of several like pyrlyn/packages.
        self.assertEqual(["."], shared_builds.validated(pins(include=["."])["builds"][0])["include"])

    def test_check_names_builds_not_at_their_pin(self) -> None:
        self.assertEqual(["packages"], shared_builds.stale(pins(), self.out, FakeGit()))
        self.checkout()
        self.assertEqual([], shared_builds.stale(pins(), self.out, FakeGit()))
        self.assertEqual(["packages"], shared_builds.stale(pins(), self.out, FakeGit(dirty="?? x\n")))

    def test_the_committed_pins_are_valid(self) -> None:
        for entry in shared_builds.load_pins()["builds"]:
            shared_builds.validated(entry)


if __name__ == "__main__":
    unittest.main()

#!/usr/bin/env python3
"""Unit tests for scripts/promotion.py, on made-up dockerfiles repositories."""

from __future__ import annotations

import io
import json
import os
import subprocess
import sys
import tempfile
import unittest
from contextlib import redirect_stderr, redirect_stdout
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent))
import promotion  # noqa: E402

A, B, C = "db-2026-12-10-aaaaaaa", "db-2026-12-11-bbbbbbb", "db-2026-12-12-ccccccc"
IMAGE = "ghcr.io/madgrades/api-v2:sha-" + "1" * 40 + "@sha256:" + "2" * 64
OTHER_IMAGE = "ghcr.io/madgrades/api-v2:sha-" + "3" * 40 + "@sha256:" + "4" * 64
T0 = 1_800_000_000
HOUR = 3600


def compose(tag: str, image: str = IMAGE) -> str:
    return (
        "services:\n  api-v2:\n"
        f"    image: {image}\n"
        "    environment:\n"
        f"      MADGRADES_COURSE_DB_RELEASE: {tag}\n"
    )


class Repo:
    def __init__(self, root: Path) -> None:
        self.root = root
        self.git("init", "-q", "-b", "main")

    def git(self, *args: str, at: int = T0) -> None:
        env = dict(
            os.environ,
            GIT_AUTHOR_DATE=f"@{at} +0000",
            GIT_COMMITTER_DATE=f"@{at} +0000",
            GIT_CONFIG_GLOBAL="/dev/null",
            GIT_CONFIG_NOSYSTEM="1",
        )
        subprocess.run(
            ["git", "-c", "user.name=t", "-c", "user.email=t@example.invalid", *args],
            cwd=self.root,
            env=env,
            check=True,
            capture_output=True,
        )

    def write(self, env: str, tag: str, image: str = IMAGE) -> None:
        (self.root / f"compose.{env}.yml").write_text(compose(tag, image))

    def commit(self, message: str, at: int) -> None:
        self.git("add", "-A", at=at)
        self.git("commit", "-qm", message, at=at)

    def pin(self, env: str, tag: str, at: int, image: str = IMAGE) -> None:
        self.write(env, tag, image)
        self.commit(f"{env} {tag}", at)

    def merge_pin(self, env: str, tag: str, branch_at: int, merged_at: int) -> None:
        """Pins `tag` on a branch committed at `branch_at`, merged at `merged_at`."""
        self.git("switch", "-q", "-c", "side", at=branch_at)
        self.pin(env, tag, branch_at)
        self.git("switch", "-q", "main", at=merged_at)
        self.git("merge", "-q", "--no-ff", "-m", "merge", "side", at=merged_at)
        self.git("branch", "-q", "-D", "side", at=merged_at)


class PromotionTest(unittest.TestCase):
    def setUp(self) -> None:
        self.dir = tempfile.TemporaryDirectory()
        self.repo = Repo(Path(self.dir.name))
        self.repo.write("beta", A)
        self.repo.write("production", A)
        self.repo.commit("start", T0)

    def tearDown(self) -> None:
        self.dir.cleanup()

    def due(self, now: int) -> dict[str, object]:
        return promotion.due(self.repo.root, HOUR, now)

    def test_waits_out_the_soak(self) -> None:
        self.repo.pin("beta", B, T0 + HOUR)
        early = self.due(T0 + HOUR + 59 * 60)
        self.assertFalse(early["due"])
        self.assertEqual(early["wait"], 60)
        on_time = self.due(T0 + 2 * HOUR)
        self.assertTrue(on_time["due"])
        self.assertEqual(on_time["wait"], 0)

    def test_times_a_merged_pin_from_its_merge(self) -> None:
        # Committed on its branch long ago, merged just now: not soaked.
        self.repo.merge_pin("beta", B, branch_at=T0 + HOUR, merged_at=T0 + 10 * HOUR)
        answer = self.due(T0 + 10 * HOUR + 60)
        self.assertFalse(answer["due"], answer)
        self.assertIn("for 1 minutes", answer["reason"])
        self.assertTrue(self.due(T0 + 11 * HOUR)["due"])

    def test_times_the_newest_pin_of_a_release_pinned_twice(self) -> None:
        self.repo.pin("beta", B, T0 + HOUR)
        self.repo.pin("beta", A, T0 + 2 * HOUR)
        self.repo.pin("beta", B, T0 + 5 * HOUR)
        self.assertFalse(self.due(T0 + 5 * HOUR + 60)["due"])

    def test_leaves_a_production_rollback_alone(self) -> None:
        self.repo.pin("beta", B, T0 + HOUR)
        self.repo.pin("production", B, T0 + 3 * HOUR)
        self.repo.pin("production", A, T0 + 4 * HOUR)
        answer = self.due(T0 + 10 * HOUR)
        self.assertFalse(answer["due"])
        self.assertIn("moved away", answer["reason"])

    def test_waits_while_production_runs_another_api_image(self) -> None:
        self.repo.pin("production", A, T0 + HOUR, image=OTHER_IMAGE)
        self.repo.pin("beta", B, T0 + HOUR)
        answer = self.due(T0 + 10 * HOUR)
        self.assertFalse(answer["due"])
        self.assertIn("api-v2 image", answer["reason"])

    def test_is_not_due_when_both_serve_the_release(self) -> None:
        answer = self.due(T0 + 10 * HOUR)
        self.assertFalse(answer["due"])
        # Nothing to wait for: only an unfinished soak asks for another run.
        self.assertEqual(answer["wait"], 0)

    def test_refuses_two_pins(self) -> None:
        path = self.repo.root / "compose.beta.yml"
        path.write_text(path.read_text() + f"      MADGRADES_COURSE_DB_RELEASE: {B}\n")
        with self.assertRaises(promotion.PinError):
            self.due(T0)


class LatestTest(unittest.TestCase):
    created = {
        A: "2026-12-10T00:00:00Z",
        B: "2026-12-11T00:00:00Z",
        C: "2026-12-12T00:00:00Z",
    }

    def setUp(self) -> None:
        self.dir = tempfile.TemporaryDirectory()
        self.repo = Repo(Path(self.dir.name))
        self.repo.write("beta", A)
        self.repo.write("production", A)
        self.repo.commit("start", T0)

    def tearDown(self) -> None:
        self.dir.cleanup()

    def mark(self, latest: str | None) -> bool:
        return promotion.mark_latest(self.repo.root, latest, self.created)

    def test_moves_forward(self) -> None:
        self.repo.pin("production", B, T0 + HOUR)
        self.assertTrue(self.mark(A))
        self.assertFalse(self.mark(B))

    def test_does_not_move_back_to_an_older_release(self) -> None:
        # The latest is newer than production's pin, which never moved: leave it.
        self.assertFalse(self.mark(C))

    def test_moves_back_after_a_revert(self) -> None:
        self.repo.pin("production", B, T0 + HOUR)
        self.repo.pin("production", A, T0 + 2 * HOUR)
        self.assertTrue(self.mark(B))

    def test_moves_back_to_a_release_production_skipped(self) -> None:
        # A to C skipping B, then back to B by hand: students see B.
        self.repo.pin("production", C, T0 + HOUR)
        self.repo.pin("production", B, T0 + 2 * HOUR)
        self.assertTrue(self.mark(C))

    def test_moves_back_after_merged_pins(self) -> None:
        # Pin PRs land as merge commits; the branch commits are older than the merges.
        self.repo.merge_pin("production", B, T0 + HOUR, T0 + 2 * HOUR)
        self.repo.merge_pin("production", A, T0 + 3 * HOUR, T0 + 4 * HOUR)
        self.assertTrue(self.mark(B))

    def test_moves_back_from_a_latest_production_left_long_ago(self) -> None:
        # A to C to B to A, latest still C: production went back from C, so A it is.
        self.repo.pin("production", C, T0 + HOUR)
        self.repo.pin("production", B, T0 + 2 * HOUR)
        self.repo.pin("production", A, T0 + 3 * HOUR)
        self.assertTrue(self.mark(C))

    def test_marks_when_there_is_no_latest(self) -> None:
        self.assertTrue(self.mark(None))

    def test_refuses_a_latest_without_a_creation_time(self) -> None:
        with self.assertRaises(promotion.PinError):
            promotion.mark_latest(self.repo.root, "db-2026-12-14-fffffff", self.created)

    def test_refuses_a_pin_that_is_not_a_release(self) -> None:
        self.repo.pin("production", "db-2026-12-09-ddddddd", T0 + HOUR)
        with self.assertRaises(promotion.PinError):
            self.mark(A)


class FailsClosedTest(unittest.TestCase):
    def test_refuses_a_commit_time_that_is_not_a_number(self) -> None:
        # What git log printed before --no-patch: a time, then the patch.
        with mock.patch.object(promotion, "log", return_value=["1800000000", "diff", "--git"]):
            with self.assertRaises(promotion.PinError):
                promotion.pin_commits(Path("."), "beta", A)


class MainTest(unittest.TestCase):
    def setUp(self) -> None:
        self.dir = tempfile.TemporaryDirectory()
        self.repo = Repo(Path(self.dir.name))
        self.repo.write("beta", A)
        self.repo.write("production", A)
        self.repo.commit("start", T0)
        self.repo.pin("beta", B, T0 + HOUR)

    def tearDown(self) -> None:
        self.dir.cleanup()

    def run_main(self, *args: str) -> tuple[int, str]:
        out = io.StringIO()
        with redirect_stdout(out), redirect_stderr(io.StringIO()):
            code = promotion.main([*args])
        return code, out.getvalue()

    def test_prints_whether_production_is_due(self) -> None:
        code, out = self.run_main("due", str(self.repo.root), "--now", str(T0 + 3 * HOUR))
        self.assertEqual(code, 0)
        answer = json.loads(out)
        self.assertEqual((answer["beta"], answer["production"], answer["due"]), (B, A, True))

    def test_prints_whether_to_mark_the_latest(self) -> None:
        self.repo.pin("production", B, T0 + 2 * HOUR)
        created = [f"--created={t}={c}" for t, c in LatestTest.created.items()]
        self.assertEqual(
            self.run_main("latest", str(self.repo.root), "--latest", A, *created), (0, "mark\n")
        )
        self.assertEqual(
            self.run_main("latest", str(self.repo.root), "--latest", "", *created), (0, "mark\n")
        )

    def test_exits_1_on_a_bad_pin(self) -> None:
        self.repo.pin("production", "db-2026-12-09-ddddddd", T0 + 2 * HOUR)
        code, _ = self.run_main("latest", str(self.repo.root), "--latest", A)
        self.assertEqual(code, 1)


if __name__ == "__main__":
    unittest.main()

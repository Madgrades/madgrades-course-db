#!/usr/bin/env python3
"""Unit tests for scripts/vet_db_pr.py."""

from __future__ import annotations

import json
import sqlite3
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import vet_db_pr  # noqa: E402


def create_sample_db(
    path: Path,
    *,
    courses: int = 100,
    course_offerings: int = 500,
    sections: int = 1000,
    instructors: int = 200,
    subjects: int = 50,
    grades: int = 800,
    grades_table_name: str = "grades",
    blank_course_id: bool = False,
) -> None:
    with sqlite3.connect(path) as conn:
        conn.execute("CREATE TABLE courses (course_id TEXT PRIMARY KEY, title TEXT)")
        conn.execute("CREATE TABLE course_offerings (course_offering_id TEXT PRIMARY KEY)")
        conn.execute("CREATE TABLE sections (section TEXT)")
        conn.execute("CREATE TABLE instructors (instructor_id TEXT PRIMARY KEY, name TEXT)")
        conn.execute("CREATE TABLE subjects (subject_code TEXT PRIMARY KEY, name TEXT)")
        conn.execute(f'CREATE TABLE "{grades_table_name}" (term_code INTEGER, num_grades INTEGER)')

        conn.executemany(
            "INSERT INTO courses VALUES (?, ?)",
            [(("" if (blank_course_id and i == 0) else f"c-{i}"), f"Course {i}") for i in range(courses)],
        )
        conn.executemany(
            "INSERT INTO course_offerings VALUES (?)",
            [(f"co-{i}",) for i in range(course_offerings)],
        )
        conn.executemany(
            "INSERT INTO sections VALUES (?)",
            [(f"{i:03d}",) for i in range(sections)],
        )
        conn.executemany(
            "INSERT INTO instructors VALUES (?, ?)",
            [(f"{i:010d}", f"Inst {i}") for i in range(instructors)],
        )
        conn.executemany(
            "INSERT INTO subjects VALUES (?, ?)",
            [(f"{i:03d}", f"Subj {i}") for i in range(subjects)],
        )
        conn.executemany(
            f'INSERT INTO "{grades_table_name}" VALUES (?, ?)',
            [(1214, 25) for _ in range(grades)],
        )


class TestNarrowScope(unittest.TestCase):
    def test_only_course_data_allowed(self) -> None:
        ok, non_sub = vet_db_pr.check_narrow_scope(["course-data"])
        self.assertTrue(ok)
        self.assertEqual(non_sub, [])

    def test_extra_files_disqualify_auto_merge(self) -> None:
        ok, non_sub = vet_db_pr.check_narrow_scope(["course-data", "pom.xml", ".github/workflows/ci.yml"])
        self.assertFalse(ok)
        self.assertEqual(non_sub, ["pom.xml", ".github/workflows/ci.yml"])

    def test_codes_ledgers_allowed_with_the_submodule(self) -> None:
        ok, non_sub = vet_db_pr.check_narrow_scope(
            ["course-data", "codes/courses.csv", "codes/instructors.csv"]
        )
        self.assertTrue(ok)
        self.assertEqual(non_sub, [])

    def test_codes_ledger_without_the_submodule_disqualifies_auto_merge(self) -> None:
        ok, non_sub = vet_db_pr.check_narrow_scope(["codes/courses.csv"])
        self.assertFalse(ok)
        self.assertEqual(non_sub, [])

    def test_other_codes_file_disqualifies_auto_merge(self) -> None:
        ok, non_sub = vet_db_pr.check_narrow_scope(["course-data", "codes/README.md"])
        self.assertFalse(ok)
        self.assertEqual(non_sub, ["codes/README.md"])


LEDGER = "number,id,code\n1,a,wuhu\n2,b,dwnx\n"


class TestCodesAppendOnly(unittest.TestCase):
    def test_appended_rows_pass(self) -> None:
        new = LEDGER + "3,c,abcd\n4,d,efgh\n"
        self.assertEqual(vet_db_pr.check_codes_append_only(LEDGER, new, "codes/courses.csv"), [])

    def test_unchanged_passes(self) -> None:
        self.assertEqual(vet_db_pr.check_codes_append_only(LEDGER, LEDGER, "codes/courses.csv"), [])

    def test_first_rows_of_an_empty_ledger_pass(self) -> None:
        self.assertEqual(
            vet_db_pr.check_codes_append_only("number,id,code\n", "number,id,code\n1,a,wuhu\n", "x"),
            [],
        )

    def test_changed_row_fails(self) -> None:
        new = LEDGER.replace("dwnx", "zzzz") + "3,c,abcd\n"
        self.assertEqual(
            vet_db_pr.check_codes_append_only(LEDGER, new, "codes/courses.csv"),
            ["codes/courses.csv: existing rows changed"],
        )

    def test_skipped_number_fails(self) -> None:
        problems = vet_db_pr.check_codes_append_only(LEDGER, LEDGER + "4,c,abcd\n", "x")
        self.assertEqual(len(problems), 1)

    def test_bad_code_fails(self) -> None:
        problems = vet_db_pr.check_codes_append_only(LEDGER, LEDGER + "3,c,AB1\n", "x")
        self.assertEqual(len(problems), 1)

    def test_git_merge_base_comparison(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            repo = Path(tmp)

            def git(*args: str) -> None:
                subprocess.run(
                    ["git", "-C", str(repo), "-c", "user.name=t", "-c", "user.email=t@t",
                     "-c", "commit.gpgsign=false", *args],
                    check=True,
                    capture_output=True,
                )

            git("init", "-q", "-b", "main")
            (repo / "codes").mkdir()
            (repo / "codes/courses.csv").write_text(LEDGER, encoding="utf-8")
            git("add", ".")
            git("commit", "-q", "-m", "base")
            git("checkout", "-q", "-b", "good")
            (repo / "codes/courses.csv").write_text(LEDGER + "3,c,abcd\n", encoding="utf-8")
            git("commit", "-q", "-am", "append")
            git("checkout", "-q", "-b", "bad", "main")
            (repo / "codes/courses.csv").write_text("number,id,code\n1,a,wuhu\n", encoding="utf-8")
            git("commit", "-q", "-am", "drop")
            self.assertEqual(
                vet_db_pr.git_codes_violations(repo, "main", "good", ["codes/courses.csv"]), []
            )
            self.assertEqual(
                vet_db_pr.git_codes_violations(repo, "main", "bad", ["codes/courses.csv"]),
                ["codes/courses.csv: existing rows changed"],
            )

    def test_unverified_ledger_change_disables_auto_merge(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            built = Path(tmp) / "built.sqlite"
            create_sample_db(built)
            report = vet_db_pr.inspect_database(
                db_path=built,
                published_db_path=None,
                changed_files=["course-data", "codes/courses.csv"],
            )
            self.assertFalse(report.narrow_scope_ok)
            self.assertFalse(report.auto_merge_eligible)
            self.assertFalse(report.all_gates_passed)

    def test_empty_changes_disqualify_auto_merge(self) -> None:
        ok, non_sub = vet_db_pr.check_narrow_scope([])
        self.assertFalse(ok)
        self.assertEqual(non_sub, [])


class TestDatabaseVetting(unittest.TestCase):
    def test_a_release_without_a_baseline_fails(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            built = Path(tmp) / "built.sqlite"
            create_sample_db(built)
            report = vet_db_pr.inspect_database(
                db_path=built, published_db_path=None, changed_files=[], require_baseline=True
            )
            self.assertFalse(report.all_gates_passed)
            (gate,) = [g for g in report.gates if g.name == "Baseline to compare with"]
            self.assertIn("the published database", gate.summary)

    def test_a_failed_gate_passes_when_accepted_for_its_commit(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            pub, built = root / "published.sqlite", root / "built.sqlite"
            create_sample_db(pub)
            create_sample_db(built, courses=90)
            gate = "Non-negative growth vs the release before"
            acceptance = vet_db_pr.vet_catalog.Acceptance("17e46d1", gate, "courses merged")
            for commit, passed in (("17e46d1abc", True), ("0000000abc", False)):
                report = vet_db_pr.inspect_database(
                    db_path=built,
                    published_db_path=pub,
                    changed_files=["course-data"],
                    acceptances=[acceptance],
                    course_data_commit=commit,
                )
                self.assertEqual(report.all_gates_passed, passed, commit)

    def test_valid_growth_passes_and_is_auto_merge_eligible(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            pub = root / "published.sqlite"
            built = root / "built.sqlite"
            create_sample_db(pub)
            create_sample_db(
                built,
                courses=102,
                course_offerings=510,
                sections=1030,
                instructors=205,
                subjects=50,
                grades=820,
            )
            report = vet_db_pr.inspect_database(
                db_path=built,
                published_db_path=pub,
                changed_files=["course-data"],
            )
            self.assertTrue(report.narrow_scope_ok)
            self.assertTrue(report.all_gates_passed)
            self.assertTrue(report.auto_merge_eligible)
            md = vet_db_pr.render_markdown(report)
            self.assertIn("Course DB Submodule Vetting Scorecard: PASS", md)
            self.assertIn("`eligible`", md)
            self.assertIn("`grades` (grade_distributions)", md)

    def test_non_submodule_change_disables_auto_merge(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            built = root / "built.sqlite"
            create_sample_db(built)
            report = vet_db_pr.inspect_database(
                db_path=built,
                published_db_path=None,
                changed_files=["course-data", "src/main/kotlin/App.kt"],
            )
            self.assertTrue(report.all_gates_passed)
            self.assertFalse(report.narrow_scope_ok)
            self.assertFalse(report.auto_merge_eligible)

    def test_negative_growth_fails_gate(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            pub = root / "published.sqlite"
            built = root / "built.sqlite"
            create_sample_db(pub, grades=800)
            create_sample_db(built, grades=750)
            report = vet_db_pr.inspect_database(
                db_path=built,
                published_db_path=pub,
                changed_files=["course-data"],
            )
            self.assertFalse(report.all_gates_passed)
            self.assertFalse(report.auto_merge_eligible)
            gate = {g.name: g for g in report.gates}["Non-negative growth vs the release before"]
            self.assertFalse(gate.passed)

    def test_excessive_growth_fails_sanity_bound(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            pub = root / "published.sqlite"
            built = root / "built.sqlite"
            create_sample_db(pub, sections=1000)
            create_sample_db(built, sections=1500)
            report = vet_db_pr.inspect_database(
                db_path=built,
                published_db_path=pub,
                changed_files=["course-data"],
            )
            self.assertFalse(report.all_gates_passed)
            gate = {g.name: g for g in report.gates}["Growth sanity bound (<= +25%)"]
            self.assertFalse(gate.passed)

    def test_blank_primary_key_fails(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            built = root / "built.sqlite"
            create_sample_db(built, blank_course_id=True)
            report = vet_db_pr.inspect_database(
                db_path=built,
                published_db_path=None,
                changed_files=["course-data"],
            )
            self.assertFalse(report.all_gates_passed)
            gate = {g.name: g for g in report.gates}["No null or blank primary keys"]
            self.assertFalse(gate.passed)

    def test_cli_outputs_json_and_markdown(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            built = root / "built.sqlite"
            create_sample_db(built, grades_table_name="grade_distributions")
            md_out = root / "scorecard.md"
            json_out = root / "summary.json"
            rc = vet_db_pr.main(
                [
                    "--repo",
                    str(root),
                    "--changed-files",
                    "course-data",
                    "--db",
                    str(built),
                    "--markdown-out",
                    str(md_out),
                    "--json-out",
                    str(json_out),
                ]
            )
            self.assertEqual(rc, 0)
            self.assertTrue(md_out.is_file())
            data = json.loads(json_out.read_text(encoding="utf-8"))
            self.assertTrue(data["all_gates_passed"])
            self.assertTrue(data["auto_merge_eligible"])


if __name__ == "__main__":
    unittest.main()

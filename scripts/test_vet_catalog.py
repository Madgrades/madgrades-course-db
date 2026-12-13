#!/usr/bin/env python3
"""Unit tests for scripts/vet_catalog.py."""

from __future__ import annotations

import csv
import sqlite3
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import vet_catalog  # noqa: E402


def catalog_db(
    path: Path,
    *,
    designations: int = 100,
    requisites: tuple[int, int] = (80, 20),
    categories: tuple[str, ...] = ("breadth", "level"),
    drop: str | None = None,
) -> sqlite3.Connection:
    """A database with the catalog and rank tables, 100 rows each unless set. `requisites` is
    (full, partial)."""
    conn = sqlite3.connect(path)
    for table, _ in vet_catalog.CATALOG_TABLES:
        if table == drop:
            continue
        if table == "current_course_designation":
            conn.execute(f"CREATE TABLE {table} (course_id TEXT, category TEXT)")
            conn.executemany(
                f"INSERT INTO {table} VALUES (?, ?)",
                [(f"c{i}", categories[i % len(categories)]) for i in range(designations)],
            )
        elif table == "current_course_requisite":
            conn.execute(f"CREATE TABLE {table} (course_id TEXT, status TEXT)")
            full, partial = requisites
            conn.executemany(
                f"INSERT INTO {table} VALUES (?, ?)",
                [(f"c{i}", "full") for i in range(full)]
                + [(f"p{i}", "partial") for i in range(partial)],
            )
        else:
            conn.execute(f"CREATE TABLE {table} (id INTEGER)")
            conn.executemany(f"INSERT INTO {table} VALUES (?)", [(i,) for i in range(100)])
    conn.commit()
    return conn


def write_csv(path: Path, header: list[str], rows: list[list[str]]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("w", newline="", encoding="utf-8") as f:
        w = csv.writer(f)
        w.writerow(header)
        w.writerows(rows)


def guide(
    tables: Path,
    edition: str,
    *,
    courses: int = 100,
    full: int = 80,
    designations: int = 200,
    unresolved: int = 0,
    seed: int = 0,
) -> None:
    """One guide edition: `courses` courses, requisites for 100 of them with `full` read in
    full, and 50 requisite edges of which `unresolved` name no course in the edition."""
    write_csv(
        tables / "catalog_course" / f"{edition}.csv",
        ["code"],
        [[f"c{i}"] for i in range(courses)],
    )
    write_csv(
        tables / "catalog_requisite" / f"{edition}.csv",
        ["code", "status"],
        [[f"c{i}", "full" if i < full else "partial"] for i in range(100)],
    )
    write_csv(
        tables / "catalog_requisite_edge" / f"{edition}.csv",
        ["code", "required_code"],
        [[f"c{i}", f"gone{i}" if i < unresolved else f"c{i + 1}"] for i in range(50)],
    )
    write_csv(
        tables / "catalog_designation" / f"{edition}.csv",
        ["code", "category"],
        [[f"c{i}", "level"] for i in range(designations)],
    )
    write_csv(
        tables / "catalog_listing" / f"{edition}.csv",
        ["code"],
        [[f"c{i}"] for i in range(seed + 30)],
    )


def ranks(tables: Path, edition: str, *, rows: int = 100, offset: int = 0) -> None:
    write_csv(
        tables / vet_catalog.RANK_TABLE / f"{edition}.csv",
        ["edition_id", "period_id", "code", "rank"],
        [[edition, "p", f"c{i}", str(i + offset)] for i in range(rows)],
    )


def failed(checks: list[vet_catalog.Check]) -> dict[str, vet_catalog.Check]:
    return {c.name: c for c in checks if not c.passed}


class DatabaseChecksTest(unittest.TestCase):
    def setUp(self) -> None:
        self.dir = tempfile.TemporaryDirectory()
        self.root = Path(self.dir.name)
        self.published = catalog_db(self.root / "published.sqlite")

    def tearDown(self) -> None:
        self.published.close()
        self.dir.cleanup()

    def built(self, **kwargs) -> sqlite3.Connection:
        self.builds = getattr(self, "builds", 0) + 1
        conn = catalog_db(self.root / f"built{self.builds}.sqlite", **kwargs)
        self.addCleanup(conn.close)
        return conn

    def test_passes_an_unchanged_database(self) -> None:
        self.assertEqual(failed(vet_catalog.database_checks(self.built(), self.published)), {})

    def test_fails_a_dropped_catalog_table(self) -> None:
        problems = failed(
            vet_catalog.database_checks(self.built(drop="course_listings"), self.published)
        )
        (check,) = problems.values()
        self.assertIn("course_listings (cross-listings): missing, had 100 rows", check.details)

    def test_allows_five_percent_and_fails_more(self) -> None:
        self.assertEqual(
            failed(vet_catalog.database_checks(self.built(designations=105), self.published)), {}
        )
        problems = failed(vet_catalog.database_checks(self.built(designations=94), self.published))
        self.assertEqual(len(problems), 1)

    def test_fails_a_drop_of_over_a_point_in_requisites_read_in_full(self) -> None:
        # 80% to 78.0%: two points.
        problems = failed(
            vet_catalog.database_checks(self.built(requisites=(78, 22)), self.published)
        )
        self.assertIn("Requisites read in full drop <= 1 point", problems)
        self.assertEqual(
            failed(vet_catalog.database_checks(self.built(requisites=(79, 21)), self.published)),
            {},
        )

    def test_fails_a_lost_designation_category(self) -> None:
        problems = failed(
            vet_catalog.database_checks(self.built(categories=("level",)), self.published)
        )
        self.assertEqual(problems["Every designation category kept"].summary, "lost breadth")


class EditionChecksTest(unittest.TestCase):
    def setUp(self) -> None:
        self.dir = tempfile.TemporaryDirectory()
        self.old = Path(self.dir.name) / "old"
        self.new = Path(self.dir.name) / "new"
        for tables in (self.old, self.new):
            guide(tables, "2024-25.1", courses=100, seed=0)
            ranks(tables, "2024-25.1", offset=0)
        guide(self.new, "2025-26.1", courses=102, seed=1)
        ranks(self.new, "2025-26.1", offset=1)

    def tearDown(self) -> None:
        self.dir.cleanup()

    def test_passes_unchanged_editions_and_a_similar_new_one(self) -> None:
        self.assertEqual(failed(vet_catalog.edition_checks(self.new, self.old)), {})

    def test_fails_a_reparsed_edition_that_lost_designations(self) -> None:
        guide(self.new, "2024-25.1", designations=180)
        (check,) = failed(vet_catalog.edition_checks(self.new, self.old)).values()
        self.assertTrue(any("designations" in d for d in check.details), check.details)

    def test_fails_a_new_edition_far_from_the_one_before(self) -> None:
        guide(self.new, "2025-26.1", full=70, seed=1)
        (check,) = failed(vet_catalog.edition_checks(self.new, self.old)).values()
        self.assertTrue(any("2025-26.1" in d for d in check.details), check.details)

    def test_fails_a_rise_in_unresolved_references_past_the_floor(self) -> None:
        guide(self.old, "2024-25.1", unresolved=40)
        guide(self.new, "2024-25.1", unresolved=48)
        guide(self.new, "2025-26.1", courses=102, unresolved=48, seed=1)
        (check,) = failed(vet_catalog.edition_checks(self.new, self.old)).values()
        self.assertEqual(len(check.details), 1, check.details)
        self.assertIn("2024-25.1 vs the release before: unresolved", check.details[0])

    def test_holds_a_new_edition_to_wider_bounds(self) -> None:
        # Like 2025-26.2 to 2026-27.1: 24% more designations and 30% more unresolved references.
        guide(self.old, "2024-25.1", unresolved=30)
        guide(self.new, "2024-25.1", unresolved=30)
        guide(self.new, "2025-26.1", courses=102, designations=248, unresolved=39, seed=1)
        self.assertEqual(failed(vet_catalog.edition_checks(self.new, self.old)), {})
        guide(self.new, "2025-26.1", courses=102, designations=270, unresolved=39, seed=1)
        (check,) = failed(vet_catalog.edition_checks(self.new, self.old)).values()
        self.assertTrue(any("designations" in d for d in check.details), check.details)

    def test_fails_an_edition_that_went_missing(self) -> None:
        guide(self.old, "2023-24.1")
        (check,) = failed(vet_catalog.edition_checks(self.new, self.old)).values()
        self.assertIn("guide 2023-24.1: in the release before, missing now", check.details)

    def test_fails_two_new_editions_with_identical_counts(self) -> None:
        guide(self.new, "2025-26.1", courses=100, seed=0)
        problems = failed(vet_catalog.edition_checks(self.new, self.old))
        self.assertIn("No two editions with identical counts", problems)

    def test_fails_two_rank_editions_with_the_same_rows(self) -> None:
        ranks(self.new, "2025-26.1", offset=0)
        problems = failed(vet_catalog.edition_checks(self.new, self.old))
        self.assertIn("No two editions with identical counts", problems)

    def test_notes_a_pair_the_release_before_had(self) -> None:
        for tables in (self.old, self.new):
            guide(tables, "2023-24.1", courses=100, seed=0)
        checks = vet_catalog.edition_checks(self.new, self.old)
        self.assertEqual(failed(checks), {})
        (pairs,) = [c for c in checks if c.name == "No two editions with identical counts"]
        self.assertIn("known from the release before: 2023-24.1 = 2024-25.1", pairs.summary)


class NothingComparedTest(unittest.TestCase):
    def test_a_release_before_without_catalog_tables_fails_when_required(self) -> None:
        with tempfile.TemporaryDirectory() as d:
            root = Path(d)
            built = catalog_db(root / "built.sqlite")
            empty = sqlite3.connect(root / "empty.sqlite")
            self.addCleanup(built.close)
            self.addCleanup(empty.close)
            name = "Catalog and rank tables within bounds of the release before"
            self.assertNotIn(name, failed(vet_catalog.database_checks(built, empty)))
            self.assertIn(
                name, failed(vet_catalog.database_checks(built, empty, require_compared=True))
            )

    def test_published_tables_with_no_editions_fail_when_required(self) -> None:
        with tempfile.TemporaryDirectory() as d:
            root = Path(d)
            guide(root / "new", "2024-25.1")
            (root / "old").mkdir()
            self.assertEqual(failed(vet_catalog.edition_checks(root / "new", root / "old")), {})
            (check,) = failed(
                vet_catalog.edition_checks(root / "new", root / "old", require_compared=True)
            ).values()
            self.assertIn("no editions in", check.summary)


class AllChecksTest(unittest.TestCase):
    def test_widens_the_catalog_bound_when_a_release_adds_an_edition(self) -> None:
        with tempfile.TemporaryDirectory() as d:
            root = Path(d)
            old, new = root / "old", root / "new"
            guide(old, "2024-25.1")
            guide(new, "2024-25.1")
            published = catalog_db(root / "published.sqlite")
            built = catalog_db(root / "built.sqlite", designations=120)
            self.addCleanup(published.close)
            self.addCleanup(built.close)
            name = "Catalog and rank tables within bounds of the release before"
            self.assertIn(name, failed(vet_catalog.all_checks(built, published, new, old)))
            guide(new, "2025-26.1", courses=102, seed=1)
            self.assertEqual(failed(vet_catalog.all_checks(built, published, new, old)), {})


class AcceptancesTest(unittest.TestCase):
    def test_refuses_to_accept_a_soundness_gate(self) -> None:
        with tempfile.TemporaryDirectory() as d:
            path = Path(d) / "accepted.tsv"
            path.write_text("17e46d1\tSQLite integrity_check\tlooks fine\n", encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "can't be accepted"):
                vet_catalog.read_acceptances(path)
            path.write_text("17e46d1 Every designation category kept\n", encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "not commit<TAB>gate<TAB>reason"):
                vet_catalog.read_acceptances(path)

    def test_accepts_a_gate_for_its_commit_only(self) -> None:
        with tempfile.TemporaryDirectory() as d:
            path = Path(d) / "accepted.tsv"
            path.write_text(
                "# commit\tgate\treason\n"
                "17e46d1\tEvery designation category kept\tThe guide dropped honors tags\n",
                encoding="utf-8",
            )
            acceptances = vet_catalog.read_acceptances(path)
        gate = "Every designation category kept"
        self.assertEqual(
            vet_catalog.accepted_reason(acceptances, "17e46d1abcdef", gate),
            "The guide dropped honors tags",
        )
        self.assertIsNone(vet_catalog.accepted_reason(acceptances, "0000000abcdef", gate))
        self.assertIsNone(vet_catalog.accepted_reason(acceptances, None, gate))


if __name__ == "__main__":
    unittest.main()

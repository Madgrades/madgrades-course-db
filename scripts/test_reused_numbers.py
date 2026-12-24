#!/usr/bin/env python3
"""Unit tests for scripts/reused_numbers.py."""

from __future__ import annotations

import sqlite3
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import reused_numbers  # noqa: E402

GRADES = ("a", "ab", "b", "bc", "c", "d", "f", "s", "u", "cr")


def database(path: Path, titles: dict[int, str], grades: int = 30) -> Path:
    """One course, POLI SCI 338, titled so in each term, with `grades` As a term."""
    conn = sqlite3.connect(path)
    conn.executescript(
        "CREATE TABLE courses (course_id TEXT, code TEXT, course_number TEXT);"
        "CREATE TABLE course_offerings (course_offering_id TEXT, course_id TEXT, term_code INTEGER);"
        "CREATE TABLE offerings (course_offering_id TEXT, title TEXT);"
        "CREATE TABLE subjects (subject_code TEXT, abbreviation TEXT);"
        "CREATE TABLE course_listings (course_id TEXT, position INTEGER, subject_code TEXT);"
        "INSERT INTO courses VALUES ('c', 'rtjv', '338');"
        "INSERT INTO subjects VALUES ('778', 'POLI SCI');"
        "INSERT INTO course_listings VALUES ('c', 0, '778');"
    )
    columns = ", ".join(f"{g}_count INTEGER" for g in GRADES)
    conn.execute(f"CREATE TABLE mv_course_terms (course_id TEXT, term_code INTEGER, {columns})")
    for term, title in titles.items():
        conn.execute("INSERT INTO course_offerings VALUES (?, 'c', ?)", (str(term), term))
        conn.execute("INSERT INTO offerings VALUES (?, ?)", (str(term), title))
        counts = (grades, *(0 for _ in GRADES[1:]))
        marks = ", ".join("?" * (len(GRADES) + 2))
        conn.execute(f"INSERT INTO mv_course_terms VALUES ({marks})", ("c", term, *counts))
    conn.commit()
    conn.close()
    return path


class ReusedNumbersTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.folder = Path(temp.name)

    def reuses(self, titles: dict[int, str], grades: int = 30) -> list[reused_numbers.Reuse]:
        path = self.folder / f"{len(list(self.folder.iterdir()))}.sqlite"
        return reused_numbers.read(database(path, titles, grades))

    def test_an_unrelated_title_after_a_gap_is_found(self):
        (reuse,) = self.reuses({1172: "Eur Union:Politics", 1222: "Civil Military Paradox in US"})
        self.assertEqual((reuse.code, reuse.listing), ("rtjv", "POLI SCI 338"))
        self.assertEqual((reuse.earlier_last_term, reuse.later_first_term), (1172, 1222))

    def test_a_term_without_a_title_does_not_shorten_the_gap(self):
        self.assertTrue(self.reuses({1172: "Eur Union:Politics", 1204: "", 1222: "Civil Military Paradox"}))

    def test_an_unrelated_title_the_next_year_is_found(self):
        self.assertTrue(self.reuses({1172: "Eur Union:Politics", 1182: "Civil Military Paradox"}))

    def test_a_shared_or_abbreviated_word_is_the_same_course(self):
        self.assertEqual(self.reuses({1172: "Human Resource Mgmt", 1212: "Management of People"}), [])

    def test_a_topics_number_is_left_alone(self):
        self.assertEqual(self.reuses({1172: "Special Topics", 1212: "Civil Military Paradox"}), [])

    def test_any_new_title_after_five_years_is_found(self):
        self.assertTrue(self.reuses({1172: "Hist of Central Asia", 1222: "Hist of East Asia"}))
        self.assertTrue(self.reuses({1172: "Topics in French", 1222: "Hist of East Asia"}))

    def test_a_title_that_comes_back_is_the_same_course(self):
        titles = {1172: "Eur Union:Politics", 1182: "Civil Military Paradox", 1192: "Eur Union:Politics"}
        self.assertEqual(self.reuses(titles), [])

    def test_a_course_with_few_earlier_grades_is_left_alone(self):
        self.assertEqual(self.reuses({1172: "Eur Union:Politics", 1222: "Civil Military Paradox"}, 19), [])

    def test_only_what_the_published_release_lacks_is_reported(self):
        before = self.reuses({1172: "Eur Union:Politics"})
        after = self.reuses({1172: "Eur Union:Politics", 1222: "Civil Military Paradox"})
        later = self.reuses({1172: "Eur Union:Politics", 1222: "Civil Military Paradox", 1224: "Paradoxes"})
        self.assertEqual(reused_numbers.new_reuses(after, before), after)
        self.assertEqual(reused_numbers.new_reuses(later, after), [])

    def test_a_warning_exits_0_and_writes_a_table_and_a_title(self):
        db = database(self.folder / "db.sqlite", {1172: "Eur Union:Politics", 1222: "Civil | Military"})
        markdown, title = self.folder / "warning.md", self.folder / "title.txt"
        args = ["--db", str(db), "--markdown-out", str(markdown), "--title-out", str(title)]
        self.assertEqual(reused_numbers.main(args), 0)
        self.assertIn("fall 2016 | Eur Union:Politics | 30 | fall 2021 | Civil \\| Military |", markdown.read_text())
        self.assertIn("POLI SCI 338", title.read_text())
        self.assertEqual(reused_numbers.main([*args, "--published-db", str(db)]), 0)
        self.assertEqual((markdown.read_text(), title.read_text()), ("", ""))


if __name__ == "__main__":
    unittest.main()

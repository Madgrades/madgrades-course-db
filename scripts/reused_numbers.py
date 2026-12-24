#!/usr/bin/env python3
"""Warns when a course number changes to what looks like another course.

A course is grouped by its subject and number, so a reused number joins two unrelated courses and
mixes their grades until config/splits.textproto splits them. This finds a number whose title changes
to one that has no word in common with any earlier one, however short the gap, and any new title after
five years or more, where the earlier course has enough grades to change what its page shows. It
compares the built database with the published one and reports only what is new.

It only warns: many are renames of the same course, which a person has to judge, above all after a
short gap. It misses a short gap's titles that are general ("Special Topics") or share a word.

Python 3 stdlib only.
"""

from __future__ import annotations

import argparse
import re
import sqlite3
import sys
from collections import defaultdict
from dataclasses import dataclass
from pathlib import Path

# After this long a new title is worth a look even when it shares a word with the old one.
LONG_GAP_YEARS = 5
MIN_EARLIER_GRADES = 20
SITE = "https://madgrades.com/courses/"

# Numbers for changing topics or individual work, whose titles say nothing about the course.
GENERAL_TITLE = re.compile(
    r"topic|semin|clerk|spec|independent|research|intern|workshop|stud(?:y|ies)|colloq|elective|"
    r"thesis|problems|practic|field|honors|rotation|lab\b|current|issues|selected|readings",
    re.IGNORECASE,
)
# Words that two unrelated courses often share.
COMMON_WORDS = frozenset(
    "the of and in to for a an i ii iii iv intro introduction introductory adv advanced basic "
    "principles fundamentals methods theory history hist applied course survey elementary elem "
    "intermediate intermed general contemporary modern".split()
)


@dataclass(frozen=True)
class Reuse:
    code: str
    listing: str
    earlier_titles: tuple[str, ...]
    earlier_last_term: int
    earlier_grades: int
    later_titles: tuple[str, ...]
    later_first_term: int


def term_year(term: int) -> int:
    """The calendar year: 1262 is fall 2025, 1264 spring 2026."""
    return 1900 + term // 10 - (term % 10 == 2)


def term_name(term: int) -> str:
    season = {2: "fall", 4: "spring", 6: "summer"}[term % 10]
    return f"{season} {term_year(term)}"


def words(title: str) -> list[str]:
    found = re.findall(r"[a-z0-9]+", title.lower().replace("'", ""))
    return [w for w in found if w not in COMMON_WORDS and len(w) > 1]


def abbreviates(short: str, long: str) -> bool:
    """"mgmt" abbreviates "management": the same first letter, and its letters in order."""
    rest = iter(long)
    return short[0] == long[0] and all(letter in rest for letter in short)


def related(one: str, other: str) -> bool:
    for a in words(one):
        for b in words(other):
            if a[:3] == b[:3] or abbreviates(a, b) or abbreviates(b, a):
                return True

    def initials(title: str) -> str:
        return "".join(w[0] for w in re.findall(r"[a-z0-9]+", title.lower()))

    return initials(one) == initials(other)


def find_reuses(conn: sqlite3.Connection) -> list[Reuse]:
    titles: dict[str, dict[int, set[str]]] = defaultdict(lambda: defaultdict(set))
    for course, term, title in conn.execute(
        "SELECT co.course_id, co.term_code, o.title FROM course_offerings co "
        "JOIN offerings o USING (course_offering_id) WHERE o.title <> ''"
    ):
        titles[course][term].add(title)
    found = []
    for course, by_term in titles.items():
        terms = sorted(by_term)
        for last, first in zip(terms, terms[1:]):
            earlier = set().union(*(by_term[t] for t in terms if t <= last))
            later = set().union(*(by_term[t] for t in terms if t >= first))
            if earlier & later:
                continue
            # Term codes count ten a year: 1172 to 1222 is fall 2016 to fall 2021.
            if first - last < 10 * LONG_GAP_YEARS and (
                any(GENERAL_TITLE.search(t) for t in by_term[last] | by_term[first])
                or any(related(a, b) for a in earlier for b in by_term[first])
            ):
                continue
            (grades,) = conn.execute(
                "SELECT coalesce(sum(a_count + ab_count + b_count + bc_count + c_count + d_count + "
                "f_count + s_count + u_count + cr_count), 0) FROM mv_course_terms "
                "WHERE course_id = ? AND term_code <= ?",
                (course, last),
            ).fetchone()
            if grades < MIN_EARLIER_GRADES:
                continue
            code, number = conn.execute(
                "SELECT code, course_number FROM courses WHERE course_id = ?", (course,)
            ).fetchone()
            subjects = [
                abbreviation
                for (abbreviation,) in conn.execute(
                    "SELECT coalesce(nullif(s.abbreviation, ''), l.subject_code) "
                    "FROM course_listings l JOIN subjects s USING (subject_code) "
                    "WHERE l.course_id = ? ORDER BY l.position",
                    (course,),
                )
            ]
            found.append(
                Reuse(code, f"{'/'.join(subjects)} {number}", tuple(sorted(earlier)), last, grades,
                      tuple(sorted(later)), first)
            )  # fmt: skip
    return sorted(found, key=lambda r: (-r.earlier_grades, r.code))


def new_reuses(built: list[Reuse], published: list[Reuse]) -> list[Reuse]:
    known = {(r.code, r.later_first_term) for r in published}
    return [r for r in built if (r.code, r.later_first_term) not in known]


def issue_title(reuses: list[Reuse]) -> str:
    names = ", ".join(r.listing for r in reuses)
    if len(names) > 180:
        names = names[:180].rsplit(",", 1)[0] + " and more"
    return f"Check whether course numbers were reused ({len(reuses)}): {names}"


def render_markdown(reuses: list[Reuse]) -> str:
    if not reuses:
        return ""

    def cell(titles: tuple[str, ...]) -> str:
        return "; ".join(t.replace("|", "\\|") for t in titles)

    lines = [
        "### Warning: course numbers that may be reused",
        "",
        "Each number's title changed, either to an unrelated one or after at least five years, so its",
        "page may mix two courses' grades. Many are renames, for which nothing is needed. If they are",
        "different courses, add a split to `config/splits.textproto` (CONTRIBUTING.md, \"Config\").",
        "This doesn't block the release.",
        "",
        "| Course | Until | Earlier title | Earlier grades | From | New title |",
        "| --- | --- | --- | ---: | --- | --- |",
    ]
    lines += [
        f"| [{r.listing}]({SITE}{r.code}) | {term_name(r.earlier_last_term)} | {cell(r.earlier_titles)} "
        f"| {r.earlier_grades:,} | {term_name(r.later_first_term)} | {cell(r.later_titles)} |"
        for r in reuses
    ]
    return "\n".join([*lines, ""])


def read(path: Path) -> list[Reuse]:
    conn = sqlite3.connect(f"{path.resolve().as_uri()}?mode=ro", uri=True)
    try:
        return find_reuses(conn)
    finally:
        conn.close()


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=(__doc__ or "").split("\n")[0])
    parser.add_argument("--db", type=Path, required=True, help="The built course-db.sqlite")
    parser.add_argument("--published-db", type=Path, help="Leave out what this release already has")
    parser.add_argument("--markdown-out", type=Path, help="Empty when there is nothing to warn about")
    parser.add_argument("--title-out", type=Path, help="A title for an issue, empty likewise")
    args = parser.parse_args(argv)
    reuses = new_reuses(read(args.db), read(args.published_db) if args.published_db else [])
    markdown = render_markdown(reuses)
    print(markdown or "No newly reused course numbers.")
    if args.markdown_out:
        args.markdown_out.write_text(markdown, encoding="utf-8")
    if args.title_out:
        args.title_out.write_text(issue_title(reuses) if reuses else "", encoding="utf-8")
    return 0


if __name__ == "__main__":
    sys.exit(main())

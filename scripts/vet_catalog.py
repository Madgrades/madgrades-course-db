"""Catalog and enrollment-rank checks for vet_db_pr.py.

Two kinds, each against the release before:

- The built database's catalog tables (designations, requisites, listings, descriptions) and
  enrollment ranks, as students see them: row counts within a bound, the share of requisites
  read in full, and every designation category kept.
- course-data's per-edition tables (`tables/<table>/<edition>.csv`): each Guide and DAPIR
  edition's coverage, compared with the same edition at the release before, or for an edition
  that's new, with the one before it. Two editions with identical counts are flagged, since
  that is usually the same PDF read twice.

The numbers and why: a release changes data only when course-data does, and a new edition moves
the current tables by its own few percent at most, so 5% is past what a real edition does.
Full-parse rates have sat within 0.5 points edition to edition since 2021-22, so a drop over one
point is a parser regression. Unresolved references swing more (355 to 415 between 2025-26
editions), so they get 15%.
"""

from __future__ import annotations

import csv
import hashlib
import sqlite3
from collections import Counter
from dataclasses import dataclass
from pathlib import Path

TABLE_BOUND_PCT = 5.0
FULL_RATE_MAX_DROP_POINTS = 1.0
UNRESOLVED_MAX_RISE_PCT = 15.0


@dataclass(frozen=True)
class Bounds:
    count_pct: float
    full_rate_drop_points: float
    unresolved_rise_pct: float


# An edition against itself in the release before: a re-parse should barely move it.
SAME_EDITION = Bounds(TABLE_BOUND_PCT, FULL_RATE_MAX_DROP_POINTS, UNRESOLVED_MAX_RISE_PCT)
# A new edition against the one before it, and the catalog tables in a release that adds one:
# neighbouring editions differ more (2026-27.1 has 24% more designations and 30% more
# unresolved references than 2025-26.2), so only a gross change fails.
NEW_EDITION = Bounds(30.0, 5.0, 50.0)
# Below this many, a rise is noise; a few more unresolved references are allowed.
UNRESOLVED_FLOOR = 20

# The database's catalog and rank tables: (table, what students see from it).
CATALOG_TABLES: tuple[tuple[str, str], ...] = (
    ("current_course_designation", "catalog tags such as breadth and level"),
    ("current_course_requisite", "requisites"),
    ("current_course_requisite_edge", "requisite links between courses"),
    ("current_course_description", "course descriptions"),
    ("course_listings", "cross-listings"),
    ("current_enrollment_rank", "enrollment ranks"),
)

# course-data's per-edition tables, by source.
GUIDE_TABLES = ("catalog_course", "catalog_requisite", "catalog_designation", "catalog_listing")
RANK_TABLE = "dapir_rank"


@dataclass(frozen=True)
class Check:
    name: str
    passed: bool
    summary: str
    details: tuple[str, ...] = ()


@dataclass(frozen=True)
class EditionStats:
    """One edition's coverage. `source` is `guide` or `dapir`."""

    edition: str
    source: str
    counts: tuple[tuple[str, int], ...]
    full: int = 0
    parsed: int = 0
    unresolved: int = 0
    # For DAPIR editions, which all list 100 courses a term, the ranks themselves: their counts
    # match by design, so only the same rows twice is the same PDF twice.
    content: str = ""

    def count(self, name: str) -> int:
        return dict(self.counts).get(name, 0)

    @property
    def full_rate(self) -> float | None:
        """Requisites read in full, of those with any requisite text."""
        return self.full / self.parsed if self.parsed else None


def pct_change(old: int, new: int) -> float | None:
    return None if old == 0 else (new - old) / old * 100.0


def within(old: int, new: int, bound_pct: float) -> bool:
    change = pct_change(old, new)
    return new == 0 if change is None else abs(change) <= bound_pct


# The database ------------------------------------------------------------------------------


def table_count(conn: sqlite3.Connection, table: str) -> int | None:
    exists = conn.execute(
        "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?", (table,)
    ).fetchone()
    if exists is None:
        return None
    return int(conn.execute(f'SELECT COUNT(*) FROM "{table}"').fetchone()[0])


def requisite_full_rate(conn: sqlite3.Connection) -> float | None:
    if table_count(conn, "current_course_requisite") is None:
        return None
    full, parsed = conn.execute(
        "SELECT SUM(status = 'full'), SUM(status != 'none') FROM current_course_requisite"
    ).fetchone()
    return None if not parsed else full / parsed


def designation_categories(conn: sqlite3.Connection) -> Counter[str]:
    if table_count(conn, "current_course_designation") is None:
        return Counter()
    return Counter(
        dict(
            conn.execute(
                "SELECT category, COUNT(*) FROM current_course_designation GROUP BY category"
            ).fetchall()
        )
    )


def database_checks(
    conn: sqlite3.Connection,
    published: sqlite3.Connection | None,
    bound_pct: float = TABLE_BOUND_PCT,
    require_compared: bool = False,
) -> list[Check]:
    """The built database's catalog and rank tables against the release before's. `bound_pct` is
    wider when the release adds an edition, since the current catalog then moves to it."""
    if published is None:
        return [Check("Catalog and rank tables vs the release before", True, "no published baseline")]
    counts: list[str] = []
    problems: list[str] = []
    for table, what in CATALOG_TABLES:
        old, new = table_count(published, table), table_count(conn, table)
        if old is None:
            continue  # The release before didn't have it yet.
        if new is None:
            problems.append(f"{table} ({what}): missing, had {old:,} rows")
            continue
        change = pct_change(old, new)
        counts.append(f"{table}: {old:,} -> {new:,}" + ("" if change is None else f" ({change:+.1f}%)"))
        if not within(old, new, bound_pct):
            problems.append(f"{table} ({what}): {old:,} -> {new:,} rows, past +/-{bound_pct:.0f}%")
    # A release before with none of these tables compares nothing, which mustn't pass a release
    # as in bounds.
    if require_compared and not counts and not problems:
        problems.append("the release before has none of the catalog and rank tables")
    checks = [
        Check(
            "Catalog and rank tables within bounds of the release before",
            not problems,
            f"{len(counts)} tables compared" if not problems else f"{len(problems)} tables out of bounds",
            tuple(problems or counts),
        )
    ]

    old_rate, new_rate = requisite_full_rate(published), requisite_full_rate(conn)
    if old_rate is not None:
        # Rounded, so a drop of exactly the bound isn't past it by a float's error.
        drop = round((old_rate - (new_rate or 0.0)) * 100.0, 9)
        checks.append(
            Check(
                f"Requisites read in full drop <= {FULL_RATE_MAX_DROP_POINTS:g} point",
                new_rate is not None and drop <= FULL_RATE_MAX_DROP_POINTS,
                f"{old_rate:.1%} -> {new_rate:.1%}" if new_rate is not None else "no requisites",
            )
        )

    old_categories, new_categories = designation_categories(published), designation_categories(conn)
    lost = sorted(c for c in old_categories if new_categories[c] == 0)
    checks.append(
        Check(
            "Every designation category kept",
            not lost,
            f"{len(new_categories)} categories" if not lost else f"lost {', '.join(lost)}",
            tuple(f"{c}: {old_categories[c]:,} -> 0" for c in lost),
        )
    )
    return checks


# course-data's per-edition tables -----------------------------------------------------------


def read_csv(path: Path) -> list[dict[str, str]]:
    if not path.is_file():
        return []
    csv.field_size_limit(1 << 30)
    with path.open(newline="", encoding="utf-8") as f:
        return list(csv.DictReader(f))


def guide_edition(tables: Path, edition: str) -> EditionStats:
    def rows(table: str) -> list[dict[str, str]]:
        return read_csv(tables / table / f"{edition}.csv")

    courses = rows("catalog_course")
    codes = {r["code"] for r in courses}
    requisites = rows("catalog_requisite")
    status = Counter(r["status"] for r in requisites)
    edges = rows("catalog_requisite_edge")
    return EditionStats(
        edition=edition,
        source="guide",
        counts=(
            ("courses", len(courses)),
            ("requisites", len(requisites)),
            ("designations", len(rows("catalog_designation"))),
            ("listings", len(rows("catalog_listing"))),
        ),
        full=status["full"],
        parsed=sum(n for s, n in status.items() if s != "none"),
        unresolved=sum(1 for r in edges if r["required_code"] not in codes),
    )


def rank_edition(tables: Path, edition: str) -> EditionStats:
    ranks = read_csv(tables / RANK_TABLE / f"{edition}.csv")
    rows = sorted(
        "\t".join(v for k, v in r.items() if k not in ("edition_id", "period_id")) for r in ranks
    )
    return EditionStats(
        edition=edition,
        source="dapir",
        counts=(("ranks", len(ranks)),),
        content=hashlib.sha256("\n".join(rows).encode()).hexdigest(),
    )


def load_editions(tables: Path) -> list[EditionStats]:
    """Every edition in course-data's `tables/`, oldest first within each source."""
    guide = sorted(p.stem for p in (tables / "catalog_course").glob("*.csv"))
    ranks = sorted(p.stem for p in (tables / RANK_TABLE).glob("*.csv"))
    return [guide_edition(tables, e) for e in guide] + [rank_edition(tables, e) for e in ranks]


def compare_edition(
    old: EditionStats, new: EditionStats, against: str, bounds: Bounds = SAME_EDITION
) -> list[str]:
    """Why `new` isn't within bounds of `old`, or nothing."""
    label = f"{new.source} {new.edition} vs {against}"
    problems: list[str] = []
    for name, old_count in old.counts:
        new_count = new.count(name)
        if not within(old_count, new_count, bounds.count_pct):
            change = pct_change(old_count, new_count)
            problems.append(
                f"{label}: {name} {old_count:,} -> {new_count:,}"
                + ("" if change is None else f" ({change:+.1f}%, bound +/-{bounds.count_pct:.0f}%)")
            )
    if old.full_rate is not None:
        new_rate = new.full_rate or 0.0
        if round((old.full_rate - new_rate) * 100.0, 9) > bounds.full_rate_drop_points:
            problems.append(
                f"{label}: requisites read in full {old.full_rate:.1%} -> {new_rate:.1%} "
                f"(bound -{bounds.full_rate_drop_points:g} points)"
            )
    allowed = max(old.unresolved * (1 + bounds.unresolved_rise_pct / 100.0), old.unresolved + 3)
    if old.unresolved >= UNRESOLVED_FLOOR and new.unresolved > allowed:
        problems.append(
            f"{label}: unresolved course references {old.unresolved:,} -> {new.unresolved:,} "
            f"(bound +{bounds.unresolved_rise_pct:.0f}%)"
        )
    return problems


def identical_pairs(editions: list[EditionStats]) -> set[tuple[str, str]]:
    """Pairs of editions of one source with the same counts (for DAPIR, the same ranks), which
    are usually one PDF twice."""
    seen: dict[tuple[object, ...], str] = {}
    pairs: set[tuple[str, str]] = set()
    for e in editions:
        key = (e.source, e.counts, e.full, e.parsed, e.unresolved, e.content)
        if key in seen:
            pairs.add((seen[key], e.edition))
        else:
            seen[key] = e.edition
    return pairs


def edition_checks(
    tables: Path, published_tables: Path | None, require_compared: bool = False
) -> list[Check]:
    """Each edition's coverage against the release before. A new edition is compared with the
    one before it in its source."""
    editions = load_editions(tables)
    if not editions:
        return [Check("Per-edition catalog coverage", False, f"no editions in {tables}")]
    old_editions = load_editions(published_tables) if published_tables is not None else []
    if require_compared and published_tables is not None and not old_editions:
        # Given the release before's tables, finding no edition in them means they're wrong, not
        # that there is nothing to compare.
        return [
            Check(
                "Per-edition catalog and rank coverage vs the release before",
                False,
                f"no editions in {published_tables}",
            )
        ]
    old_by_key = {(e.source, e.edition): e for e in old_editions}

    problems: list[str] = []
    compared = 0
    previous: dict[str, EditionStats] = {}
    for e in editions:
        old = old_by_key.get((e.source, e.edition))
        if old is not None:
            problems.extend(compare_edition(old, e, "the release before"))
            compared += 1
        elif old_editions and e.source in previous:
            # New since the release before: compare it with the edition before it.
            problems.extend(
                compare_edition(previous[e.source], e, previous[e.source].edition, NEW_EDITION)
            )
            compared += 1
        previous[e.source] = e
    new_keys = {(e.source, e.edition) for e in editions}
    for key in sorted(old_by_key.keys() - new_keys):
        problems.append(f"{key[0]} {key[1]}: in the release before, missing now")

    checks = [
        Check(
            "Per-edition catalog and rank coverage vs the release before",
            not problems,
            (
                "no published baseline"
                if not old_editions
                else f"{compared} editions compared"
                if not problems
                else f"{len(problems)} problems"
            ),
            tuple(problems),
        )
    ]

    pairs = identical_pairs(editions)
    known = identical_pairs(old_editions) & pairs
    new_pairs = sorted(pairs - known)
    summary = f"{len(new_pairs)} new pairs" if new_pairs else "none new"
    if known:
        summary += "; known from the release before: " + ", ".join(
            f"{a} = {b}" for a, b in sorted(known)
        )
    checks.append(
        Check(
            "No two editions with identical counts",
            not new_pairs,
            summary,
            tuple(f"{a} and {b} have identical counts: the same PDF twice?" for a, b in new_pairs),
        )
    )
    return checks


# Accepted changes ---------------------------------------------------------------------------


@dataclass(frozen=True)
class Acceptance:
    course_data_commit: str
    gate: str
    reason: str


# Gates that judge how much the data changed, which a person can accept for one course-data commit.
# The others (integrity, missing tables, keys, ledgers, the baseline) check that the build is
# sound and can't be accepted.
ACCEPTABLE_GATES = (
    "Non-negative growth vs the release before",
    "Catalog and rank tables within bounds of the release before",
    "Requisites read in full drop <= 1 point",
    "Every designation category kept",
    "Per-edition catalog and rank coverage vs the release before",
    "No two editions with identical counts",
)


def read_acceptances(path: Path) -> list[Acceptance]:
    """`config/accepted-data-changes.tsv`: a failed gate a person checked and accepted, for one
    course-data commit only, so it lapses by itself once course-data moves on."""
    if not path.is_file():
        return []
    out: list[Acceptance] = []
    for line in path.read_text(encoding="utf-8").splitlines():
        if not line.strip() or line.startswith("#"):
            continue
        fields = line.split("\t", 2)
        if len(fields) != 3:
            raise ValueError(f"{path}: not commit<TAB>gate<TAB>reason: {line!r}")
        commit, gate, reason = (f.strip() for f in fields)
        if gate not in ACCEPTABLE_GATES and not gate.startswith("Growth sanity bound"):
            raise ValueError(f"{path}: {gate!r} can't be accepted; only {', '.join(ACCEPTABLE_GATES)}")
        out.append(Acceptance(commit, gate, reason))
    return out


def accepted_reason(
    acceptances: list[Acceptance], course_data_commit: str | None, gate: str
) -> str | None:
    if not course_data_commit:
        return None
    for a in acceptances:
        if (
            a.gate == gate
            and len(a.course_data_commit) >= 7
            and course_data_commit.startswith(a.course_data_commit)
        ):
            return a.reason
    return None


def all_checks(
    conn: sqlite3.Connection,
    published: sqlite3.Connection | None,
    tables: Path | None,
    published_tables: Path | None,
    require_compared: bool = False,
) -> list[Check]:
    adds_edition = (
        tables is not None
        and published_tables is not None
        and bool(
            {(e.source, e.edition) for e in load_editions(tables)}
            - {(e.source, e.edition) for e in load_editions(published_tables)}
        )
    )
    checks = database_checks(
        conn,
        published,
        NEW_EDITION.count_pct if adds_edition else TABLE_BOUND_PCT,
        require_compared,
    )
    if tables is not None:
        checks.extend(edition_checks(tables, published_tables, require_compared))
    return checks

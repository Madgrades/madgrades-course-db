#!/usr/bin/env python3
"""Automated submodule PR vetting and SQLite scorecard for madgrades-course-db.

Zero external dependencies (Python 3 stdlib only). Verifies narrow submodule-only
scope (only the course-data gitlink changed), inspects the built SQLite database
across core tables, compares row counts against the latest published release, and
emits a Markdown scorecard and JSON summary.
"""

from __future__ import annotations

import argparse
import json
import sqlite3
import subprocess
import sys
from dataclasses import asdict, dataclass
from pathlib import Path
from typing import Iterable

ALLOWED_SUBMODULE_PATH = "course-data"
SCORECARD_MARKER = "<!-- madgrades-vet-db-pr-scorecard -->"
DEFAULT_MAX_GROWTH_PCT = 25.0

# Logical table specs: (display_name, candidate_table_names_in_priority_order, key_column)
CORE_TABLE_SPECS: tuple[tuple[str, tuple[str, ...], str], ...] = (
    ("courses", ("courses",), "course_id"),
    ("course_offerings", ("course_offerings",), "course_offering_id"),
    ("sections", ("sections",), "section"),
    ("instructors", ("instructors",), "instructor_id"),
    ("subjects", ("subjects",), "subject_code"),
    ("grade_distributions", ("grades", "grade_distributions"), "term_code"),
)


@dataclass(frozen=True)
class GateResult:
    name: str
    passed: bool
    summary: str
    details: tuple[str, ...] = ()


@dataclass(frozen=True)
class TableStat:
    logical_name: str
    table_name: str
    row_count: int
    published_count: int | None
    delta_rows: int | None
    delta_pct: float | None


@dataclass(frozen=True)
class DbVetReport:
    changed_files: tuple[str, ...]
    non_submodule_files: tuple[str, ...]
    narrow_scope_ok: bool
    all_gates_passed: bool
    auto_merge_eligible: bool
    has_published_baseline: bool
    table_stats: tuple[TableStat, ...]
    gates: tuple[GateResult, ...]


def check_narrow_scope(changed_files: Iterable[str]) -> tuple[bool, list[str]]:
    files = [f.removeprefix("./") for f in changed_files if f.strip()]
    non_submodule = [f for f in files if f != ALLOWED_SUBMODULE_PATH]
    narrow_ok = files == [ALLOWED_SUBMODULE_PATH]
    return narrow_ok, non_submodule


def git_changed_files(repo: Path, base_ref: str, head_ref: str) -> list[str]:
    proc = subprocess.run(
        ["git", "-C", str(repo), "diff", "--name-only", f"{base_ref}...{head_ref}"],
        capture_output=True,
        text=True,
        check=True,
    )
    return [line.strip() for line in proc.stdout.splitlines() if line.strip()]


def is_gitlink_path(repo: Path, head_ref: str, rel_path: str) -> bool | None:
    """Return True if rel_path is a gitlink (mode 160000), False if not, None if not a git repo."""
    if not (repo / ".git").exists():
        return None
    proc = subprocess.run(
        ["git", "-C", str(repo), "ls-tree", head_ref, "--", rel_path],
        capture_output=True,
        text=True,
        check=False,
    )
    if proc.returncode != 0 or not proc.stdout.strip():
        return False
    mode = proc.stdout.strip().split()[0]
    return mode == "160000"


def list_sqlite_tables(conn: sqlite3.Connection) -> set[str]:
    rows = conn.execute("SELECT name FROM sqlite_master WHERE type = 'table'").fetchall()
    return {r[0] for r in rows}


def inspect_database(
    db_path: Path,
    published_db_path: Path | None,
    changed_files: list[str],
    repo: Path | None = None,
    head_ref: str = "HEAD",
    max_growth_pct: float = DEFAULT_MAX_GROWTH_PCT,
) -> DbVetReport:
    narrow_scope_ok, non_submodule_files = check_narrow_scope(changed_files)

    gitlink_violations: list[str] = []
    if narrow_scope_ok and repo is not None:
        is_link = is_gitlink_path(repo, head_ref, ALLOWED_SUBMODULE_PATH)
        if is_link is False:
            narrow_scope_ok = False
            gitlink_violations.append(
                f"{ALLOWED_SUBMODULE_PATH} is not a gitlink (mode 160000)"
            )

    missing_tables: list[str] = []
    empty_tables: list[str] = []
    null_key_violations: list[str] = []
    integrity_violations: list[str] = []
    negative_growth_violations: list[str] = []
    excessive_growth_violations: list[str] = []
    table_stats: list[TableStat] = []

    has_published = published_db_path is not None and published_db_path.is_file()
    published_counts: dict[str, int] = {}

    if has_published and published_db_path is not None:
        with sqlite3.connect(f"file:{published_db_path}?mode=ro", uri=True) as pub_conn:
            pub_tables = list_sqlite_tables(pub_conn)
            for logical_name, candidates, _ in CORE_TABLE_SPECS:
                actual = next((c for c in candidates if c in pub_tables), None)
                if actual is not None:
                    cnt = int(pub_conn.execute(f'SELECT COUNT(*) FROM "{actual}"').fetchone()[0])
                    published_counts[logical_name] = cnt

    if not db_path.is_file():
        integrity_violations.append(f"Database file not found: {db_path}")
    else:
        with sqlite3.connect(f"file:{db_path}?mode=ro", uri=True) as conn:
            ic_rows = [r[0] for r in conn.execute("PRAGMA integrity_check").fetchall()]
            if ic_rows != ["ok"]:
                integrity_violations.extend(str(r) for r in ic_rows[:10])

            existing_tables = list_sqlite_tables(conn)
            for logical_name, candidates, key_col in CORE_TABLE_SPECS:
                actual = next((c for c in candidates if c in existing_tables), None)
                if actual is None:
                    missing_tables.append(f"{logical_name} (expected one of {', '.join(candidates)})")
                    continue

                row_count = int(conn.execute(f'SELECT COUNT(*) FROM "{actual}"').fetchone()[0])
                if row_count <= 0:
                    empty_tables.append(f"{actual}: 0 rows")

                # Verify key column has no null or empty strings when present
                cols = {r[1] for r in conn.execute(f'PRAGMA table_info("{actual}")').fetchall()}
                if key_col in cols:
                    bad_keys = int(
                        conn.execute(
                            f'SELECT COUNT(*) FROM "{actual}" '
                            f'WHERE "{key_col}" IS NULL OR TRIM(CAST("{key_col}" AS TEXT)) = \'\''
                        ).fetchone()[0]
                    )
                    if bad_keys > 0:
                        null_key_violations.append(
                            f"{actual}.{key_col}: {bad_keys:,} null/blank values"
                        )

                pub_count = published_counts.get(logical_name)
                delta_rows: int | None = None
                delta_pct: float | None = None
                if pub_count is not None:
                    delta_rows = row_count - pub_count
                    if pub_count > 0:
                        delta_pct = (delta_rows / pub_count) * 100.0
                    if delta_rows < 0:
                        negative_growth_violations.append(
                            f"{actual}: dropped from {pub_count:,} to {row_count:,} ({delta_rows:+,})"
                        )
                    elif delta_pct is not None and delta_pct > max_growth_pct:
                        excessive_growth_violations.append(
                            f"{actual}: grew +{delta_pct:.1f}% ({pub_count:,} -> {row_count:,}, "
                            f"limit +{max_growth_pct:.1f}%)"
                        )

                table_stats.append(
                    TableStat(
                        logical_name=logical_name,
                        table_name=actual,
                        row_count=row_count,
                        published_count=pub_count,
                        delta_rows=delta_rows,
                        delta_pct=round(delta_pct, 2) if delta_pct is not None else None,
                    )
                )

    gates: list[GateResult] = [
        GateResult(
            name="SQLite integrity_check",
            passed=len(integrity_violations) == 0,
            summary="ok" if not integrity_violations else integrity_violations[0],
            details=tuple(integrity_violations[:10]),
        ),
        GateResult(
            name="Core tables present and non-empty",
            passed=len(missing_tables) == 0 and len(empty_tables) == 0,
            summary=(
                f"{len(table_stats)}/{len(CORE_TABLE_SPECS)} tables populated"
                if not missing_tables and not empty_tables
                else f"{len(missing_tables)} missing, {len(empty_tables)} empty"
            ),
            details=tuple((missing_tables + empty_tables)[:10]),
        ),
        GateResult(
            name="No null or blank primary keys",
            passed=len(null_key_violations) == 0,
            summary="0 violations" if not null_key_violations else f"{len(null_key_violations)} tables",
            details=tuple(null_key_violations[:10]),
        ),
        GateResult(
            name="Non-negative growth vs latest release",
            passed=len(negative_growth_violations) == 0,
            summary=(
                "no published baseline"
                if not has_published
                else (
                    "0 regressions"
                    if not negative_growth_violations
                    else f"{len(negative_growth_violations)} tables shrank"
                )
            ),
            details=tuple(negative_growth_violations[:10]),
        ),
        GateResult(
            name=f"Growth sanity bound (<= +{max_growth_pct:.0f}%)",
            passed=len(excessive_growth_violations) == 0,
            summary=(
                "no published baseline"
                if not has_published
                else (
                    "within bounds"
                    if not excessive_growth_violations
                    else f"{len(excessive_growth_violations)} tables exceeded bound"
                )
            ),
            details=tuple(excessive_growth_violations[:10]),
        ),
    ]

    if gitlink_violations:
        gates.append(
            GateResult(
                name="Submodule gitlink mode",
                passed=False,
                summary=gitlink_violations[0],
                details=tuple(gitlink_violations),
            )
        )

    all_gates_passed = all(g.passed for g in gates)
    auto_merge_eligible = narrow_scope_ok and all_gates_passed

    return DbVetReport(
        changed_files=tuple(changed_files),
        non_submodule_files=tuple(non_submodule_files),
        narrow_scope_ok=narrow_scope_ok,
        all_gates_passed=all_gates_passed,
        auto_merge_eligible=auto_merge_eligible,
        has_published_baseline=has_published,
        table_stats=tuple(table_stats),
        gates=tuple(gates),
    )


def render_markdown(report: DbVetReport) -> str:
    verdict = "PASS" if report.all_gates_passed else "FAIL"
    if not report.changed_files:
        scope_label = "no files changed"
    elif report.narrow_scope_ok:
        scope_label = "submodule-only (course-data)"
    else:
        scope_label = "non-submodule changes detected"
    auto_label = "eligible" if report.auto_merge_eligible else "manual review required"

    lines: list[str] = [
        SCORECARD_MARKER,
        f"## Course DB Submodule Vetting Scorecard: {verdict}",
        "",
        f"- **Scope:** `{scope_label}` ({len(report.changed_files)} changed files)",
        f"- **Auto-merge eligibility:** `{auto_label}`",
        f"- **Published baseline:** `{'compared' if report.has_published_baseline else 'none available'}`",
        "",
    ]

    if report.non_submodule_files:
        lines.append("### Non-submodule files modified (disables auto-merge)")
        lines.append("")
        for path in report.non_submodule_files[:20]:
            lines.append(f"- `{path}`")
        if len(report.non_submodule_files) > 20:
            lines.append(f"- ... and {len(report.non_submodule_files) - 20} more")
        lines.append("")

    if report.table_stats:
        lines.extend(
            [
                "### Database Row Counts",
                "",
                "| Table | Built rows | Published rows | Delta | Delta % |",
                "| --- | ---: | ---: | ---: | ---: |",
            ]
        )
        for ts in report.table_stats:
            label = (
                f"`{ts.table_name}`"
                if ts.table_name == ts.logical_name
                else f"`{ts.table_name}` ({ts.logical_name})"
            )
            pub_str = f"{ts.published_count:,}" if ts.published_count is not None else "n/a"
            drow_str = f"{ts.delta_rows:+,}" if ts.delta_rows is not None else "n/a"
            dpct_str = f"{ts.delta_pct:+.2f}%" if ts.delta_pct is not None else "n/a"
            lines.append(
                f"| {label} | {ts.row_count:,} | {pub_str} | {drow_str} | {dpct_str} |"
            )
        lines.append("")

    lines.extend(
        [
            "### Verification Gates",
            "",
            "| Gate | Status | Result |",
            "| --- | --- | --- |",
        ]
    )
    for g in report.gates:
        status = "PASS" if g.passed else "FAIL"
        lines.append(f"| {g.name} | {status} | {g.summary} |")

    failed_details = [g for g in report.gates if not g.passed and g.details]
    if failed_details:
        lines.append("")
        lines.append("### Failure Details")
        for g in failed_details:
            lines.append("")
            lines.append(f"**{g.name}**")
            for detail in g.details:
                lines.append(f"- `{detail}`")

    lines.append("")
    return "\n".join(lines)


def parse_args(argv: list[str]) -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        description="Vet a madgrades-course-db submodule PR and emit a scorecard."
    )
    parser.add_argument("--repo", type=Path, default=Path("."), help="Path to git repository")
    parser.add_argument("--base-ref", type=str, default=None, help="Base git ref for diff")
    parser.add_argument("--head-ref", type=str, default="HEAD", help="Head git ref for diff")
    parser.add_argument(
        "--changed-files",
        type=str,
        default=None,
        help="Comma-separated list of changed files (overrides git diff)",
    )
    parser.add_argument("--db", type=Path, required=True, help="Path to built course-db.sqlite")
    parser.add_argument(
        "--published-db",
        type=Path,
        default=None,
        help="Optional path to latest published course-db.sqlite for comparison",
    )
    parser.add_argument(
        "--max-growth-pct",
        type=float,
        default=DEFAULT_MAX_GROWTH_PCT,
        help="Maximum single-release row growth percentage before failing sanity bound",
    )
    parser.add_argument("--markdown-out", type=Path, default=None, help="Write Markdown scorecard")
    parser.add_argument("--json-out", type=Path, default=None, help="Write JSON summary")
    parser.add_argument(
        "--no-fail",
        action="store_true",
        help="Exit 0 even when gates fail (useful before posting PR comment)",
    )
    return parser.parse_args(argv)


def main(argv: list[str] | None = None) -> int:
    args = parse_args(sys.argv[1:] if argv is None else argv)
    repo = args.repo.resolve()

    if args.changed_files is not None:
        changed = [p.strip() for p in args.changed_files.split(",") if p.strip()]
    elif args.base_ref:
        changed = git_changed_files(repo, args.base_ref, args.head_ref)
    else:
        changed = []

    report = inspect_database(
        db_path=args.db,
        published_db_path=args.published_db,
        changed_files=changed,
        repo=repo,
        head_ref=args.head_ref,
        max_growth_pct=args.max_growth_pct,
    )
    markdown = render_markdown(report)

    if args.markdown_out:
        args.markdown_out.parent.mkdir(parents=True, exist_ok=True)
        args.markdown_out.write_text(markdown, encoding="utf-8")
    else:
        print(markdown)

    if args.json_out:
        args.json_out.parent.mkdir(parents=True, exist_ok=True)
        args.json_out.write_text(
            json.dumps(asdict(report), indent=2, sort_keys=True) + "\n",
            encoding="utf-8",
        )

    if not report.all_gates_passed and not args.no_fail:
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

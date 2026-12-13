#!/usr/bin/env python3
"""The promote workflow's decisions, from a Madgrades/dockerfiles checkout with its history
(README.md, "How new data arrives"). They need no network, so the workflow runs them in jobs
that hold no write token, and the tests run them on made-up repositories.

    scripts/promotion.py due DOCKERFILES [--soak-seconds N] [--now EPOCH]
        Prints JSON: {"beta", "production", "due", "reason"}. due is true only when production
        pins another release than the beta, both pin the same api-v2 image, production's pin
        never moved away from the beta's release (a rollback stays rolled back), and the beta's
        pin has been on main for the soak.

    scripts/promotion.py latest DOCKERFILES --latest TAG --created TAG=ISO8601 ...
        Prints "mark" or "leave": whether GitHub's latest release should move to production's
        pin. It moves forward to a newer release, and back to an older one only when production's
        pin moved to it after pinning the latest, as a rollback does.
"""

from __future__ import annotations

import argparse
import json
import re
import subprocess
import sys
import time
from pathlib import Path

PIN = re.compile(r"^ *MADGRADES_COURSE_DB_RELEASE: (db-\d{4}-\d{2}-\d{2}-[0-9a-f]{7})$", re.M)
API_IMAGE = re.compile(r"ghcr\.io/madgrades/api-v2:\S+")


class PinError(Exception):
    pass


def pin(dockerfiles: Path, env: str) -> str:
    pins = PIN.findall((dockerfiles / f"compose.{env}.yml").read_text(encoding="utf-8"))
    if len(pins) != 1:
        raise PinError(f"compose.{env}.yml must pin exactly one course-db release, not {len(pins)}")
    return pins[0]


def api_image(dockerfiles: Path, env: str) -> str | None:
    found = API_IMAGE.findall((dockerfiles / f"compose.{env}.yml").read_text(encoding="utf-8"))
    return found[0] if len(found) == 1 else None


def log(dockerfiles: Path, env: str, fmt: str, tag: str | None = None) -> list[str]:
    """main's commits to compose.<env>.yml, newest first, by its own first-parent history so a
    merge counts from when it merged; only those that added or removed `tag` as the pin if
    given."""
    pickaxe = [f"-SMADGRADES_COURSE_DB_RELEASE: {tag}"] if tag else []
    return subprocess.run(
        [
            "git",
            "log",
            "--first-parent",
            "--diff-merges=first-parent",
            # Without it, git log prints each merge's patch too.
            "--no-patch",
            f"--format={fmt}",
            *pickaxe,
            "HEAD",
            "--",
            f"compose.{env}.yml",
        ],
        cwd=dockerfiles,
        check=True,
        capture_output=True,
        text=True,
    ).stdout.split()


def pin_commits(dockerfiles: Path, env: str, tag: str) -> list[int]:
    """Commit times, newest first, of main's commits that added or removed `tag` as the pin."""
    out = log(dockerfiles, env, "%ct", tag)
    times = []
    for line in out:
        if not line.isdigit():
            raise PinError(f"git log gave {line!r} for a commit time")
        times.append(int(line))
    return times


def due(dockerfiles: Path, soak_seconds: int, now: int) -> dict[str, object]:
    beta, production = pin(dockerfiles, "beta"), pin(dockerfiles, "production")

    def answer(is_due: bool, reason: str) -> dict[str, object]:
        return {"beta": beta, "production": production, "due": is_due, "reason": reason}

    if beta == production:
        return answer(False, f"production already serves {beta}")
    if len(pin_commits(dockerfiles, "production", beta)) >= 2:
        return answer(False, f"production's pin moved away from {beta} before; leaving it")
    beta_image, production_image = api_image(dockerfiles, "beta"), api_image(dockerfiles, "production")
    if beta_image is None or beta_image != production_image:
        # The gates and the beta ran the release on the beta's api-v2; production's may not
        # read it.
        return answer(False, "production pins another api-v2 image than the beta")
    added = pin_commits(dockerfiles, "beta", beta)
    if not added:
        return answer(False, f"no commit on main pins {beta} on the beta")
    age = now - added[0]
    if age < soak_seconds:
        return answer(
            False,
            f"the beta has had {beta} for {age // 60} minutes; promoting after {soak_seconds // 60}",
        )
    return answer(True, f"the beta has had {beta} for {age // 60} minutes")


def mark_latest(dockerfiles: Path, latest: str | None, created: dict[str, str]) -> bool:
    production = pin(dockerfiles, "production")
    if production == latest:
        return False
    if production not in created:
        raise PinError(f"production pins {production}, which isn't a course-db release")
    if latest is None:
        return True
    if latest not in created:
        raise PinError(f"no creation time for the latest release {latest}")
    if created[production] > created[latest]:
        return True
    # Older than the latest: only when production went back to it, which is when production's
    # pin of it is no older on main than its last change to the latest (one commit can swap
    # them). A latest that production never pinned stays.
    order = log(dockerfiles, "production", "%H")
    latest_pins = log(dockerfiles, "production", "%H", latest)
    production_pins = log(dockerfiles, "production", "%H", production)
    if not latest_pins or not production_pins:
        return False
    return order.index(production_pins[0]) <= order.index(latest_pins[0])


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    sub = parser.add_subparsers(dest="command", required=True)
    d = sub.add_parser("due")
    d.add_argument("dockerfiles", type=Path)
    d.add_argument("--soak-seconds", type=int, default=3600)
    d.add_argument("--now", type=int, default=None)
    l = sub.add_parser("latest")
    l.add_argument("dockerfiles", type=Path)
    l.add_argument("--latest", default="")
    l.add_argument("--created", action="append", default=[], help="TAG=created_at")
    args = parser.parse_args(argv)
    try:
        if args.command == "due":
            now = args.now if args.now is not None else int(time.time())
            print(json.dumps(due(args.dockerfiles, args.soak_seconds, now)))
        else:
            created = dict(c.split("=", 1) for c in args.created)
            mark = mark_latest(args.dockerfiles, args.latest or None, created)
            print("mark" if mark else "leave")
    except PinError as e:
        print(f"error: {e}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))

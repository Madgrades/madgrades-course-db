#!/usr/bin/env bash
# The gates a built database must pass before it is published (README.md, "Releases"):
#
# 1. scripts/vet_db_pr.py against the previous release: core and catalog table counts, requisites
#    read in full, designation categories, and each course-data edition against the tables the
#    previous release was built from.
# 2. madgrades-verifier: CSV gates, each term against the totals in its registrar PDF, a
#    comparison of every grade row with course-data's CSVs, and live canaries against api-v2 and
#    site-v2 booted in Docker from API_IMAGE and SITE_IMAGE, serving this database. Every one of
#    those stages must pass; its sampled PDF audit is off and the report says so.
#
#   scripts/release-gate.sh OUT VERIFIER API_IMAGE SITE_IMAGE
#
# OUT is scripts/build-database.sh's output folder: OUT/course-db.sqlite, and the previous release
# in OUT/published/. VERIFIER is a madgrades-verifier checkout. Runs from this repo's root with
# course-data checked out. Writes the reports to OUT/gate/ and exits nonzero if any gate failed,
# after running them all, so both reports are complete. Needs Docker, Rust, git, Python 3
# and poppler-utils.
set -euo pipefail

out=$(realpath "$1") verifier=$(realpath "$2") api_image=$3 site_image=$4
gate=$out/gate
mkdir -p "$gate"
db=$(realpath "$out/course-db.sqlite")
published=$out/published/course-db.sqlite
course_data_commit=$(git -C course-data rev-parse HEAD)

# course-data's tables at the commit the previous release was built from. Without them, or
# without the previous release, the vet fails ("Baseline to compare with").
baseline=()
if [[ -f $published ]]; then
  baseline=(--published-db "$published")
  tables=$(scripts/published-tables.sh "$out")
  if [[ -n $tables ]]; then baseline+=(--published-tables-dir "$tables"); fi
fi

status=0
python3 -I scripts/vet_db_pr.py --repo . --db "$db" "${baseline[@]}" \
  --tables-dir course-data/tables --course-data-commit "$course_data_commit" --require-baseline \
  --markdown-out "$gate/vet-scorecard.md" --json-out "$gate/vet-summary.json" || status=1

# The verifier opens the newest database in its cache's course-data/course-db/, so it gets a
# folder holding only this one.
cache=$gate/verifier-cache
rm -rf "$cache"
mkdir -p "$cache/course-data/course-db"
ln "$db" "$cache/course-data/course-db/${RELEASE_TAG:-candidate}.sqlite" 2>/dev/null \
  || cp "$db" "$cache/course-data/course-db/${RELEASE_TAG:-candidate}.sqlite"
(
  cd "$verifier"
  # Only downloads the PDFs: the cache has a database already.
  cargo xtask setup --grades-dir "$OLDPWD/course-data/clean/grades" --cache-dir "$cache" \
    --pdf-commit "$(cat "$OLDPWD/course-data/pdf-archive.rev")" &&
    cargo xtask verify --grades-dir "$OLDPWD/course-data/clean/grades" --cache-dir "$cache" \
    --api-image "$api_image" --site-image "$site_image" \
    --require csv_gates --require pdf_grand_total --require sqlite_census --require site_canaries \
    --out-md "$gate/verify-report.md" --out-json "$gate/verify-report.json"
) || status=1
rm -rf "$cache"

# The reports are the evidence: a run that wrote none failed, whatever it returned.
for report in vet-scorecard.md vet-summary.json verify-report.md verify-report.json; do
  [[ -s $gate/$report ]] || { echo "::error::No $report."; status=1; }
done
exit "$status"

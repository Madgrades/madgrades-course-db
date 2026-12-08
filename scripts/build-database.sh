#!/usr/bin/env bash
# Builds course-db.sqlite into the given directory from the pinned course-data submodule, checking
# it against the last published release when there is one. Writes the build's report to report.txt
# there. Needs Docker, the GitHub CLI and a packaged jar (./mvnw package).
#
# With --assign-codes, when the build's only problem is courses or instructors without a code, it
# runs assign-codes, which appends their rows to codes/, and builds again. CI does this on pull
# requests and commits the new rows back to the branch.
set -euo pipefail

assign=false
if [[ "${1:-}" == --assign-codes ]]; then
  assign=true
  shift
fi
out=$(realpath "$1")
rm -rf "$out/published"
mkdir -p "$out/course-data" "$out/published"

# course-data's pinned extractor exports its tables as one SQLite database.
(cd course-data && docker compose run --rm -u "$(id -u):$(id -g)" -v "$out/course-data:/out" \
  extractor export -o /out tables)
input=$(ls "$out"/course-data/*.sqlite)

published=()
if gh release download --repo Madgrades/madgrades-course-db --pattern course-db.sqlite.gz \
  --dir "$out/published" 2>/dev/null; then
  gunzip "$out/published/course-db.sqlite.gz"
  published=(--published "$out/published/course-db.sqlite")
else
  echo "No published release to check against."
fi

build() {
  java -jar target/madgrades-course-db.jar build --database "$input" -o "$out/course-db.sqlite" \
    "${published[@]}" >"$out/report.txt"
}

# build exits 3 when the only problem is IDs without a code (MissingCodes.EXIT_CODE).
status=0
build || status=$?
if [[ $status -eq 3 && $assign == true ]]; then
  java -jar target/madgrades-course-db.jar assign-codes --database "$input"
  build
elif [[ $status -ne 0 ]]; then
  exit "$status"
fi
cat "$out/report.txt"

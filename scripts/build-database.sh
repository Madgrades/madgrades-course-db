#!/usr/bin/env bash
# Builds course-db.sqlite into the given directory from the pinned course-data submodule, checking
# it against the last published release when there is one. Writes the build's report to report.txt
# there, the superseded versions to course-history.sqlite, the catalog courses matching no course
# to catalog-unmatched.csv, and the archive manifests it read to archive/. RELEASE_TAG names the release it is for. Needs Docker, the GitHub CLI and a packaged jar (./mvnw package).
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

# The archive's source registry and edition manifests, at the commit course-data's pdf-archive.rev
# pins, for the provenance tables.
archive_commit=$(cat course-data/pdf-archive.rev)
rm -rf "$out/archive"
mkdir -p "$out/archive/manifest"
archive_file() {
  gh api -H "Accept: application/vnd.github.raw" \
    "repos/Madgrades/madgrades-pdf-archive/contents/$1?ref=$archive_commit" >"$out/archive/$1"
}
archive_file sources.textproto
for name in $(gh api "repos/Madgrades/madgrades-pdf-archive/contents/manifest?ref=$archive_commit" \
  --jq '.[].name | select(endswith(".tsv"))'); do
  archive_file "manifest/$name"
done
# Each edition folder's files.tsv, which names the release asset of every file kept outside git.
for path in $(gh api "repos/Madgrades/madgrades-pdf-archive/git/trees/$archive_commit?recursive=1" \
  --jq '.tree[].path | select(endswith("/files.tsv"))'); do
  mkdir -p "$out/archive/$(dirname "$path")"
  archive_file "$path"
done

# The newest release, not GitHub's latest: releases are published as not the latest until they
# reach production, and each is checked against the one before it.
published=()
# Drafts, which a failed upload can leave, were never gated.
previous=$(gh api "repos/Madgrades/madgrades-course-db/releases?per_page=20" \
  --jq '[.[] | select((.draft or .prerelease) | not)] | max_by(.published_at).tag_name // ""' 2>/dev/null || true)
if [[ -n $previous ]] && gh release download "$previous" --repo Madgrades/madgrades-course-db \
  --pattern course-db.sqlite.gz --dir "$out/published" 2>/dev/null; then
  gunzip "$out/published/course-db.sqlite.gz"
  published=(--published "$out/published/course-db.sqlite")
else
  echo "No published release to check against."
fi

build() {
  java -jar target/madgrades-course-db.jar build --database "$input" -o "$out/course-db.sqlite" \
    "${published[@]}" --archive "$out/archive" --archive-commit "$archive_commit" \
    --release-tag "${RELEASE_TAG:-}" --course-data-commit "$(git -C course-data rev-parse HEAD)" \
    --extractor-digest "$(grep -o 'sha256:[0-9a-f]*' course-data/compose.yaml | head -1)" \
    --history "$out/course-history.sqlite" --catalog-unmatched "$out/catalog-unmatched.csv" \
    >"$out/report.txt"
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

#!/usr/bin/env bash
# Downloads the registrar's PDFs madgrades-verifier checks the grade totals against, at the
# commit course-data's pdf-archive.rev names. Tries three times; a retry keeps the PDFs it has.
#
#   scripts/fetch-verifier-pdfs.sh VERIFIER COURSE_DATA CACHE
#
# CACHE needs its database already: without one, xtask setup downloads a release into it.
set -euo pipefail

verifier=$(realpath "$1") course_data=$(realpath "$2") cache=$(realpath "$3")
commit=$(cat "$course_data/pdf-archive.rev")

cd "$verifier"
for try in 1 2 3; do
  if cargo xtask setup --grades-dir "$course_data/clean/grades" --cache-dir "$cache" --pdf-commit "$commit"; then
    exit 0
  fi
  [[ $try = 3 ]] || sleep $((try * 30))
done
echo "::error::Couldn't download the registrar's PDFs."
exit 1

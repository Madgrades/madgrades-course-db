#!/usr/bin/env bash
# Extracts course-data's tables/ at the commit the published release in OUT/published/ was built
# from into OUT/published-tables/tables, for scripts/vet_db_pr.py's per-edition comparisons, and
# prints that path. Prints nothing when there is no published release or its commit can't be
# fetched; the vet's "Baseline to compare with" gate then fails a release.
#
#   scripts/published-tables.sh OUT
set -euo pipefail

out=$1
published=$out/published/course-db.sqlite
[[ -f $published ]] || exit 0
commit=$(python3 -I - "$published" <<'PY'
import sqlite3, sys
conn = sqlite3.connect(f"file:{sys.argv[1]}?mode=ro", uri=True)
print(conn.execute("SELECT course_data_commit FROM release_info").fetchone()[0])
PY
)
if ! git -C course-data cat-file -e "$commit^{commit}" 2>/dev/null \
  && ! git -C course-data fetch -q --depth 1 origin "$commit"; then
  echo "::warning::Couldn't fetch course-data $commit, the published release's tables." >&2
  exit 0
fi
rm -rf "$out/published-tables"
mkdir -p "$out/published-tables"
git -C course-data archive "$commit" tables | tar -x -C "$out/published-tables"
echo "$out/published-tables/tables"

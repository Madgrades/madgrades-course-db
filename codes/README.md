# Codes

The permanent number and short code of every course (`courses.csv`) and instructor (`instructors.csv`), which madgrades.com's URLs use: `/courses/<code>/<title>` and `/instructors/<code>/<name>`. Rows are only ever added, so a code leads to the same course or instructor for good. [docs/design.md](../docs/design.md#short-codes) has the design.

Each row has the number, the course's or instructor's ID when the number was given, and the number's code as `config/short_codes.textproto` encodes it. A course ID that was later replaced leads to the current course through `legacy_ids/`.

Never edit a row. `assign-codes` appends the rows a build needs (CONTRIBUTING.md).

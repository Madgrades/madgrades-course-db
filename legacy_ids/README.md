# Legacy IDs

Offering and course IDs that were published and later replaced. Rows are only ever added, so links to any ID Madgrades has published keep working.

`offerings.csv` has one row per replaced offering: its term code, course number, space-separated subject codes, offering ID and course ID. It starts with every offering in production's seed as of December 2026, from `ghcr.io/madgrades/uw-madison-pdf-archive@sha256:8083fea473328739ada589d20aa619757876e6b256bd06837e0f0a25f1fc96b1`. A test checks that the ID formulas reproduce every ID in it.

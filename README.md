# madgrades-course-db

Builds the Madgrades database from [madgrades-course-data](https://github.com/Madgrades/madgrades-course-data): stable course IDs, courses grouped across terms, and the tables the Madgrades API serves.

## How new data arrives

New course data reaches the Madgrades API with no one acting, and stops whenever a check fails. In short: a push to course-data's `main` → a sync pull request here (auto-merge) → the release gates → publish → a check of the published release → the release is marked the latest, which puts it live.

Each step starts the next one directly. The schedules in these workflows are backstops only: GitHub fires scheduled workflows in this repository rarely and late, so nothing may depend on one running on time.

Step by step:

1. [madgrades-course-data](https://github.com/Madgrades/madgrades-course-data) merges new registrar reports on its own (its README describes how).
2. Whenever course-data's `main` moves, its `notify-course-db.yml` starts [`sync-course-data.yml`](.github/workflows/sync-course-data.yml), which checks whether `main` moved past the pinned submodule; a two-hourly schedule backs this up, though GitHub fires it rarely. When it has, the workflow bumps the `course-data` submodule, builds the database, gives new courses and instructors their codes, and opens a pull request from `sync/course-data`. A build that would break an ID the last release published fails here, and no pull request opens.
3. CI and [`vet-submodule-pr.yml`](.github/workflows/vet-submodule-pr.yml) run on it. The vet job checks that only the submodule changed and the code ledgers only gained rows, and compares the database with the last release (see [Release gates](#release-gates)). When everything passes, it enables auto-merge, and `main`'s branch rules make GitHub wait for every check. It also warns, without blocking, when a course number's title changes to an unrelated one, or changes at all after five years or more ([`scripts/reused_numbers.py`](scripts/reused_numbers.py)), and opens an issue so a person can decide whether to split it.
4. After the merge, the sync workflow starts [`release.yml`](.github/workflows/release.yml), which builds the database again and runs the release gates. If any fails, nothing is published. Otherwise it publishes a release, marked as not the latest, with the gates' reports attached. A schedule also releases any `main` commit still without one.
5. The release workflow starts [`promote.yml`](.github/workflows/promote.yml), which downloads the release as published and runs madgrades-verifier on it again, against api-v2 and site-v2 booted from the images production runs at that moment. If it passes, the release is marked GitHub's latest. If it fails, the live site keeps its data and the workflow opens an issue.
6. Production's API follows the latest release. It checks every hour, downloads a new one, and swaps it in once it opens; until then it serves the one before.

Rolling back is marking the release before as the latest again (`gh release edit db-... --latest`); the API follows within the hour. Every merge to `main` here publishes a newer release that goes live, so fix or revert what was wrong with the data before merging anything else.

The jobs that build and check (Maven, the extractor's Docker image, the verifier's crates) hold only a read token. The jobs that publish or mark a release run no third-party code; the publish job checks the gate job's files by SHA-256 before uploading them. A release whose promotion failed goes live by running `promote.yml` again, or is replaced by the next release.

## Release gates

[`scripts/release-gate.sh`](scripts/release-gate.sh) runs before a release is published. Every gate must pass:

- **The database checks** ([`scripts/vet_db_pr.py`](scripts/vet_db_pr.py)), against the newest release and the course-data tables it was built from. Core tables must not shrink or grow past their bound. The catalog and enrollment-rank tables must stay within ±5% of the release before. The share of requisites read in full must not drop more than 1 point, and no designation category may disappear. Each catalog edition is compared with the same edition in the release before: counts stay within ±5%, the share of requisites read in full drops at most 1 point, and course references that match no course rise at most 15%. A new edition is compared with the one before it, and neighbouring editions differ more (2026-27.1 has 24% more designations than 2025-26.2), so its bounds are ±30%, 5 points and 50%; the catalog tables get ±30% in a release that adds an edition. An edition must not go missing, and no two editions may have identical counts, which usually means one PDF was read twice.
- **[madgrades-verifier](https://github.com/Madgrades/madgrades-verifier)** at the commit [`config/verifier.rev`](config/verifier.rev) names, which a pull request bumps when the verifier changes: its CSV gates, each term's grade count against the total in its registrar PDF (three PDFs print no readable total, so those terms must be within 1% of the University Total), a comparison of every grade row with course-data's CSVs, and live canaries against api-v2 and site-v2 booted in Docker, from the images production runs, serving the new database. Its audit of a sample of sections against the PDFs is off, which its report says, and a skipped check never counts as a pass.

The verifier's Markdown and JSON reports and the vet scorecard are attached to each release, and to the run as the `release-gate` artifact when a gate fails.

When a change a gate flags is right, such as a catalog that really dropped a designation, accept it for that course-data commit in [`config/accepted-data-changes.tsv`](config/accepted-data-changes.tsv): the commit, the gate's name as the scorecard shows it, and why, separated by tabs. Only gates that judge how much the data changed can be accepted, and accepting one accepts every problem it lists for that commit. The acceptance lapses once course-data moves on. Merging it to `main` starts a new release.

From a merge to the live site takes up to about an hour and a half: the build (about 10 minutes), the gates (about 5 to 10, mostly building the verifier on a cold cache), the promotion's check (about 5), then the API's next hourly look for a new release.

The sync workflow opens its pull requests with the madgrades-automator app's token, so their checks run as usual, with no approval. The vet job's auto-merge uses the Actions token, whose merges start no workflows on `main`, so the sync workflow waits for the merge and starts the release itself.

## License

[MIT](LICENSE) © The Madgrades contributors.

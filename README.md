# madgrades-course-db

Builds the Madgrades database from [madgrades-course-data](https://github.com/Madgrades/madgrades-course-data): stable course IDs, courses grouped across terms, and the tables the Madgrades API serves.

## How new data arrives

New course data reaches the Madgrades API with no one acting, and stops at a pull request whenever a check fails:

1. [madgrades-course-data](https://github.com/Madgrades/madgrades-course-data) merges new registrar reports on its own (its README describes how).
2. Every two hours, [`sync-course-data.yml`](.github/workflows/sync-course-data.yml) checks its `main`. When it has moved, the workflow bumps the `course-data` submodule, builds the database, gives new courses and instructors their codes, and opens a pull request from `sync/course-data`. A build that would break an ID the last release published fails here, and no pull request opens.
3. CI and [`vet-submodule-pr.yml`](.github/workflows/vet-submodule-pr.yml) run on it. The vet job checks that only the submodule changed and the code ledgers only gained rows, and compares the database's row counts with the last release. When everything passes, it enables auto-merge, and `main`'s branch rules make GitHub wait for every check.
4. After the merge, the sync workflow starts [`release.yml`](.github/workflows/release.yml), which builds the database again and publishes it as a release. A schedule also releases any `main` commit still without one.
5. The API checks for a new release every hour and swaps it in.

The pull requests are opened with the Actions token, which starts no workflows by itself, so the sync workflow dispatches each check and they report back to the pull request as commit statuses.

## License

[MIT](LICENSE) © The Madgrades contributors.

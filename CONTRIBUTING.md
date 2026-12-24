# Contributing

## Development

Building needs JDK 21, or the repo's [dev container](.devcontainer/devcontainer.json). The Maven Wrapper downloads the pinned Maven version:

```bash
./mvnw verify
```

This compiles with warnings as errors, checks formatting, and runs the tests with a 90% line coverage floor. To format the code:

```bash
./mvnw spotless:apply
```

Tests use JUnit and [Truth](https://truth.dev), one behavior per test, named in plain words.

The course data comes from [madgrades-course-data](https://github.com/Madgrades/madgrades-course-data), a git submodule pinned to a commit. The sync workflow opens a pull request when it changes (see the README). To build the database, fetch it and run the build script, which needs Docker and the [GitHub CLI](https://cli.github.com):

```bash
git submodule update --init --depth 1
./mvnw package -DskipTests
scripts/build-database.sh target/build
```

The script exports course-data's tables with its pinned extractor, builds `target/build/course-db.sqlite` and prints how its IDs compare with the legacy ones. It checks the build against the newest release, and fails if any ID the release published would stop working. Then add those IDs to the legacy IDs, and commit the change to `legacy_ids/offerings.csv`:

```bash
java -jar target/madgrades-course-db.jar retire --database target/build/course-data/*.sqlite --published target/build/published/course-db.sqlite
```

It also fails when a course or instructor has no short code yet, as after a course-data update adds new ones. Give them the next numbers, and commit the change to `codes/`:

```bash
java -jar target/madgrades-course-db.jar assign-codes --database target/build/course-data/*.sqlite
```

Run `retire` first when both fail: a course whose ID was replaced keeps its code through its legacy ID, so it needs no new one. `build` checks the published IDs first, and exits with 3 only when missing codes are its sole problem.

The sync workflow runs `assign-codes` itself before it opens its pull request. On another pull request from a branch of this repository, CI does it: when the only problem is missing codes, it runs `assign-codes`, commits the new rows to the branch and runs CI and the vet workflow again on that commit, whose results show on the pull request as commit statuses with the checks' own names. Its commit job checks that each ledger kept every row byte for byte and only gained rows numbered on from its last. A fork's pull request has to commit the rows itself.

`report` prints the ID comparison without writing a database. `search` queries a built database, for checking search results:

```bash
java -jar target/madgrades-course-db.jar search --database target/build/course-db.sqlite courses machine learning
```

`fixture` builds the small database the API's and the site's end-to-end tests use; see [fixture/README.md](fixture/README.md).

Each commit to main publishes the database as a release once it passes the release gates (README.md, "Release gates"). Pull requests build it too, and show the ID comparison in the job summary.

## Config

The hand-edited files are in `config/`, as textproto with the schema in [`config.proto`](src/main/proto/madgrades/coursedb/config.proto). Everything else in the repo is code or data the build writes.

- `short_codes.textproto` sets up how permanent numbers become short codes. It's set once: changing it would change published codes, which the build refuses.
- `splits.textproto` splits a reused course number into two courses: that subject and number's offerings from the given term on become a new course. Add one when a number's title changes to an unrelated course, with the reason, and run the report to see the effect. A rename of the same course isn't a split. The vet workflow opens an issue listing the titles each update changes, many of them renames; `python3 scripts/reused_numbers.py --db course-db.sqlite` lists every one in a database.
- `course_synonyms.textproto` groups words search treats as the same in course titles and subject names, such as "ii", "2", "two" and "second". `nicknames.textproto` does the same for instructors' first names.

## Catalog

`catalog/` holds dated catalog snapshots, the source of courses' full titles and subjects' display names. Its README says where each came from. Replace a snapshot with a newer download rather than editing it, and update the README's date and source.

## Pull requests

Keep each pull request to one change, ideally one commit, and describe what it changes and how you tested it.

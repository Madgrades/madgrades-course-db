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

To build the database, export course-data's database from a checkout of [madgrades-course-data](https://github.com/Madgrades/madgrades-course-data) with its pinned extractor, then build from it:

```bash
(cd ../madgrades-course-data && docker compose run --rm -u "$(id -u):$(id -g)" -v "$PWD/../madgrades-course-db/target/course-data:/out" extractor export -o /out tables)
./mvnw package -DskipTests
java -jar target/madgrades-course-db.jar build --database target/course-data/madgrades.sqlite -o target/madgrades.sqlite
```

`build` prints how the IDs compare with the legacy ones. `report` prints the same without writing a database.

## Corrections

`corrections/splits.csv` splits a reused course number into two courses: that subject and number's offerings from the given term on become a new course. Add a row by hand when a number's title changes to an unrelated course, with the reason, and run the report to see the effect. A rename of the same course isn't a split.

## Pull requests

Keep each pull request to one change, ideally one commit, and describe what it changes and how you tested it.

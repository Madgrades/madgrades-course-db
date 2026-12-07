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

To see how a build's IDs compare with the legacy ones, against a checkout of [madgrades-course-data](https://github.com/Madgrades/madgrades-course-data):

```bash
./mvnw package -DskipTests
java -jar target/madgrades-course-db.jar report --tables ../madgrades-course-data/tables
```

## Corrections

`corrections/splits.csv` splits a reused course number into two courses: that subject and number's offerings from the given term on become a new course. Add a row by hand when a number's title changes to an unrelated course, with the reason, and run the report to see the effect. A rename of the same course isn't a split.

## Pull requests

Keep each pull request to one change, ideally one commit, and describe what it changes and how you tested it.

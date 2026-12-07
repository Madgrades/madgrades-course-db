# Design

madgrades-course-db turns [madgrades-course-data](https://github.com/Madgrades/madgrades-course-data)'s tables into the database the Madgrades API serves. It owns everything specific to Madgrades: course IDs that never change, courses grouped across terms, and precomputed aggregates and search. Course-data stays a faithful, general dataset.

## Inputs and output

- **Input:** course-data's `tables/`, at a pinned commit.
- **Output:** `madgrades.sqlite`, built in CI and published as a release. The API opens it read-only, so a data update is a file swap rather than a reload.
- **State:** the ID registry in `ids/`, committed. It's the only state, and every change to it shows up in a pull request.

## Model

### Offerings

A course offering is a course in one term, under all of its cross-listed subjects. course-data's `offerings` already group each term's listings into cross-listed courses. Each group becomes one offering.

An offering's ID is the legacy formula: the name-based UUID (`UUID.nameUUIDFromBytes`) of the term code, course number and sorted subject codes, concatenated. It reproduces all 146,642 offering IDs in production today. 99.2% of production's offerings group the same way in course-data; the rest are mostly listings the new extractor finds that the old one missed.

### Courses

A course is its offerings across terms. Listings that share a subject and number in different terms belong to the same course, as before, with one change: a listing that reappears after 8 or more years without being offered starts a new course. UW–Madison only reuses a course number after 8 years without enrollment ([UW-1064](https://policy.wisc.edu/library/UW-1064)). This fixes reused numbers being merged, such as E C E 561, which was an accelerator physics course until 2008 and a machine learning course from 2022.

### IDs

Course pages are linked by course ID, so those IDs must never change. The legacy formula derives a course's ID from its first offering, so adding older terms or changing a grouping would change it. Instead, IDs are assigned once and kept in a registry:

- `ids/courses.csv` maps each course ID to its listings (subject, number, first and last term).
- It starts from production's current courses, so every existing link keeps working.
- Each build matches courses to the registry by their listings. A course that matches one entry keeps its ID. A new course gets an ID from the legacy formula and is appended. When one course matches several entries, it keeps the ID with the most offerings, and the others become aliases that the API redirects.

Instructors keep their employee ID as an integer, and subjects their code, as today.

### Tables

`madgrades.sqlite` has the API's tables: subjects, instructors, courses, course offerings and their subjects, sections with their schedules and rooms, teachings, grade distributions, and the aggregates the explore pages use. A full-text index, with the API's course synonyms and instructor nicknames, replaces Elasticsearch.

## Code

Kotlin with the same tooling as madgrades-extractor: Maven, ktfmt, Truth and a 90% coverage floor. Tests pin the legacy ID formulas against production's IDs, and golden tests cover the grouping rules.

## Plan

Each step is one pull request:

1. This design.
2. Build tooling, and the legacy ID formulas with tests.
3. The registry, seeded from production's courses.
4. Offerings, courses and ID assignment, with a report of how the result differs from production.
5. The remaining tables.
6. Aggregates and search.
7. CI that builds and publishes `madgrades.sqlite`.

Serving it is a separate change to the API.

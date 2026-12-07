# Design

madgrades-course-db turns [madgrades-course-data](https://github.com/Madgrades/madgrades-course-data)'s tables into the database the Madgrades API serves. It owns everything specific to Madgrades: stable IDs, courses grouped across terms, and precomputed aggregates and search. Course-data stays a faithful, general dataset.

## Inputs and output

- **Input:** course-data's `course-data.sqlite`, as madgrades-extractor's `export` writes it from course-data's tables. Course-data is a git submodule, pinned to a commit. Its tables are typed and indexed, so course-db doesn't redefine them.
- **Output:** `course-db.sqlite`, built in CI from each commit to main and published as a gzipped release asset. The API opens it read-only, so a data update is a file swap rather than a reload.
- **Config:** `config/`, hand-edited textproto: the cases the data can't decide, such as reused course numbers, and search's synonyms.
- **Legacy IDs:** `legacy_ids/`, every ID that was published and later replaced. Rows are only ever added.

The build is deterministic: the same course-data commit always produces the same database.

## Model

### Offerings

A course offering is a course in one term, under all of its cross-listed subjects. course-data's `offerings` already group each term's listings into cross-listed courses. Each group becomes one offering.

An offering's ID is the name-based UUID (`UUID.nameUUIDFromBytes`) of its term code, course number and sorted subject codes, concatenated. It's the formula behind every offering ID Madgrades has published, so an offering grouped the same way keeps its published ID.

### Courses

A course is its offerings across terms. Listings that share a subject and number in different terms belong to the same course.

UW–Madison sometimes gives a retired course number to an unrelated course, which merges the two. E C E 561, for example, was an accelerator physics course until 2008 and a machine learning course from 2022. Rather than guess with a rule, reused numbers are split by corrections:

- `config/splits.textproto` lists a subject code, a course number, a term and the reason. That listing's offerings from that term on are a different listing, so they and whatever they're cross-listed with start a new course.
- Splits are added by hand, like the extractor's [corrections](https://github.com/Madgrades/madgrades-extractor/blob/main/docs/corrections.md), with the course's title as the guide. A title change alone isn't enough, since courses are often renamed: LAW 821 went from Creditors & Debtors Rights to Bankruptcy Law. A split is clear when the titles before and after have nothing in common and the number isn't a topics, seminar or clerkship number.

A split replaces the IDs of the courses it affects, so it adds them to `legacy_ids/` like any other change.

### IDs

IDs are computed from the data, so there's no registry to keep in sync:

- An offering's ID is the formula above.
- A course's ID is the name-based UUID of [`Objects.hash`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/Objects.html#hash(java.lang.Object...)) of its number and its first offering's ID. Adding new terms never changes a course's first offering, so its ID stays the same. Only a change to how earlier terms are grouped, or adding older terms, gives a course a new ID.

Fixes to the data or the grouping, and adding earlier terms, replace IDs. Links to any ID that was ever published keep working through legacy IDs:

- `legacy_ids/offerings.csv` lists each replaced offering: its ID, its course's ID, term, number and subjects. It only grows.
- A build fails if an offering or course ID from the last published database is neither current nor a legacy ID. The `retire` command appends the offerings that keep them working to `legacy_ids/`, so every change that replaces IDs shows them in its pull request.
- Each build matches every legacy offering to the current offering in the same term with the same number that shares the most subjects, and each legacy course to the current course that most of its offerings matched. Matching against the current data, rather than chaining old to newer IDs, means a legacy ID never points to an ID that has itself been replaced.
- A `legacy_ids` table maps each legacy ID to its current course or offering ID. Several legacy IDs can map to one current ID.
- The API accepts a legacy ID wherever it accepts an ID, and lists a course's or offering's legacy IDs in a `legacy_ids` field. The site redirects legacy URLs to the current ones.

Instructors are identified by their employee ID, and subjects by their code.

### Tables

`course-db.sqlite` is course-data's database, unchanged, plus Madgrades' own tables and links:

- `courses` and `course_offerings`, with their IDs and titles. A course is titled by its latest offering with a title.
- A `course_offering_id` on course-data's `offerings` rows, which `sections`, `meetings` and `teachings` join through their term, subject, number and offer.
- A `course_offering_id` on `grades` rows. Grade reports have no offer number, so a grade row links through its subject and number, or, when that subject and number is in several offerings in its term, through its section's offer number. The few grade rows neither decides stay unlinked: 21 of 556,041.
- `legacy_ids`, mapping each replaced course and course offering ID to its current one.
- `course_grades`, `subject_grades` and `instructor_grades`, the totals the explore pages sort and filter: how many A to F grades were given, from how many grade rows, and their GPA. Redacted rows have no counts and don't count. An instructor is credited with a grade row when they teach any section of its listing with its section number, once however many such sections they teach, so a lecture and a lab with the same number count once.
- `course_search`, `subject_search` and `instructor_search`, the FTS5 search tables.

### Search

Courses, subjects and instructors are searched with SQLite's [FTS5](https://www.sqlite.org/fts5.html), in the same file. At about 14,000 courses the index is about 9 MB.

- Words match the start of indexed words, with whole words ranking higher, and results rank by BM25. A course's number counts most, then its subjects, then its titles. Matching inside words would take the trigram tokenizer, which can't match words under 3 letters like "cs".
- A course is also indexed by its subjects' abbreviations without spaces ("compsci", "ece") and their initials ("cs"), and by each word of its titles once, so a course renamed several times doesn't rank higher.
- Among similar matches, courses and instructors with more graded students rank higher, so "spanish" lists the Spanish courses most students take first.
- Synonyms and nicknames from `config/` go into the indexed text, in a lower-weighted column, so queries need no expansion.
- When a query finds fewer than 5 results, it's retried with each word also matching the indexed words one typo away, from the index's vocabulary.

Courses match any of a query's words, subjects and instructors all of them. The `search` command runs these queries, for the API to copy.

## Code

Kotlin with the same tooling as madgrades-extractor: Maven, ktfmt, Truth and a 90% coverage floor. Tests pin the ID formulas against published IDs, and golden tests cover the grouping rules and legacy matching.

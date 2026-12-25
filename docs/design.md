# Design

madgrades-course-db turns [madgrades-course-data](https://github.com/Madgrades/madgrades-course-data)'s tables into the database the Madgrades API serves. It owns everything specific to Madgrades: stable IDs, courses grouped across terms, and precomputed aggregates and search. Course-data stays a faithful, general dataset.

## Inputs and output

- **Input:** course-data's `course-data.sqlite`, as madgrades-extractor's `export` writes it from course-data's tables. Course-data is a git submodule, pinned to a commit. Its tables are typed and indexed, so course-db doesn't redefine them.
- **Output:** `course-db.sqlite`, built in CI from each commit to main and published as a gzipped release asset. The API opens it read-only, so a data update is a file swap rather than a reload.
- **Config:** `config/`, hand-edited textproto: the cases the data can't decide, such as reused course numbers, and search's synonyms.
- **Legacy IDs:** `legacy_ids/`, every ID that was published and later replaced. Rows are only ever added.
- **Codes:** `codes/`, the permanent number and short code of every course and instructor. Rows are only ever added.
- **Catalog:** `catalog/`, dated snapshots of UW–Madison's catalog with full course titles and proper-case subject names, which the grade reports lack. Its README says where each came from.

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

### Short codes

Each course and instructor also has a short code, like `wuhu`, for its URL on madgrades.com (`/courses/wuhu/introduction-to-psychology`). A code lasts: once given, it leads to the same course or instructor for good.

- **Numbers.** Each course and instructor is given a permanent integer, once, in `codes/courses.csv` and `codes/instructors.csv`: its number, its ID when it was given, and its code. The ledgers are only appended to, so a number is never changed or reused. Courses and instructors are numbered separately, from 1.
- **Codes.** A number's code is its [Sqids](https://sqids.org) encoding with the alphabet, minimum length and blocklist in `config/short_codes.textproto`: lowercase letters only, at least 4 of them, and no word from Sqids' blocklist or ours. Sqids is reversible, so two numbers never share a code, and every Sqids library encodes the same way. Lowercase letters keep a code from looking like an instructor's number, a UUID or a listing like `psych-202`, which the site resolves separately. The first 15,624 numbers have 4 letters and the next 375,000 or so 5: all 14,319 courses had 4 when codes were introduced, and instructors 4 up to number 15,624 and 5 after.
- **Committed, not computed per build.** Numbering in a build would give a new course whatever number its place in that build's order got, which a course added earlier in a later build would take. A committed ledger is what makes numbers permanent, and the build stays deterministic: the same commit builds the same codes.
- **New courses and instructors.** A build fails when a current course or instructor has no code. The `assign-codes` command appends the next numbers, courses by first term and instructors by ID, so each change that adds them shows its new codes in its pull request, as `retire` shows replaced IDs. CI runs it on this repository's own pull requests and commits the rows, so a course-data update needs no hand step; it numbers from the branch's ledger, so two branches that both add codes conflict on merge instead of giving a number twice.
- **Replaced IDs.** A course whose ID is replaced keeps its code: the code's ledger row keeps the old ID, which leads to the current course through the legacy IDs. A course without a row of its own takes the lowest-numbered code of the legacy IDs that lead to it, so it needs no new number. When two courses' IDs are merged into one, the survivor keeps its own code and the other's code leads to it.
- **Checked.** The build fails if a code isn't its number's encoding (as a change to the config or the library would cause), the numbers skip or repeat, a ledger row's ID is neither current nor a legacy ID, or a code the last release published is missing or has a different number or ID.
- **Computed here, not in the API.** The codes are stored in the database rather than encoded by the API or the site. The ledger pins them whatever any Sqids library later does, and the API and the site need no Sqids of their own: a code is a key, looked up in an index.

Instructors' IDs are never replaced, so their codes always lead to themselves.

### Tables

`course-db.sqlite` is course-data's database, unchanged, plus Madgrades' own tables and links:

- `courses` and `course_offerings`, with their IDs and titles. A course is titled by its latest offering with a title, and has a `full_title` from the catalog when one matches, as [below](#titles-and-subject-names).
- A `display_name` on course-data's `subjects` rows, the subject's proper-case name.
- A `course_offering_id` on course-data's `offerings` rows, which `sections`, `meetings` and `teachings` join through their term, subject, number and offer.
- A `course_offering_id` on `grades` rows. Grade reports have no offer number, so a grade row links through its subject and number, or, when that subject and number is in several offerings in its term, through its section's offer number. The few grade rows neither decides stay unlinked: 21 of 556,041.
- `legacy_ids`, mapping each replaced course and course offering ID to its current one.
- `course_codes` and `instructor_codes`, [every code](#short-codes) with its number and the ID it was given to, and for courses the current course it leads to. A `code` on `courses` and on course-data's `instructors` rows is each one's own code, which its URL uses; a code in `course_codes` that isn't its course's own is a retired one, which the site redirects.
- `course_listings`, the listings of each course's latest term, for its page's heading: the main one first, the one most students took that term (then most in every term, then by abbreviation), then the rest in that order.
- `course_grades`, `subject_grades` and `instructor_grades`, the totals the explore pages sort and filter: how many A to F grades were given, from how many sections' grade reports, and their GPA. A cross-listed section has a grade row per listing, each with that listing's students, and counts as one report, so a course's average class size is its sections' size as madgrades.com v1 showed it. Every course, subject and instructor has a row, with 0, 0 and no GPA when it has no grades, and each table has a covering index for each way the API sorts it (`graded`, `gpa` and the exact average per grade report, each ascending and descending, then by key), so the API pages any sort by scanning an index, however deep the page, and counts a list from one table. `subjects` and `instructors` get unique indexes on their keys, so a query that joins them to their totals without reading them skips the join. Redacted rows have no counts and don't count. An instructor is credited with a grade row when they teach any section of its listing with its section number, once however many such sections they teach, so a lecture and a lab with the same number count once.
- The course, instructor and subject pages' materialized views, `mv_course`, `mv_course_terms`, `mv_course_instructors`, `mv_course_instructor_terms`, `mv_instructor`, `mv_instructor_terms`, `mv_instructor_courses`, `mv_subject`, `mv_subject_terms` and `mv_subject_courses`, with `mv_schema`, [below](#materialized-views).
- `course_search`, `course_description_search`, `subject_search` and `instructor_search`, the FTS5 search tables.
- Indexes for the API's lookups that course-data's don't serve: `offerings` by `course_offering_id` with `subject_code`, so an offering's subjects are read from the index; `offerings` by listing, newest term first, which resolves a link like `/courses/psych-202` to the course last listed that way; `instructors` by code; `course_offerings` by term; `legacy_ids` by current ID; and `teachings` by listing and section number, which a grade row joins to credit its instructors, rather than every teaching of its listing.

### Materialized views

Each page view that needs a fast lookup gets its own denormalized read model: a table holding only what that view shows, shaped as it shows it, keyed by the view's lookup, so the API serves the view with one indexed read, well within a page's budget. The normalized tables above stay the source of truth, and these are derived from them.

SQLite has no native materialized views, so each is a table whose name starts with `mv_`, built by `MaterializedViews` in the same build step, transaction and file as the canonical tables. They can't fall out of sync with them, by construction:

- **Same build, same file.** There's no separate job, no incremental update, and no path that writes canonical data without rebuilding them. A release is immutable: a new file each time, which the API opens with `immutable=1`.
- **Derived from the canonical tables only, by SQL in the build** (`INSERT ... SELECT` from `grades`, `course_offerings`, `teachings` and `instructors`), never computed from course-data's raw rows in a second code path that could disagree.
- **Checked at build time.** After writing them, the build fails unless every view agrees with the canonical tables, over every course. Each view is compared both ways with a recomputation, so a missing row fails like a wrong one: each term's counts from its grade rows, the set of terms against `course_offerings`, each course's counts from its terms, each instructor's terms from `teachings` and their counts from the grade rows they're credited with, their totals and first and last terms from those, and the names against `instructors`. Each is also checked against what `Aggregates` computes on its own: each course's terms' A to F total, grade reports and GPA against `course_grades`, and each instructor's courses' A to F total and grade reports, with the few grade rows without a course offering, against `instructor_grades`. And bounds hold between them: an instructor's counts in a term are at most the course's, and where every graded row of a course's term is credited to an instructor, their A to F grades add up to at least the term's. Unit tests cover the views on fixtures, including that a changed row and a missing row each fail the check.
- **Checked by the API.** `mv_schema` holds the views' schema version, `MaterializedViews.SCHEMA_VERSION`, which changes with any change to their columns or meaning. Once its page methods land (Madgrades/api.madgrades.com#191), the API will refuse to open a release that lacks the views or has an older version, as it does for any table it reads.

Counts are the grade report's full distribution, as `grades` has it: how many students got each grade, A to F and S, U, CR, N, P, I, NW, NR and other (`{grade}_count`), and `grade_reports`, how many sections' grade reports had counts (redacted rows have none; a cross-listed section's rows are one report, as in the totals), so a page can tell a course without grade reports from one whose reports have no A to F grades. An instructor is credited with a grade row as the totals credit it. A term's counts are of every offering of the course in it. Every table is `WITHOUT ROWID` and keyed by the selection it serves:

| Table | Key | Holds |
| --- | --- | --- |
| `mv_course` | course | the course's counts; every course has a row |
| `mv_course_terms` | course, term | every term the course was offered in, with its counts, all 0 without grades: the page's term list and GPA over time |
| `mv_course_instructors` | course, instructor | each instructor credited with a grade row of the course, with their name, counts and first and last terms: the instructor list |
| `mv_course_instructor_terms` | course, instructor, term | an instructor's counts each term |
| `mv_instructor` | instructor | the instructor's counts and the first and last terms they taught (NULL when none); every instructor has a row |
| `mv_instructor_terms` | instructor, term | every term the instructor taught a section in, with their counts that term (all 0 without grade reports), as `mv_course_terms` lists every term a course was offered in: the instructor page's GPA over time |
| `mv_instructor_courses` | instructor, course | each course they taught a section of or are credited with a grade row of, with their counts and the first and last terms they taught it: the instructor page's course list. Where they're credited, its counts and terms are `mv_course_instructors`' keyed the other way round; elsewhere its counts are 0 |
| `mv_subject` | subject | the subject's counts from the grade rows listed under it, and their first and last terms (NULL without any); every subject has a row |
| `mv_subject_terms` | subject, term | its counts each term it has grade rows in: the subject page's GPA over time |
| `mv_subject_courses` | subject, course | each course with an offering listed under the subject, with the course's own A to F total, grade reports and GPA, as the explore pages list a subject's courses; an index per sort the subject page uses (graded, GPA and average per grade report, each ascending and descending, then by course), so a page of a subject's courses is one key range |

On the 2026-12-08 release they hold 14,319, 236,986, 87,028 and 344,925 rows, add about 50 MB (424 to 474 MB, both vacuumed), and take about 5 s to write and 14 s to check. The course page reads them in under a millisecond: 0.1 ms for PSYCH 202 and 0.6 ms for 990 Research, whose 763 instructors are the largest list.

The instructor views hold 32,048, 233,159 and 121,525 rows and add about 20 MB (473.6 to 493.2 MB, both vacuumed, measured without and with them). All the views together take about 11 s to write and 13 s to check. They list every term and course an instructor taught a section in, from `teachings`, with 0 counts where they have no grade reports: 106,958 of the terms have none. The 21 grade rows without a course offering (19 with counts) count toward their instructors' `mv_instructor` and `mv_instructor_terms`, as they do in `instructor_grades`, but toward no course. The check compares the instructor views with their recomputation from `teachings` and the grade rows both ways, with `instructor_grades`, and `mv_instructor_courses` with `mv_course_instructors` and the courses each instructor taught.

The subject views hold 212, 10,517 and 16,973 rows (at most 419 courses for a subject) and add about 7 MB more. Counting grade reports by section, the totals and all the views together take about 24 s to write and 21 s to check. The check compares the subject views with their recomputation both ways, `mv_subject` with `subject_grades`, and each subject course's totals with `mv_course`.

### Titles and subject names

The grade reports shorten course titles to fit a column ("Calc--Functns of Variables") and print subject names in capitals ("MATHEMATICS"). The catalog snapshots have the full forms. Where no full form matches, the column is NULL and the API shows the report's own: guessing at abbreviations ("Functns") or title-casing acronyms gets them wrong.

`courses.full_title` comes from two snapshots: the Guide's course index of December 2026, which has every current course's title in capitals, and the AEFIS export of April 2018, which has one proper-case title per subject code and number. A course's candidates are each snapshot's titles for its listings, and each fits the course's current report title in one of three ways, best first:

1. Spelled out: the same words, with "&" as "and" and numbers as digits ("II", "2nd" and "Second" are 2, "19th" and "Nineteenth" 19).
2. Abbreviated: each word of the report title, in order, is a word of the candidate with the same first letter and its letters in order, or the same number, and the candidate may have words the title drops. An apostrophe inside a word doesn't split it ("Finc'l" is "Financial"), words the report runs together can count apart ("BusAnalytics"), and a plural shortens a singular ("Ntwrks" for "Network").
3. Resembled: at least 60% of the title's words share their start with one of the candidate's words, for report titles that shorten past that ("Neural Base Comm") or reorder words. Only for a course that had its current title around the snapshot (fall 2016 to fall 2018 for AEFIS, fall 2023 to spring 2027 for the Guide), which keeps out a title from before a rename (CHEM 343 was Introductory Organic Chemistry and is now Organic Chemistry I) and from another course that reused the number.

The best fit wins, the Guide's when both snapshots fit as well, since it has the current name. When a cross-listed course's listings give several candidates that fit equally, there's no full title. A course the reports never titled takes its listings' one title if it was offered around the snapshot.

The Guide prints titles in capitals, so they're put in title case: each word capitalized, small words ("and", "of", "the") lowercase between spaces, and a word kept as written where the course's own titles, else most UW titles (AEFIS and the reports, leaving out titles in capitals), write it with other capitals ("HIV", "SEED", "iPhones"). A word no title or AEFIS description has makes the Guide title unusable, rather than a guess at whether it's an acronym; the AEFIS title, if one fits, is used instead. A course dropped before 2018 is in neither snapshot and keeps its report title.

`subjects.display_name` is the Guide's name for the subject's abbreviation, else the old extractor's name for its code, else a name in either that is the report's name in other capitals (ENGLISH is ENGL in the Guide).

The build's report counts the courses and subjects that have them.

### Catalog entries and reused numbers

Each Guide catalog entry is matched to the course last taught under its number by the edition's year. Sometimes that course is not the entry's: COMP SCI 550 was Computers and Society until 2002, and the Guide now lists a new COMP SCI 550, Algorithmic Game Theory & Learning, that has never been taught. An entry is left unmatched when the titles differ, the course's neither abbreviating the entry's nor sharing 75% of its words, nor the entry's only dropping some of its words ("Physical Agents" for "Physical Agents in Rehab"), and one of these holds:

- The course isn't taught in the edition's year, and the Guide prints no last taught term, or a later one than any the course has. For a course renamed while it's taught, the Guide's last term is the course's own. A later term this data has no courses for, such as the summers of 2021 to 2025, says less, so then 60% of the words are enough.
- The course's title was last used before a break of 3 years or more, and it is scheduled again with no title yet: STAT 441, Introduction to Biostatistics until 2011, is Advanced Sports Analytics in Fall 2026. The page still shows the old course's title and grades.

This leaves out 76 entries of the 2026-27 spring edition. About 14 of them may be the same course renamed, which gets its entry back once it has grades again. `catalog-unmatched.csv` names the old course beside each entry left out.

### Search

Courses, subjects and instructors are searched with SQLite's [FTS5](https://www.sqlite.org/fts5.html), in the same file. At about 14,000 courses the index is about 9 MB.

- Words match the start of indexed words, with whole words ranking higher, and results rank by BM25. A course's number counts most, then its subjects, then its titles. Matching inside words would take the trigram tokenizer, which can't match words under 3 letters like "cs".
- A course is also indexed by its subjects' abbreviations without spaces ("compsci", "ece") and their initials ("cs"), and by each word of its titles once, so a course renamed several times doesn't rank higher. Its titles are its report titles and its full title, and its subjects' names their names and display names, so either's words find it.
- Among similar matches, courses and instructors with more graded students rank higher, so "spanish" lists the Spanish courses most students take first.
- Synonyms and nicknames from `config/` go into the indexed text, in a lower-weighted column, so queries need no expansion.
- `course_description_search` indexes each course's current Guide description, numbered as its `course_search` row, in a table of its own so a search can rank description matches below matches of a course's number, subjects and titles. It adds about 4.6 MB. The API searches it; the `search` command doesn't.
- When a query finds fewer than 5 results, it's retried with each word also matching the indexed words one typo away, from the index's vocabulary.

Courses match any of a query's words, subjects and instructors all of them. The `search` command runs these queries, for the API to copy.

## End-to-end fixture

The API's and the site's end-to-end tests need a database the API accepts that is small enough to commit. The `fixture` command makes one from `fixture/courses.txt`: course-data's database cut down to those courses, whole, then built by the same `Build.run` as a release. Building it, rather than deleting rows from a release, keeps every derived table (totals, materialized views, search) consistent with its rows and its schema the release's by construction; pull requests check the schema anyway. The build's checks against the full code ledgers run in subset mode, which leaves out the rows of courses and instructors the subset doesn't have rather than failing, so the fixture's codes are the release's. `fixture/README.md` covers its use.

## Code

Kotlin with the same tooling as madgrades-extractor: Maven, ktfmt, Truth and a 90% coverage floor. Tests pin the ID formulas against published IDs, and golden tests cover the grouping rules and legacy matching.

# End-to-end test fixture

`courses.txt` lists the courses of a small `course-db.sqlite` for the API's and the site's end-to-end tests. The `fixture` command cuts course-data's database down to those courses, each whole (every term and cross-listing, with its sections, meetings, teachings, grade rows and instructors, and every subject), then builds it exactly as a release is built. So the fixture has every table, column, index, materialized view and `mv_schema` version a release has, the API opens it as one, and its courses keep their release IDs, legacy IDs and short codes. Only codes, legacy IDs and search results that need courses outside the list differ.

Build it from the same export a release build uses (CONTRIBUTING.md):

```bash
java -jar target/madgrades-course-db.jar fixture --database target/build/course-data/*.sqlite -o target/build/course-db-fixture.sqlite
```

The same commit and course-data always build the same file, byte for byte. Each release also carries it as `course-db-fixture.sqlite.gz`, built from that release's commit.

Pull requests build it and check that its schema is the full database's, so a change to the schema shows up in the fixture without anyone keeping it in step.

## Who uses it

The site (Madgrades/madgrades.com, `v2/e2e/fixture/`) commits a copy with its SHA-256 and runs its Playwright suite against api-v2 serving it, in CI. Its specs name these courses, so when a course leaves the list or its data changes, update the specs in the same change as the copy.

To refresh the copy after a schema change (a new `mv_schema` version, or a table or column the API starts to read): download the release's `course-db-fixture.sqlite.gz`, or build it as above and `gzip -9n` it, then follow the site's docs/TESTING.md.

## Adding a course

Add its listing to `courses.txt` with a comment saying which test needs it. Keep the list small: the site commits the file, gzipped about 1 MB.

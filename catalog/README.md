# Catalog snapshots

The grade reports abbreviate course titles to fit a column ("Calculus&Analytic Geometry 2") and print subject names in capitals ("MATHEMATICS"). These snapshots of UW–Madison's catalog have the full, proper-case names. They are inputs to the build, committed as they were downloaded so the build stays deterministic. Nothing in this folder is edited by hand.

- `aefis_courses.csv`: course names from an AEFIS catalog export of about April 2018, as the old Madgrades extractor used them for every title madgrades.com has shown. Copied unchanged from [madgrades-extractor-legacy](https://github.com/Madgrades/madgrades-extractor-legacy)'s `src/main/resources/aefis_courses.csv` at commit `e485b790d7f4cfabb54ae959fc35d58efdcc38ca`, where it was added on 2018-04-05. `Dept Code` is the subject's code, which the build matches on, since some abbreviations changed since 2018 (`ISyE` is now `I SY E`).
- `subject_areas.csv`: subject names by code, about 2018, as the old extractor used them. Copied unchanged from the same commit's `src/main/resources/subject_areas.csv`, where it was added on 2023-11-27.
- `guide_courses.csv`: every course in the [Guide's course index](https://guide.wisc.edu/courses/), downloaded on 2026-12-08: each course block's code (`COMP SCI/L I S 102`, the cross-listed subjects' abbreviations and the number) and title, in the capitals the Guide prints, from every subject's page, with HTML entities and zero-width spaces removed. A cross-listed course appears once per subject page; the rows are deduplicated and sorted.
- `guide_subjects.csv`: every subject's abbreviation and name in the [Guide's course index](https://guide.wisc.edu/courses/), downloaded on 2026-12-08. Each link's text, `Name (ABBREVIATION)`, split in two, with HTML entities and zero-width spaces removed.

How the build uses them is in [the design doc](../docs/design.md#titles-and-subject-names).

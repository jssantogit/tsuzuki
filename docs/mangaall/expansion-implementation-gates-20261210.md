# Cumulative expansion implementation gates

User direction 2026-12-10: complete adapters and observability as a single block; targeted regression code alongside changes; run CI only after the complete block. Intermediate commits use skip-ci, no APK or publication. Existing runs may finish; no new manual dispatch.

## Corrected scope (explicit user decision)
Eight sources total: existing MangaDex, MangaDot, MangaFire; consolidate ComicK and MangaBall; experimental integration of Atsumaru, Kagane and OniSaga (HTTP 403 in runner). Comix, Comikey, ManhwaWeb, Manga Livre, WEBTOON and MangaToon are outside this implementation block; public/live audit is not authorization to implement them. Four language facets, complete observability and one cumulative CI/smoke remain required. Experimental integrations require authorized interfaces and no access-control bypass.

## Current observed gaps
- Host collector MAX_COVERAGE_CONTENDERS=3, hard-coded three-family fairness, finite 20-second collection budget. Replace together with capability-aware scheduling and explicit terminal/partial/deferred evidence. Do not simply multiply the timeout or weaken identity rules.
- Detailed lookup sample previously recognized only three source prefixes and at most 20 rows. Aggregate all returned candidates by declared source and language independently of samples; distinguish exact-match counts from author verification, mapping and actual Reader options.
- Reader identity and UI label gates still recognize original sources only. Extend only with validated contracts and explicit allowed origin/capability policy. Unknown or blocked sources must stay distinguishable from zero results.
- Five-source research PR #122 is offline, not production activation. Keep current signed package intact. Official or authorized interfaces only, no access-control bypass. Metadata-only catalog providers must not appear as readable options without a validated delivery contract.
- Retain source/facet counts for search, pagination, cursor resume, rejection, persistence, projection, image transfer and render; preserve capture integrity and crash/ANR evidence. Validate on one cumulative Android smoke.

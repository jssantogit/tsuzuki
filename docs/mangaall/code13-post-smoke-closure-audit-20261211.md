# MangaALL code13 — post-smoke closure audit

Date: 2026-12-11. Host baseline: `1128cf8`; audited host candidate: `945a7aa9`. Official provider index: sequence 38, MangaALL 0.7.0/code13, provider repository main `50bc6b88`. Provider unchanged. This is an engineering acceptance checklist, not a physical smoke result.

## Evidence baseline

The two previous device captures recorded 261,835 structured records (55,499 runtime and 206,336 catalog), 66 unreported catalog drops in the second capture, 54 chapter refresh completions (39 partial, 15 cancelled), 39 final chapter publications (23 empty), and 14 Reader selector publications with 83 visible options, including three single-option selectors. The counts are event aggregates, not unique works, sources or releases. No fatal stack was recovered for the reported Omniscient Reader exit. Baseline evidence is summarized in the project's Current State; this document does not contain the original logs.

## Acceptance matrix

| Previous symptom | Candidate changes and regression evidence | Required next device observation |
| --- | --- | --- |
| The Boxer changes from English to Cyrillic; Hikka title variations | Shared display-name policy and published aliases (`0ad968b5`, `147c6192`); metadata/name tests | Same canonical identity retains compatible presentation name in search and details. Preserve attested aliases; language/script alone cannot prove identity. |
| The Pale Horse, To LOVE-Ru, Oshi no Ko duplication | Conservative presentation grouping, compact name indexing and edition guards (`7ea34274`, `39a70253`, `bd8c070e`, `43aa99b0`, `f85a096a`) | Replay each observed pair. The Pale Horse and Oshi no Ko conflict flags may legitimately prevent grouping; inspect provenance rather than merge blindly. |
| Akame ga Kill! vs 1.5; Makeine novel vs manga | Edition separation guards, format and identity constraints | Distinct editions remain separate; no borrowed metadata or ratings. |
| Different rating counts in search and details | Exact-owner verification, shared bounded caches, two-way handoff, revocation handling (`655e53dd`, `0a9bc1e8`, `0ee9be5f`, `929db956`, `fdf5da57`, `53e98deb`, `305f97bf`) | Compare source/value/votes and aggregate for same canonical identity and enabled configuration after enrichment; distinguish provisional loading from divergence. |
| Omniscient Reader, zero chapters and reported exit | Creator aliases and conservative authority checks, progressive collection and local UI workload changes; heartbeat instrumentation | Inspect actual identity/edition decision, requests, page counts, reconcile writes, exit evidence. No confirmed crash fix. Provisional evidence is not editorial confirmation. |
| Single option: SSS-Class Revival Hunter, The Broken Ring, Shinmai Maou no Testament | Progressive per-facet publication, partial evidence retention, live selector re-evaluation, admission and mapping diagnostics, rejection and publication counts (`a9f5c491`, `6ec5adb3`, `88551eac`, `4be05306`, `31eb827b`, `ecb949a8`, `62178974`, `a7201192`) | On same canonical chapter inspect each enabled source/language from discovery through publication. One option is not failure by itself; unknown, not queried, failed, absent and unmapped must remain distinct. |
| Several indistinguishable Atsumaru releases | Group by source/language, exact readerSourceKey dedup and selection (`e9a257ee`, `26582708`, `4be05306`) | Distinct source releases remain selectable; count UI groups separately from release options. No assumption that distinct HIDs prove distinct translations. |
| Slow refresh and stalls | Reduced local repeated work, indexed mapped chapter queries, independent reconciliation/publication gates, frame and heartbeat monitor (`43d6bb58`, `c960c4fd`, `aba100f0`, `787a510a`, `bed81822`, `8f46c6a7`) | Compare durations, queues, cancellation, heartbeat and visible publication. Do not claim latency improvement until measured. |
| Missing/partial Logs | Separate lanes, independent sink failure accounting, admission receipts, writer sync counts and temporal loss markers (`af56f232`, `8e364d42`, `2ffe611b`, `bfff9429`, `ef28486f`, `1bc1c37e`) | Report each lane's retained range, flush, drop markers, writer activity and capture boundaries. Lifetime writer counters are not exact capture counts. |

## Source coverage: do not equate HTTP transport with a usable chapter

The previous smoke observed candidate and chapter activity for MangaDex, MangaDot, MangaFire and Atsumaru. MangaBall had policy-blocked redirects (301 observed); OniSaga had HTTP 403; Webcomics had zero published candidates; ComicK, Kagane and Comikey had no native activity recorded. These are observations from the old capture, not present availability claims. Host changes add safe source attribution and typed redirect/policy errors. No provider publication or access-policy relaxation occurred. Sources that did not enter the published runtime must be reported as not exercised, not as empty.

## Closure gate

The host corrective work and CI evidence are distinct from device acceptance. The candidate adds a fix for skipped complete inventory generations (`fa4e6bdd`, regression `945a7aa9`): a rejected snapshot does not count toward completed publication or advance its cursor, with or without detailed capture. CI #48894763732 was pending when this document was drafted; previous data/format gate #48893060097 was green.

Before the next device smoke, complete the authorized transport/remaining diagnostic audit and implement the approved on-device test runner using production paths, automatic detailed capture and existing export infrastructure. The runner must preserve manual captures, respect configured permissions, produce a recoverable partial report on interruption, and distinguish data validation from actual rendering. Do not label any of the device symptoms resolved merely because unit tests pass. No merge, provider publication or release approval is implied.

# MangaALL — reconciliation of eight historical pending cases

2026-12-01. Offline reconciliation of pinned historical receipts and public-metadata wire artifacts. No provider requests, Reader page requests, edition binding or canonical promotion were performed by this audit.

**Baseline: 99/112 (88.4%).** The eight cases are the REVIEW_PRIOR_FAILURE_RECEIPTS subset. Four independent editorial-review cases and one alternate-source case remain outside this report.

## Confirmed cross-case findings

- The eight cases do not share one failure mode. Several have verified work identities but no numbered English chapter 1; Spirit Fingers has two unnumbered English rows but no chapter 1; Feng Shen Ji has a historical MangaDot resource-limit failure; MangaDot returned HTTP 403 once, after which later requests were skipped.
- Yahari's later alias evidence contains two observations of one HID, not two editions. Only one observation has author metadata; missing metadata is not contradictory authorship.
- Air Gear's MangaDex release IDs remained stable across captures. Nine additional fields were recovered: raw numbers 1–3, scanlation group and publication timestamps.
- Air Gear's latest Host diagnostic isolates the MangaDot error to START/TRANSPORT/HOST_SERVICE. It does not yet expose the HTTP failure family or status code.
- restartObserved=true in historical receipts is not a persistence pass: restore says NO_COLLECTED_RECEIPT, and Reader says PERSISTENCE_NOT_VERIFIED.

## Per-case disposition

| Case | Evidence | Next interpretation |
|---|---|---|
| Yahari Ore | Two observations, one MangaDex HID; terminal empty English inventory | Preserve one identity; no chapter 1. |
| The Gamer | MangaDex work detail verified; exact English filter empty | Coverage gap in the tested facet, not global absence. |
| Air Gear | Two HIDs; MangaDex chapters 1–3; MangaDot Host transport failure | Preserve MangaDex evidence; correlate Host request with HTTP diagnostics. |
| Spirit Fingers | Two unnumbered MangaDex English rows; MangaDot HTTP 403 | Do not treat unnumbered rows as chapter 1; stop MangaDot after refusal. |
| Feng Shen Ji | No later candidates; historical MangaDot resource limit | Discovery incomplete; do not claim catalog absence. |
| Orange Marmalade | MangaDex English filter empty; MangaDot skipped after refusal; catalog search request failed | No basis to change matching; other facets remain untested. |
| Unholy Blood | MangaDex identifies White Blood as an alias; English filter empty; MangaDot skipped | Identity evidence exists; English coverage unresolved. |
| Something About Us | MangaDex work detail present; English filter empty | Coverage gap in tested facet; global absence unproven. |

## Next work

1. Correlate Air Gear's snapshot operation ID with Host HTTP diagnostics to distinguish HTTP status, network/policy, DNS/TLS/timeout and broker failures.
2. Preserve unnumbered chapter observations for diagnosis without treating them as numbered chapter 1.
3. Keep empty English filters separate from global catalog absence; test other facets only when the source manifest and provider support them.
4. Do not retry MangaDot after the observed 403 without a new, explicitly authorized access basis.
5. Keep all 13 pending cases fail-closed; this audit authorizes no promotion.

## Provenance

- Eight historical source captures: [#46475588278](https://github.com/jssantogit/tsuzuki/actions/runs/46475588278).
- Eight historical failure receipts: [#46468879715](https://github.com/jssantogit/tsuzuki/actions/runs/46468879715).
- Public-metadata wire observations: [#46480266838](https://github.com/jssantogit/tsuzuki/actions/runs/46480266838).
- Later alias diagnosis: [#46627218606](https://github.com/jssantogit/tsuzuki/actions/runs/46627218606).
- Air Gear repeat comparison: [#46633717817](https://github.com/jssantogit/tsuzuki/actions/runs/46633717817).
- Latest Air Gear Host diagnostic: [#46648855594](https://github.com/jssantogit/tsuzuki/actions/runs/46648855594).

New canonical promotions: 0. Provider requests during the offline audit: 0.

# MangaALL bibliography collision investigation — 2026-12-12

## Scope

This note records the four same-format bibliography collisions observed in the 40-work code13 smoke archive. The rule remains fail-closed: **do not choose or merge an edition from title equality alone**.

The archive was inspected directly from `tsuzuki2(1).zip` (`smoke-report.json`, `catalog.jsonl`, and `runtime.jsonl`). It predates the current smoke-report evidence contract and does not contain the exact primary provider IDs or creator names needed to adjudicate these cases.

## Evidence in the code13 archive

| Query | Reader-eligible candidates in the report | What the archive actually establishes |
|---|---|---|
| The Fable | 2 × MAL / MANGA | Both exact-title candidates are conflict-free. Each has one creator and one artist; published-identity counts are 2 and 1. Names and IDs are absent. |
| My Wife Is a Demon Queen | Kitsu / MANHUA; MangaUpdates / MANHUA | Both exact-title candidates are conflict-free. Each has one published identity, but neither reports creators or artists. |
| Please Take My Brother Away | MangaUpdates / MANHUA; MAL / MANHUA; plus Kitsu / NOVEL | The Kitsu novel is identity-conflicted and is not a reader-format candidate. The two manhua candidates remain ambiguous. MAL reports one creator, one artist and two published identities; MangaUpdates reports no creator/artist evidence. The MAL display title is `Kuai Ba Wo Ge Dai Zou`. |
| A Man and His Cat | MAL / MANGA; Kitsu / MANGA | Both exact-title candidates are conflict-free. MAL reports one creator, one artist and two published identities; Kitsu reports no creator/artist evidence. Both display as `Ojisama to Neko`. |

The report's `catalogItemRef` values are pseudonymous references, not provider IDs. `publishedIdentityCount` is only a count. The `catalog_rating_values` field in catalog telemetry records rating evidence; its numeric values must not be interpreted as provider IDs. Consequently, the old archive cannot establish which source record is the intended edition, nor can it safely prove a cross-provider identity.

## Code changes for the next smoke

The Host branch now emits smoke-report schema **v3** for new runs while retaining schema-v2 decoding for existing journals.

Each bibliography candidate now records:

- exact primary `providerItemId`, separately from cross-provider `publishedIdentities`;
- source title and bounded source title-map entries, alongside the display title and match basis;
- creator/artist names, format, dates, chapters/volumes, country/status, publishers, magazines, demographics, genres and tags;
- a bounded metadata-detail result for unresolved same-format candidate sets.

For an ambiguous set, the probe requests details only from the matching metadata provider and only by the candidate's exact primary provider ID. It accepts detail evidence only when both provider and provider ID match the search candidate. A mismatch is recorded as a mismatch and its returned identity/title are retained for diagnosis; its creators and crosswalks are not adopted.

The detail stage is bounded to four candidates per work, 2 seconds per candidate and 9 seconds per stage. Each candidate result is checkpointed immediately, so an outer timeout does not discard detail evidence already accepted. This stage is diagnostic only: it does not select a candidate, create a canonical binding, merge catalog identities or publish a crosswalk.

## Current disposition

- All four collisions remain unresolved on the old evidence.
- No candidate is selected by first-result order or title-only matching.
- No production catalog identity, provider mapping or Reader permission was changed to force a match.
- The new code and regression tests have been committed with `[skip ci]`; CI and physical smoke have intentionally not been run. The next smoke must use the updated Host build and its schema-v3 report before any of these four cases can be adjudicated.

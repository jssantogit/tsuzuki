# AniList — first-class bibliographic provider

Research only; no runtime registration or network traffic. The user redirected the Anime-Planet workstream to AniList on 2026-12-02. Preserve Anime-Planet PR #282 for future consideration. Base: MangaALL PR #275 at f9412628d2aea69928b16752da3100739bb6d241. No change to MangaALL, its frozen cohorts, production packages or MAIN.

## Verified repository audit

Merged PR #28 removed the old AniList tracker, API client, DTOs, OAuth callbacks and brand asset. Historical tracker ID 2 stays reserved. The former client at 6d84dd5ef1cef54c07e6dac43437d6846726e447 coupled search/details to authenticated tracking and a tracker ID; do not revert it. The current DefaultIntegrationManifests.kt uses IntegrationId and per-capability policy; MAL and Kitsu already expose SEARCH, DISCOVERY, METADATA_BASIC, METADATA_ARTWORK, METADATA_EDITORIAL and RATINGS, MAL additionally METADATA_STAFF. The identity gate .github/scripts/identity_contract.py forbids retired anilist-auth OAuth callbacks. New bibliographic research excludes tracking and must not reintroduce callbacks or reuse historical tracker ID 2. A distinct integration identity is subject to review before registration.

## Documented capability surface

Official references:
- https://docs.anilist.co/reference/object/media
- https://docs.anilist.co/reference/object/page
- https://docs.anilist.co/reference/object/mediatag
- https://docs.anilist.co/guide/graphql/pagination
- https://docs.anilist.co/guide/auth/
- https://docs.anilist.co/guide/terms-of-use
- https://docs.anilist.co/guide/rate-limiting

GraphQL public media queries require no OAuth. Page depth is limited to 5000 entries; it is not a complete-database traversal contract. API supports search, ID and idMal filters, title variants, native country and format, genre/tag filters, minimumTagRank, pagination and sorting. Tag rank is a media-specific relevance score, not popularity. Media counts are not chapter inventory. Native country is not translation availability. idMal is a provider-asserted crosswalk, not editorial edition proof; conflicting claims fail closed. Ratings preserve native scale. No chapter or Reader capability. No tracking or user lists in scope.

## Shared catalog architecture changes

The shared domain model now keeps provider/work/tag provenance with each tag's native relevance (0–100 or unknown), category, media-specific/general spoiler flags and adult-only flag. Display labels exclude explicit media/general spoilers and adult-only tags while the complete weighted evidence remains available. AniList documents `MediaTag.rank` as the tag's relevance ranking out of 100 for that media; it is not popularity and must not be averaged across providers. Provider title observations retain source/work identity; metadata evidence preserves native format and origin; and identity claims retain their asserting source/work. An already-merged row can therefore be quarantined without leaking aliases or substituting another provider's format.

Catalog cache schema v6 persists provider-published external-ID claims with their source/work provenance, weighted tag evidence, title provenance, native metadata provenance and the quarantine marker. Readers remain compatible with legacy v2, v3, v4 and v5 payloads; each legacy version receives only its historically available evidence, with no fabricated weights, mappings or provenance.

Identity reconciliation groups only exact provider-published identifiers. If one connected component asserts multiple IDs in the same provider namespace or carries disconnected identity evidence, every row in that component is quarantined. For merged rows, foreign IDs and provider/work identities in title, metadata and tag evidence must be reachable from the representative native identity through retained identity-provenance edges; later unprovenanced IDs are not promoted from merged `externalIds`. Raw native rows may use their direct provider-published `externalIds` claims. Raw native rows remain separate; an already-merged row retains all source evidence but restores only its native title, format and origin. External mappings are removed from the usable projection, and safe tag/rating/display accessors suppress ambiguous foreign evidence. Unprovenanced aliases are neither displayed nor persisted as title observations. Legacy merged rows without provenance discard shared aliases/metadata instead of inventing a source. Canonical materialization persists only provider-native title/format observations and rechecks persisted owners and provider namespaces inside the SQLDelight transaction; conflicts create or retain only the native identity and never attach a contradictory third-party mapping. SQLite regression coverage includes concurrent compatible claims, competing native works claiming one foreign ID, and a synthetic failure after the second crosswalk write that verifies rollback of the native title, native identity and both crosswalks. Compact and full catalog cards plus detail sheets use native-safe rating projections.

The AniList projection maps `NOVEL` separately, classifies manga formats from country only when the native format is `MANGA`, and leaves missing format unknown. These changes are architecture-only. No AniList HTTP client, runtime registration, OAuth, account tracking, chapter source or Reader integration is included.

## Policy and gate

The official Terms of Use prohibit using the API as a backup or data-storage service, hoarding or mass collection, and use in competing non-complementary services of the same nature, explicitly including anime/manga list or tracker services; the competition restriction applies to media data too. Tsuzuki has a personal library/status surface, so private use or low traffic does not establish an exception. No live API integration, production registration or persistence of AniList responses until the permitted usage scope and ordinary local-cache treatment are clarified with AniList. The shared cache implementation is generic; no AniList response has been fetched or stored. Documented nominal 90/min and temporary 30/min are ceilings, not targets. Any eventual permitted transport must honor response headers, Retry-After/reset and stop on access denial; no rotation, evasion or bulk mirroring.

Offline work may proceed using synthetic fixtures only: validate identity, pagination, errors, taxonomy and native scores without calling AniList. Production registry and existing policy gates remain unchanged. No live, Android or UI acceptance claimed. Next: map real Host catalog interfaces, use contract tests, evaluate permission, then bounded live validation only if permitted. No release or merge.

Acceptance target: independently supply search, discovery, details, tags, artwork, credits, native rankings, related works and recommendations. A 30-work fixed comparison (10 manga / 10 manhwa / 10 manhua) is a proposed future benchmark, not executed. Measure false matches and provenance rather than treating same title or totals as proof.

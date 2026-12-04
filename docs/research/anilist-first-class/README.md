# AniList — first-class read-only catalog provider

The user redirected the Anime-Planet workstream to AniList on 2026-12-02. Implementation remains isolated in Draft PR #283 on `research/anilist-first-class`, based on MangaALL PR #275 at `f9412628d2aea69928b16752da3100739bb6d241`. Preserve Anime-Planet PR #282 for future consideration. No changes to MangaALL, its frozen cohorts, production packages or MAIN. On 2026-12-04 the project owner explicitly confirmed Tsuzuki is closed-source/private and instructed that provider-terms clarification and local metadata retention are not development gates. Keep attribution, explicit user opt-in, API rate limits and the bibliographic-only/Reader boundary.

## Verified repository audit

Merged PR #28 removed the old AniList tracker, API client, DTOs, OAuth callbacks and brand asset. Historical tracker ID 2 stays reserved. The former client at `6d84dd5ef1cef54c07e6dac43437d6846726e447` coupled search/details to authenticated tracking and a tracker ID; do not revert it. The current integration architecture uses `IntegrationId` and per-capability policy. MAL and Kitsu already expose catalog search, discovery, metadata and ratings. AniList is registered under its own `anilist` identity, with no legacy tracker ID and no tracking, user-list or chapter-inventory capabilities.

## Documented API surface

Official references:
- https://docs.anilist.co/guide/graphql/
- https://docs.anilist.co/guide/graphql/pagination
- https://docs.anilist.co/guide/graphql/errors
- https://docs.anilist.co/reference/object/media
- https://docs.anilist.co/reference/object/page
- https://docs.anilist.co/reference/object/mediatag
- https://docs.anilist.co/reference/object/recommendation
- https://docs.anilist.co/guide/terms-of-use
- https://docs.anilist.co/guide/rate-limiting

Public bibliographic GraphQL queries use POST to `https://graphql.anilist.co`; they do not require OAuth. The Page query supports up to 50 items per page and a maximum traversal depth of 5000 entries. `PageInfo.total` and `lastPage` are not reliable; pagination uses only `hasNextPage`. GraphQL errors must be checked even when HTTP returns 200. The provider never calls user-list, tracking, mutation, chapter-source or Reader endpoints.

The provider implementation supports user-initiated search, trending/popular/recent/top-rated/favorites discovery, work details, titles, descriptions, cover/banner art, staff credits, genres, weighted tags, native average score, related works and recommendations when authorized. Pagination validates `currentPage`, uses overflow-safe offsets and stops at the last full page within the 5,000-entry traversal bound, including page sizes that do not divide 5,000. AniList `MediaTag.rank` is the relevance score out of 100 for that specific work, not popularity and not a value to average across providers. Spoiler and adult-only tags are excluded from display while their source evidence remains available for safe filtering. `idMal` is a provider-published work-level crosswalk, not proof of edition equivalence; conflicts and disconnected provenance fail closed.

## Read-only integration boundary

The implementation is deliberately complementary to the manga-reading workflow and limited to public bibliographic metadata. It does not replace AniList's anime/manga list or tracker features. The project owner has directed that closed-source/private use does not require a separate provider-terms assessment as an engineering gate. Preserve provider attribution and technical rate-limit safeguards.

- No OAuth, authenticated owner data, tracking, user lists, mutations or write-back.
- No chapter inventory, reader content, bulk crawling, mass collection, export, backup or offline catalog mirror.
- The MangaALL multi-work identity certification resolver explicitly excludes AniList, and the canonical-reading metadata converter independently rejects an AniList identity even if a caller constructs a resolved result directly. AniList is not a source for batch certification, corpus collection, chapter inventory or Reader proof.
- AniList catalog capabilities use `ALLOWED_WITH_ATTRIBUTION` and remain user-opt-in like other catalog providers. No permission-specific runtime hold remains. Tracking, user lists and chapter inventory are not declared.
- The owner-imposed offline-only instruction is superseded. The current live-smoke workflow remains removed; remaining AniList workflows use offline fixtures. No new source request or activation has been performed.
- The configuration fingerprint includes manifest policies and attribution, so metadata snapshots and search-cache entries are invalidated when provider policy or attribution changes. This is ordinary cache consistency, not a permission hold.
- AniList catalog pages, metadata snapshots, artwork, title/format observations and reported chapter counts use normal local persistence with provider provenance and existing TTL/cache controls. Reported counts remain metadata only, never chapter inventory or Reader proof. No bulk export, backup or offline mirror is added.
- The transport implementation has a 2.1-second minimum interval, observes `X-RateLimit-Remaining` and `X-RateLimit-Reset`, honors `Retry-After`, does not auto-retry and fails closed on HTTP 403/access denial. No proxy rotation, evasion or rate-limit bypass.
- The API terms' prohibition on competing non-complementary anime/manga list or tracker services remains a boundary: do not add list/tracker functionality or present Tsuzuki as an AniList replacement.

## Private-project operational decision (2026-12-04)

The owner confirmed Tsuzuki is closed-source and private and explicitly instructed that provider-terms clarification and local metadata retention must not block implementation. Do not reintroduce a `PERMISSION_REQUIRED` hold or ask the owner to confirm this again. Keep the integration read-only and bibliographic, require attribution, retain normal local catalog caches/snapshots/artwork with provenance, and preserve the explicit user opt-in. Continue respecting server rate limits and access-denial responses; no tracking, user lists, mutations, chapter inventory, Reader implementation, bulk crawling, export, backup or offline mirror.

Transport hardening: explicitly disable inherited connection recovery, redirects and authentication follow-ups. Recheck the server deadline after a suspended rate-gate acquisition. Offline regressions cover configuration, a local 307 response, and a deadline extended during a pending wait. These settings do not prove that every possible OkHttp internal follow-up is disabled. CI validation is pending.

## Shared catalog architecture and implementation

The shared domain model keeps provider/work/tag provenance with each tag's native relevance (0–100 or unknown), category, media-specific/general spoiler flags and adult-only flag. Provider title observations retain source/work identity; metadata evidence preserves native format and origin; identity claims retain their asserting source/work. A merged row is usable only when all provider/work evidence is connected to the representative native identity through retained provenance edges. Unprovenanced aliases are neither displayed nor persisted as title observations; unlinked provider scores are suppressed.

Catalog cache schema v6 persists provider-published external-ID claims with source/work provenance, weighted tag evidence, title provenance, native metadata provenance and the quarantine marker. Readers remain compatible with legacy v2, v3, v4 and v5 payloads; legacy payloads receive only historically available evidence, with no fabricated weights, mappings or provenance. Compatibility tests are offline and do not authorize caching live AniList data.

The AniList adapter uses the real Host `SearchProvider`, `DiscoveryProvider`, `MetadataProvider`, `RatingsProvider` and `RelatedWorksProvider` contracts. It is registered with per-capability settings, `ALLOWED_WITH_ATTRIBUTION` policy and explicit user opt-in. It intentionally does not implement `TrackingProvider` or `UserListProvider`; the runtime registry also rejects stale tracking/list opt-ins for undeclared capabilities. Search pages use a compact field selection; full descriptions, banners and staff credits are fetched on the details path. Details, ratings, related works and recommendations verify the returned parent ID, manga type and explicit `isAdult: false`. Unknown adult status fails closed at page admission and projection; rating scores must be within 0–100. Related works and recommendations are separate read-only queries and only manga works are returned to MangaALL.

- The catalog UI visibly attributes the source on cards and details, preserves each provider's native rating scale, and displays synopsis, safe genres/tags, authors, artists, chapter count and volume count. AniList artwork uses normal Coil memory, disk and network caching. The detail GraphQL selection explicitly requests `isAdult` because the client validates the returned field rather than trusting the filter argument alone.

The projection maps `NOVEL` separately, classifies `MANHWA` from native `MANGA` format plus Korean origin and `MANHUA` from native `MANGA` format plus Chinese origin; missing/unsupported formats remain unknown. It preserves the AniList-to-MAL mapping with explicit provenance and quarantines duplicate or conflicting claims.

## Validation state

- [Rollback transaction CI #47041264592](https://github.com/jssantogit/tsuzuki/actions/runs/47041264592) GREEN: synthetic failure after the second crosswalk write rolls back the native title, native AniList identity and both crosswalks.
- [Identity and cache CI #47087086356](https://github.com/jssantogit/tsuzuki/actions/runs/47087086356) GREEN at `f85bb3ce`: disconnected identity evidence, title/metadata/tag provenance, unlinked ratings, cache v2–v6, test discovery and Spotless.
- [Synthetic contract CI #47087920163](https://github.com/jssantogit/tsuzuki/actions/runs/47087920163) GREEN: 21 assertions; no source HTTP.
- [Provider contracts CI #47210729702](https://github.com/jssantogit/tsuzuki/actions/runs/47210729702) GREEN: provider, transport, projector and app integration-registry regressions; offline-only enforcement and targeted test discovery passed.
- [Catalog architecture CI #47210729740](https://github.com/jssantogit/tsuzuki/actions/runs/47210729740) GREEN: canonical materialization, `ResolveCanonicalMetadataCachingTest`, provider contracts, app cache codec and registry tests, test discovery and formatting.
- [Formatting CI #47210729776](https://github.com/jssantogit/tsuzuki/actions/runs/47210729776) GREEN.
- [Synthetic research CI #47211086837](https://github.com/jssantogit/tsuzuki/actions/runs/47211086837) GREEN after documentation reconciliation; no source HTTP.
- One historical bounded public GraphQL HTTP request was executed in [run #47105540516](https://github.com/jssantogit/tsuzuki/actions/runs/47105540516): a single unauthenticated POST, no retry, HTTP 200. This is historical evidence only, not authorization for further requests.
- The live-smoke workflow remains removed, so branch pushes do not trigger an AniList source request. Previous validated implementation: `e8fd0c4e`. New transport candidate: `7e8988e0`, CI not yet confirmed. No new source request, activation, device smoke, promotion or merge has occurred.

A 30-work fixed comparison (10 manga / 10 manhwa / 10 manhua) remains a proposed future offline benchmark, not executed. Measure false matches and provenance rather than treating same title or totals as proof.

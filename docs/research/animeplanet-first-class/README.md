# Anime-Planet — first-class bibliographic provider research

Status: RESEARCH / NOT_SHIPPING. Base: MangaALL PR #275, `f9412628d2aea69928b16752da3100739bb6d241` (not main). This is a separate provider candidate, not a fourth reading source within MangaALL. Do not change the frozen MangaALL cohorts, bindings, signed packages, workflows, or baseline.

## Product objective

Evaluate Anime-Planet as an independent supplier of manga, manhwa and manhua metadata, at parity with MAL/Kitsu/AniList where supported: autonomous search, details, catalog browsing, taxonomy, rankings, recommendations, staff and related works. Account tracking is out of scope. MangaALL remains responsible for reading sources and chapter evidence. Counts and recommendations never establish chapter identity or availability.

## Evidence and access

- The operator's official public description confirms manga/webtoon/light-novel catalog, tags, staff and recommendations: https://www.patreon.com/cw/animeplanet .
- No supported public API was identified in this initial research. Direct attempts to retrieve https://www.anime-planet.com/about/terms , https://www.anime-planet.com/robots.txt and https://www.anime-planet.com/manga/all through the research tool did not return page content. This is not a measured HTTP status from the Android runtime or permission to scrape.
- Before live automated collection, establish applicable terms, robots instructions and any required permission or supported access method. If the service refuses access or presents a challenge, stop and record that outcome; no proxy rotation, identity spoofing, CAPTCHA bypass, credential reuse or retries of refusals. No production traffic, bulk mirror or scheduled crawling.
- No HTML selectors, undocumented endpoints, numeric identifiers, pagination syntax or live coverage are asserted without evidence. Prefer supported structured data, then permitted public HTML extraction. Obtain a small authorized sample of page structures before selecting a parser implementation. Synthetic fixtures are not evidence of real upstream behavior.

## Proposed architecture (not yet implemented)

Keep the existing integration registry, HTTP policy, revocation and canonical identity engine. Separate transport, extraction/normalization and catalog mapping; reuse the existing extraction engine if it can support the catalog capabilities, rather than building another engine. Inspect actual Host catalog contracts before choosing BUILTIN or SCRIPT; do not expand reading capabilities just to host bibliographic data. Use a distinct provider namespace; use a validated canonical source reference, preserving redirects/aliases and any explicitly observed stable identifier. A URL slug is a locator, not proof of permanent identity. No guessed crosswalk or title-only merge.

Capability matrix to establish: search and pagination; detail identity and titles; credits and format; description/artwork; genres/tags and inclusion/exclusion filters; rankings (native sort semantics and scale); recommendations and relationships; chapter/volume totals as metadata only. Unknown or missing values remain unknown. Do not manufacture banners, tags, scores, or chapters. Preserve provider provenance and native rating scale. Candidate results can populate catalog independently only after contract validation. Reader and tracking are out of scope.

## Acceptance sequence

1. Access and terms review, with documented permitted scope; stop live lane on refusal. Inventory actual pages with a bounded sample only if supported.
2. Offline extraction contract with representative, legitimately obtained or explicitly synthetic fixtures: missing fields, malformed pages, redirects, duplicated results, source errors, conflicting identity, aliases, pagination loop/truncation and revocation. Fail closed on partial results rather than false terminal empty.
3. Small permitted live smoke for manga/manhwa/manhua, then frozen 30-work comparison (10 each) with MAL/Kitsu and AniList only if permitted. Metrics: coverage, exact identity, credits, ranking provenance, tag richness, latency, request count, terminal pagination and false matches. Keep failures in the corpus. No performance claims from synthetic responses.
4. Host catalog integration and Android instrumentation: search, details, filters, browse, cancellation, caching allowed by source terms, identity deduplication and isolation. No automatically generated chapter inventories.
5. UI and logo acceptance; no release/merge/activation until gates are met.

## Brand asset

The user supplied a square Anime-Planet logo in this conversation. The upload is actually WebP (1536 × 1536), despite the .jpg suffix. Original SHA-256: `6c4eba0ff85828a9c87c392477befb342383694390888963d9672d0e6821c55b`. A small derived preview is stored as base64 WebP for offline design reference; not a published provider icon or permission to distribute the brand. Decode with standard base64 and verify image dimensions before packaging; use the original upload for final quality if needed. No network fetch for the logo.

## Offline contract status

`catalog-contract.cjs` and `catalog-contract.test.cjs` are a nonshipping normalized-page reference contract with 23 synthetic assertions. The exact function and test logic passed in the session's JS environment; the dedicated GitHub Actions gate `animeplanet-research-offline.yml` runs the checked-in files under Node. This is not an HTML parser, Android adapter or real upstream capture. An opaque synthetic locator is not an editorial identity. Complete page vs terminal inventory are separate; nonterminal empty results, cursor loops, duplicate locators, foreign operation/provider/cursor, unknown fields, invalid counts and upstream refusal fail closed. Missing metadata is unknown, and chapter totals never create chapter inventory.

The new web research returned a non-retryable robots.txt restriction from the research tool; it does not establish the site's exact terms, an Android HTTP status, or authorized access. MangaBaka's data license references Anime-Planet's terms at https://www.anime-planet.com/about/terms but cannot grant rights on Anime-Planet's behalf (https://mangabaka.org/about/data-license). No live requests from the prototype. Host catalog contract code search returned no results, so no registry or Android integration change is claimed. Next: inspect the Host source contracts with a verified path and obtain a permitted sample of real HTML; do not invent selectors.

The PR remains draft.

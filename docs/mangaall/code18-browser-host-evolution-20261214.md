# Browser Host evolution — code18 research branch

Base: code17 + AniList consolidation (fb1edbc4c8ee7e552151d828cc85846ec07ee2cb).
The code17 package pin, publication gate and production source permissions remain unchanged.

## Implemented in the first batch

- Replace the blocking browser latch with a cancellable coroutine and a single bounded deadline covering queue and navigation.
- Serialize work per broker and cap process-wide browser operations at two.
- Cancel active and queued operations on broker close; discard stale navigation callbacks.
- Wait for a delayed text selector on an ordinary successful page; require syntactically valid JSON only for explicitly typed JSON script elements. Preserve empty ordinary text and existing text limits.
- Reject invalid selectors, oversized results, blocked navigation and TLS errors. HTTP denial and upstream challenge remain terminal, without solving challenges, altering browser identity, exporting credentials, or retrying denied requests.
- Reject HTML/JSON error documents returned with HTTP success before committing a Reader page file. This is a negative payload guard, not a comprehensive image-decoder proof.
- Add local mock-server instrumentation and Reader regressions. No third-party network access is needed to execute them.

## Second implementation batch

- Renderer admission now spans main-thread teardown, including cancelled calls; a crashed renderer is destroyed before the callback returns. No WebView is reused across operations or providers.
- Revalidate the URL/address after admission, not only before entering the queue; a closed broker does not start queued navigation.
- Preserve typed browser cancellation, invalid-selector, result-limit and malformed-result failures in sanitized diagnostics.
- Require a recognized image container before promoting the staging file: JPEG, PNG, GIF, WebP, JPEG XL, JPEG 2000, AVIF or HEIF. The check reads at most 64 bytes from disk and does not allocate a bitmap. Existing decoder/presentation paths remain authoritative for actual pixels.
- Distinguish invalid image transfers from ordinary network failures; add header tests and replace successful mocked text bodies with real PNG bytes.
- Keep the current provider profile isolation and per-operation WebView teardown. Reuse of live WebView instances is deliberately excluded from this batch; preserving policy and isolation takes precedence over speculative latency gains.

## Third implementation batch — offline completion

- Extend PNG validation to bounded chunk traversal, CRC checks, nonempty IDAT and terminal IEND; reject truncated files and trailing data. WebP validates RIFF length, chunk boundaries/padding and presence of an image/frame chunk. This is structural validation, not pixel decode; remaining supported formats retain header recognition.
- Report safe HTTP status codes in browser diagnostics, distinguish network-policy rejection from DNS resolution failure, and stop rejected navigation/cancelled subresource work without changing source permissions.
- Add local structural regression fixtures and diagnostic tests. The 1x1 PNG fixture was independently verified with Pillow; the standalone Kotlin CLI attempt timed out, so it does not constitute a passed test.
- Prepare an isolated offline CI gate for format, Host compile, Android instrumentation **compilation only**, unit tests and SQLDelight migrations. No connected-device or emulator execution, APK, provider publication or Main merge.

## Bibliographic recovery and unbound collection

- Native identity recovery can reserve a complete independently distinguishable component even when an unrelated record has no available detail provider or its request budget is exhausted. Every recovered member must pass fresh native validation; missing outside rows must be positively distinct and must not claim the recovered identities. Returned contradictory details still block recovery. Historical quarantine claims can locate candidates across translated titles and unknown formats, but are not adopted as identity proof.
- The eight-detail request budget and current per-request limits remain unchanged. Native detail diagnostics now distinguish verified acquisition on a quarantined record from full identity recovery. Tests cover missing details, creator conflict, competing published claims and stale mappings.
- For the pinned code17 only, an unresolved but independently verified source portfolio can enter the existing 15 s independent read budget after discovery. Reuse exact discovery previews and the existing source association, cursor and native grant checks; do not repeat lookup or create a preferred binding. All evidence remains additive and provisional; a newly available preferred binding, changed registration or revoked identity invalidates the pending result. Older provider versions retain their existing scheduling.
- Added a virtual-time regression for a slow lookup and multiple independent provisional sources. This may lengthen an unresolved facet compared with the former 20 s combined deadline; physical completeness and latency are still unmeasured. No new source permissions, release, publication or CI execution.

## Additional correctness pass

- MangaBall inventory HTTP diagnostics now retain declared response Content-Length and decoded upstream character counts observed before projection. On size rejection the character count is a lower bound at the bounded reader's crossing point; when the body is fully consumed it is exact. These counters are emitted only for the exact MangaAll/MangaBall inventory route, are bounded and sanitized, and never include URL, headers or response content.
- Repaired the AniList provider's duplicated/truncated GraphQL query block. The reverse MAL-ID rating query now has one valid declaration and requests the fields needed for native format/origin validation. Added regression coverage for exact MAL ID, query shape, mismatched format and conflicting identities. AniList remains unvalidated against the live API in this branch.
- Reader release grouping now includes the exact external work ID. Two distinct MangaAll work HIDs from the same source and language are separate work candidates, not interchangeable chapter releases. The picker labels repeated source/facet candidates separately and localizes the candidate label in Brazilian Portuguese. The source-name allowlist now covers all nine Reader-ready families, including previously hidden Kagane and Webtoon options. Regressions cover same-provider/same-language/different-work IDs and visibility of all nine families.
- Tests added/updated for these changes remain unexecuted; no CI, APK, publication or physical validation has been started.

## Reader picker follow-up

- Resolve candidate labels in the composable scope before building lazy-list items; the lazy-list DSL is not a composable context. Keep candidate numbering and exact source work grouping unchanged.
- Base the visible-source section, edition explanation and empty/error recovery actions on recognized, deduplicated release groups rather than raw provider option count. An unrecognized source no longer produces a blank MangaAll section or suppresses recovery.
- Added a regression for an unrecognized source. Compilation and tests remain pending the cumulative gate.
- The HTTP Content-Length metric is the length exposed by the OkHttp response body, when known; transparent compression or unknown lengths can leave it absent. The observed character count remains distinct from byte length.

## Catalog integration consistency follow-up

- Rating enrichment checks the configuration fingerprint before publishing progressive results or starting queued provider calls. If settings change during collection, restore the original rows and filter their ratings against the current configuration, discarding late associations and previously emitted partial enrichment. Running requests remain bounded by their existing lifecycle; this is a result-admission guard, not a new cancellation mechanism.
- Include AniList among native metadata publishers of MAL identifiers. Within the existing eight-detail budget, acquire an absent MAL mapping from an exact native AniList detail when the existing candidate rules warrant it. The ordinary native reconciliation still rejects contradictions; this does not promote reverse rating-only matches into crosswalks.
- Added deterministic regressions for configuration revocation during concurrent rating calls and acquisition of a missing native AniList mapping. No test execution or physical validation in this batch.

## Search failure isolation and configuration admission

- Treat ordinary thrown search-provider exceptions like returned failures: healthy providers continue, diagnostics preserve the failure, and an incomplete aggregate is not cached as a full result. Cancellation and fatal errors still propagate.
- Pin the integration configuration before selecting providers and forming the search cache key. Check it before provider admission, progressive publication, after callbacks and before returning cached or freshly loaded native rows. Cancel an obsolete operation instead of returning or caching its late rows under a newer configuration.
- Apply equivalent configuration checks to bounded native-detail and creator-alias acquisition, including the intermediate details callback. Preserve the eight-detail/four-alias budgets and existing verification rules.
- Regressions cover thrown exceptions with healthy peers and a fresh retry, revocation in both progressive and shared-cache search paths, and revocation before a native detail callback. Already published results require caller lifecycle handling; running calls are not proactively interrupted merely by a settings change until an admission check is reached. All new tests remain unexecuted.

## Search and Discover UI lifecycle

- Track the active typed query independently of rendered state; integration changes and retry restart that query, not Discover, without adding another recent-search entry. Explicit Discover navigation still clears the active query.
- Await actual deferred shelf results in completion order rather than waiting for a fixed number of channel messages. A cancelled shelf now terminates its parent operation rather than leaving it awaiting a message that cannot arrive. Await enrichment and duplicate-evidence tasks to preserve cancellation semantics.
- Reject stale Search/Discover snapshots and errors at UI publication using the operation generation and integration fingerprint. Discover also checks configuration at network-permit admission and before accepting returned provider rows. Preserve existing shared network concurrency and progressive publication.
- Added regressions for retry and integration changes during active search, cancelled shelf completion, and queued Discover requests after configuration revocation. Tests and compilation remain pending the cumulative gate.

## Inventory evidence cost and registration checks

- Calculate the exact binding producer SHA-256 once per nonempty accepted evidence page instead of once per chapter. Replace per-byte formatter allocation in the binding digest with direct lowercase hexadecimal encoding. Preserve the UTF-8 input, separators, namespace prefix and digest bytes; no migration or identity rewrite.
- Recheck the captured provider registration and bibliographic identity after waiting for facet/global admission and again after releasing network permits, before handing the batch to reconciliation. Obsolete targets return incomplete empty evidence, with sanitized rejection diagnostics. Existing grant and binding checks remain unchanged; this does not make authorization changes atomic with the consumer's persistence transaction.
- Added a fixed digest regression using an independently calculated SHA-256 reference (including Unicode and a null facet) and a queued-facet registration revocation regression. No JVM/Android tests executed and no latency improvement measured yet.

## Preferred inventory reuse and binding consistency

- Reuse the already materialized, ordered evidence from accepted preferred pages, rather than accumulating a redundant observation list and hashing every chapter again on completion. Promote a fresh snapshot only on successful execution with an explicitly accepted terminal cursor (including a valid zero-row terminal page); resumed native snapshots retain the existing durable-prefix proof requirement.
- Check that the selected preferred binding is still exactly the available persisted binding before starting chapter collection, after transport returns, and before retaining results from supplementary collection. A changed/unavailable binding invalidates both pending snapshots and timeout salvage. Supplementary failures may retain the primary only if its binding, identity, registration and native grant still permit it.
- Two regressions cover ordered evidence and unchanged observation age across a terminal scan, and a binding made unavailable during a chapter request. Independently confirmed all four digest fixtures from the preceding batch using Python hashlib. Kotlin compilation, test execution, transaction-level concurrency and physical performance remain unverified.

## Native inventory pagination integrity

- Share the existing MangaDot native preview row contract with the authorized native inventory scanner: at most 256 rows, valid source chapter keys, exact requested language, unique keys and valid milli-chapter numbers. Empty terminal pages remain valid; empty nonterminal native pages cannot advance evidence or checkpoints.
- Validate the reviewed m1 cursor's exact work, facet, immutable generation and cumulative row offset before accepting continuation pages. Reject transitions between opaque and native cursors inside one scan, mismatched resumed cursors and cumulative overflow beyond 16,000 rows even without a durable prefix. Opaque-only legacy pagination and non-native providers retain their original contract.
- Five regression tests cover malformed pages, cursor scope and generation, resumed cursor mismatch, terminal overflow and legitimate empty terminal/ordinary continuation pages. No tests or Kotlin compilation executed; no new native grants or provider changes.

## Reader container semantics and cancellation

- PNG validation now checks nonzero dimensions, permitted color-type/bit-depth combinations, compression/filter/interlace fields, palette presence for indexed images and consecutive IDAT chunks, in addition to CRC and terminal structure.
- WebP validates lossy keyframe signature and dimensions, lossless signature/version, extended header length and actual image subchunks inside animated frames. Rejects the former one-byte VP8L structural fixture; uses real lossless, lossy and two-frame animated WebP fixtures independently decoded with Pillow.
- Cooperative cancellation is checked during PNG checksum reads, WebP chunk/frame traversal, JPEG scan reads and GIF block traversal. Reader recycling and final Ready publication are serialized, and interrupted I/O after cancellation/recycle is reported as cancellation rather than an image error.
- Added regressions for valid-CRC invalid PNG headers, truncated/invalid WebP and frame headers, and cancellation/retry. These are container checks, not pixel decoding or a guarantee that all supported codecs render. JVM/Android test execution and physical smoke remain pending.

## Rating configuration and cache admission

- Pin the integration fingerprint before selecting rating providers, including the empty-provider path. Restore the original rows under current settings when a change is detected; the combined search checks the same fingerprint across base acquisition, enrichment and consolidation. No new ratings or crosswalks from an obsolete operation are admitted.
- Apply the existing safe external-ID contract before rating cache reads, identity resolution, corroborated handoff and detail score projection. Local rating projection and matching quarantine contradictory or disconnected evidence rather than carrying a foreign score into an ambiguous row. Preserve independently usable native scores and exact-ID sharing for safe rows.
- Include country in the unanchored rating cache key. This is not a change to the identity-only detail/corroborated handoff key or a new canonical identity mapping.
- Five regression cases cover provider selection revocation, empty-provider publication, origin-sensitive cache isolation, conflicting cache identity and raw conflict projection. Cumulative compilation and tests remain pending; the stronger admission rule can reduce rating coverage for disconnected bibliographic rows and must be checked in the next smoke.

## AniList response classification and fatal failure propagation

- Reverse MAL-ID rating lookup now rejects contradictory recognized publication origins even when catalog format is unknown. JP/KR/CN/TW codes and common aliases are normalized; absent or unfamiliar origin labels do not independently establish a contradiction. The result remains rating-only and creates no canonical crosswalk.
- Explicit null Media is classified as missing native details/ratings or an empty reverse rating match. A non-null, non-object Media value is consistently treated as a serialization failure, rather than falsely reported as an empty match.
- Search, native detail, creator alias and rating orchestration now distinguish fatal Error results from ordinary provider failures; ordinary exceptions remain isolated and cancellation is preserved. Rating cache workers still complete their waiters through Result, while orchestration propagates fatal failures.
- Five new regression tests cover origin conflict, null/malformed Media, and fatal search, details and rating failures. No cumulative compilation, test run, live API verification or physical validation has been performed.

## Bibliographic origin consistency

- Use a shared JP/KR/CN/TW origin normalization for AniList reverse ratings, native detail validation and catalog presentation. Unknown labels and missing origins do not establish contradictions. Known conflicting origins prevent visual grouping, principal-edition selection, unsafe native-detail mapping and exact identity consolidation, including a transitive originless bridge in Discover.
- Retained native metadata origin evidence participates in the identity safety check even when the displayed country is absent. Native detail enrichment fills missing country only after validation. A contradictory origin is positive separation evidence for recovery planning, but never overrides overlapping identity claims. Mapping-only acquisition skips known origin conflicts; independent sparse or quarantined native detail acquisition retains the established budget and rules.
- Reverse AniList ratings also consider retained origin evidence. Unanchored rating cache keys now include normalized attested origin separately from the raw country; the exact-provider-ID cache and existing identity-only detail/corroborated handoff key remain unchanged.
- Five new regression tests and an extended AniList regression cover visual and exact grouping, native detail admission, retained metadata, mapping request budget and cache separation. No compilation, tests, live API or physical smoke executed. The more conservative grouping policy may increase the number of separately presented candidates; actual impact must be measured against the Smoke5 corpus.

## Independent materialization and canonical rating evidence

- Generic rating-only matching now uses the connected safe external-ID evidence contract, rejects contradictory known origins and conflicting creator roles, and still requires corroborated title/year or creator evidence without granting canonical identity.
- AniList independent materialization pins integration configuration through native detail acquisition, rejects contradictory origin, publication date, creator role or edition evidence, and combines multiple independent responses through the strict publication-aware identity merge. Existing independently owned catalog content retains its persistence contract.
- Canonical detail acquisition validates retained identity evidence, including the secondary quarantine flag. The legacy MangaUpdates reading-staff corroboration also checks origin. Supplemental rating discovery preserves known origin, does not build a cross-provider rating seed or consume a transferred rating during live resolution when retrieved origins conflict, and isolates ordinary thrown provider failures.
- Six new regression tests and expanded detail rejection cases are staged. No compilation or tests executed. Existing identity-keyed persisted snapshot/transfer overlays do not retain publication origin, and the changes do not constitute a migration of historical canonical links or validation of the Android Reader.

## Persisted publication origin and historical handoff closure

- Snapshot JSON schema v2 persists normalized origin observations by verified provider identity, including contradictory observations. Version-one cache rows are invalidated using the existing compare-and-delete path; no SQL schema migration, title deletion, chapter deletion or external identity rewrite.
- Rating-only handoffs and completed detail rating projections use the exact anchor set, configuration fingerprint and normalized publication origin. Known and unknown origin keys are distinct. A detected contradiction revokes both handoff directions, retracts already projected foreign scores and blocks late cache writes for the existing positive TTL. Revocation is idempotent to avoid observer feedback loops.
- Persisted contradictory evidence remains a rejection signal across a missing detail response or configuration change if the verified identity remains unchanged. Fresh known observations can supersede prior origin observations. Historical links are preserved rather than destructively migrated; conflicting origins prevent the reading-staff resolution from authorizing a new association, suppress new rating-only discovery, aggregate scores and metadata side-effect writes. Native scores remain source-attributed.
- Regression coverage includes snapshot roundtrip and v1 invalidation, both handoff directions, late writes, cached overlays, partial refresh, settings change and reading rejection. These are implementation changes awaiting the consolidated CI and physical validation; no claim of database-wide historical revalidation is made.

## Deferred until physical validation

- Evaluate measured lifecycle and cache costs using authorized local fixtures. Existing isolated profiles are retained.
- Review concurrency, cancellation and callback races on Android; check slow-render and memory behavior on physical devices.
- Validate actual image decoding and presentation separately from transfer success.
- Execute the compiled Android instrumentation and physical smoke when explicitly resumed; verify actual presentation and resource usage. The offline CI result remains separate from these device-dependent gates.

No new source is admitted here. Source-specific access or delivery requires authorization from the service and the applicable rights. The signed code16, code17 candidate, release index and Main are not changed. No physical smoke, release or APK was initiated. Static review and a valid PNG fixture do not establish application-level correctness; the isolated offline CI must pass before integration.

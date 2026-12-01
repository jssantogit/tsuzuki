# Air Gear — repeated metadata capture and Host failure triage

2026-12-01. Diagnostic scope only; no reading pages requested, no binding, no canonical promotion.

## Verified runs

- Consolidated domain 46626554217 GREEN, commit 649604458c9c561311ccb83f787a114599a058c2.
- Fresh Air Gear 46626554118 GREEN (compile and emulator), same commit; raw capture artifact 15476817235, SHA-256 5661c327b244760768b5cac580b4950be32e8ed758beedaabd7c5ca1174a4f49. Request, bibliography and source archive hashes match historical capture. Both planned HIDs attempted, none skipped.
- Offline comparison 46633717817 GREEN, commit d51a3549eeaa7ed14cf3d3d79a0deae965b877a0; artifact 15480146958. All three MangaDex release IDs unchanged; no additions/removals. Nine previously absent fields preserved: raw numbers 1–3, reported group K MANGA, dates 1725871379000/1725871385000/1725871393000. This is a provider-reported group, not an independent licensing verification.
- MangaDot 727: same HOST_ERROR retryable, no typed source failure or HTTP status, zero observed releases. Do not interpret this as confirmed empty.

## Code inspection

The historical code11 dual-source research archive uses native chapter snapshots. The route is MangaAllFutureHostChapterSnapshot.start -> existing HTTP getResource -> resource read/release -> strict JSON array validation -> compact -> quota checks -> storage atomic replacement -> readIndex/page. ProviderQuickJsRuntime's HostFailureTracker records a boolean; ProviderScriptPackageRuntime and ProviderRuntimeService collapse Host exceptions to HOST_ERROR. The observed receipt cannot distinguish transport/policy failure, invalid source JSON, row/storage limit, stale/corrupt snapshot, or other native failure. No specific cause has been established.

## Diagnostic design, not yet implemented

Use bounded enum-only failure stages at the native snapshot boundary. Record operation (start/next), transport/resource-read/parse/compact/storage/index/page stage, and allowlisted category. Never export raw exception messages, URLs, headers, cookies, body, resource handles, or identifiers from unrelated invocations. Preserve refusal semantics, authorization, limits, cancellation and atomic storage; do not loosen permissions or retry refusals. Exercise failures with synthetic fixtures before further live collection. Existing HOST_ERROR compatibility remains required. A later authorized capture may establish the actual cause.

Air Gear still lacks independent identity adjudication, demonstrated complete work inventory, persistence/restart and Reader gates. Baseline 99/112 unchanged.

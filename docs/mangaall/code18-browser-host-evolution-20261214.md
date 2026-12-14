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

## Deferred until implementation review is complete

- Evaluate measured lifecycle and cache costs using authorized local fixtures. Existing isolated profiles are retained.
- Review concurrency, cancellation and callback races on Android; check slow-render and memory behavior on physical devices.
- Validate actual image decoding and presentation separately from transfer success.
- Run the cumulative Host checks and full provider runtime Android instrumentation at the end, followed by physical smoke if applicable.

No new source is admitted here. Source-specific access or delivery requires authorization from the service and the applicable rights. The signed code16, code17 candidate, release index and Main are not changed. No cumulative CI, Android instrumentation, physical smoke, release or APK was initiated in these implementation batches. Static review and a valid PNG fixture do not establish application-level correctness.

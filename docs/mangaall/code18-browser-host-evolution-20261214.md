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

## Deferred until implementation review is complete

- Evaluate further lifecycle and cache improvements without sharing WebView instances across provider/invocation boundaries. Existing isolated profiles are retained.
- Review concurrency, cancellation and callback races on Android; check slow-render and memory behavior on physical devices.
- Validate actual image decoding and presentation separately from transfer success.
- Run the cumulative Host checks and full provider runtime Android instrumentation at the end, followed by physical smoke if applicable.

No new source is admitted here. Source-specific access or delivery requires authorization from the service and the applicable rights. The signed code16, code17 candidate, release index and Main are not changed. No validation was run when this initial batch was written.

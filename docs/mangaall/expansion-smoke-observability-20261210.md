# MangaALL expansion physical-smoke observability — work in progress

Base: Host PR #288, d9844d8110836f6bae90407d9bdb72726a22a8ac. No runtime provider activation, signing or publication in this branch.

## First implementation block

- Capture actual cached, progressive, metadata and final UI publications, including forced refresh failure/cancellation; stable per-process title references and refresh workflow IDs. Visible real rows, inferred rows, provisional/conflicted rows, metadata-source count and field presence are separate. A snapshot is not evidence that every row is readable.
- Actual Provider Reader image transport: start/terminal events, page index, list size, byte count, HTTP status, typed failure, cancellation, cache hit. Transport ready does not prove decoder/render success. No headers, URLs, exception strings, or image contents.
- Capture uses existing opt-in detailed session and private structured history. Existing runtime/catalog quotas are 128 MiB and 384 MiB; do not increase blindly until streaming export and overflow behavior are verified.

## Gates still outstanding

- Correlate all eight in-scope provider families and four exact language facets at each source lookup, pagination, canonical write, projection and Reader boundary; source registration remains subject to each service's authorization.
- Log per-facet requested/returned/eligible counts, cursor terminal vs partial/timeout, rejection reason and retained/replaced evidence; report exact before/after persistence and source-options availability across repeated refreshes.
- Track actual decoder/render outcome and first visible page, page retries, long stalls/ANR, process restarts and crash context; verify crash-time and post-restart export continuity without exposing tokens.
- Retention, queue drops, disk quota and export completeness: explicit coverage counters and stress test for long multi-source smoke; keep reading/crash events independent of catalog flood.
- Regressions for partial/empty/no canonical, cached/forced refresh, failure/cancellation, no secrets, and actual signed Host/Provider package parity. Single cumulative physical smoke only after structural and CI gates.

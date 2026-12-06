# Catalog rating projection diagnostics

**Date:** 2026-12-06  
**Status:** In progress  
**Base:** `tsuzuki/home-collections-ui-refinement-20261204` at `d6a9f3e4`

## Goal

Prove whether missing catalog ratings originate in provider acquisition/enrichment, identity reconciliation, presentation-only grouping, or the final object published to the UI.

This task is diagnostic-only. It must not change provider selection, identity policy, rating matching, aggregation, grouping, sorting, or card rendering.

## Required evidence

1. Active search, discovery, and rating provider IDs, plus the provider actually selected by each surface.
2. Per-item rating/identity state immediately before presentation projection: pseudonymous native item reference, external-ID count/references, score-source count, verified/corroborated counts, identity-conflict flag, and Tsuzuki Rating presence/source count.
3. Every presentation-only group, its representative, suppressed members, and whether any score sources or aggregate are absent from the representative.
4. The final visible item snapshot immediately before state publication/rendering.
5. Provider result outcome and bounded candidate count, including empty/failure outcomes that are currently swallowed by best-effort enrichment.

## Privacy and retention

- Reuse the existing local structured diagnostics v2 pipeline.
- Per-item details are emitted only during the existing user-started, bounded Logs capture.
- Allowlisted integration provider codes appear as `provider_id`; native item IDs and external IDs are represented only by process-session pseudonymous references.
- Never record titles, search text, URLs, rating values, vote totals, provider response bodies, or exception messages.
- Normal logs remain aggregate/count-only. Incognito and existing retention limits remain unchanged.

## Implementation tasks

- [x] Add a traceable presentation projection result that exposes representative/suppressed members without changing the current visible list.
- [x] Add allowlisted catalog diagnostic event/attribute types and pseudonymous item/identity references.
- [x] Instrument Catalog and Search provider selection, enrichment outcomes, pre-projection snapshots, grouping decisions, dropped rating evidence, and final render-ready snapshots.
- [x] Add focused unit tests for projection parity, representative mapping, diagnostic sanitization, and no-op behavior outside detailed capture.
- [ ] Run Fast CI v2.1 and inspect all jobs/logs. Request a signed APK only after CI is green because the detailed capture must be exercised on the physical device.

## Acceptance

The captured trace must let us classify each affected item as one of:

- no rating returned by an active provider;
- rating lookup failed or timed out;
- identity/matching rejected the candidate;
- rating existed before projection but was suppressed with a different representative;
- rating survived projection but was absent from the render-ready object;
- rating and aggregate reached the render-ready object, indicating a UI presentation issue.

No product behavior is changed and no branch is merged as part of this task.

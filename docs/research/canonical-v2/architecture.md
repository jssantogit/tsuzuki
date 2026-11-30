# Canonical V2 — evidence engine

Status: approved research implementation, not shipping. Baseline: 99/112 English canonical live receipts, run 46312303593, artifact 15329693786. Keep all receipts, MAIN, provider packages, languages and existing Reader behavior unchanged.

## Audit / migration boundaries

- Keep `CanonicalTitleRepository` and existing exact external identities as production source of truth until an explicit migration gate.
- Keep `CanonicalChapterIdentity`, `ParseCanonicalChapterLabel`, `ReconcileChapterEvidence` and per-producer snapshots: decimal, part, special, volume and producer boundaries are already implemented.
- Keep `ProviderWorkSourceAssociation` separate from preferred binding; retain exact release delivery checks and SQLite restart tests.
- Previous four-catalog experiment blocked at formatting, and still required published crosswalk to donate aliases. Do not merge the experimental branch or claim live evidence from it.

## Gates

1. V2 transport-neutral, versioned evidence record and deterministic read-only work resolution (this change). Person crosswalks scoped by provider, entity and role. Work hypotheses never create external IDs, editions or Reader permissions. Composite evidence is an explicitly separate relation, not an inferred provider-published crosswalk.
2. Adapter evidence acquisition: capture every enabled catalog independently; preserve detail provenance, search completeness, negative facts and rival candidates. Provider-observed names are not verified person aliases unless anchored. No hard-coded corpus titles.
3. Person/edition/HID portfolio decisions: stage candidates and conflict graphs without production writes; introduce explicit editorial and release boundaries; verify all connected components, not transitive title similarity.
4. Sequence reconciliation: compare independent inventories with exact parsed identities and externally established anchors. Number offsets, missing ranges and splits are proposals only; never synthesize chapters or equate editions by coverage. Preserve partial pagination and cursor provenance.
5. Replay: normalized public evidence, versioned manifest, SHA-256, independent expected outcomes and negative controls. Synthetic fixtures are unit tests only; actual historical receipts remain live evidence, not replay inputs unless observation records exist. Collect missing normalized evidence once, without reading or persisting ambiguous sources. No credentials, raw payloads, signed URLs, user data or copyrighted page bytes.
6. Offline comparison with current pipeline and 99 approved cases (only if actual observations are captured; otherwise mark NOT_REPLAYABLE). Regress all identity, storage and Reader contracts. No silent replacement.
7. Live focalized pending 13, then separate held-out corpus. Promote only actual chapter 1 collection, SQLite restart and decoded first page. Inventory, UI and physical smoke require separate gates.

## Decision policy

No majority voting, ranking, fuzzy identity, title-only match or speculative alias bridge. Strong links are fresh provider detail facts with contradiction checks. Composite work hypotheses require full native title, exact known format/year and one-to-one complete role-specific person identity evidence. Incomplete observations are not negative evidence. Multiple viable same-provider IDs or conflicting positive components block promotion. V2 currently takes an explicit anchor for controlled replay; independent anchor selection and full capture are later gates. No V2 runtime wiring yet.

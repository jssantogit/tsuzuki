# Supplemental identity — SQLite / Reader integration research

Replay 46442799759 GREEN at 4f19a8ca: 71 observed releases, 4 nested observations, 0 unreviewed proposals, 4 synthetic positive controls, 0 tampered/changed-scope proposals. Oracle remains UNREVIEWED; no canonical chapter was executed.

## Existing production constraints

- CanonicalChapterIdentity exact numbering_kind supports regular chapters only; never encode an editorial section as a regular number, part, or decimal. Existing chapter IDs, progress, history, downloads, backup and sync keys remain unchanged.
- tsuzuki_editorial_chapter_bindings already protects a one-to-one editorial lineage and excludes edition-blind remote progress. Do not silently reuse its identity_key as a new section identity without reviewing its writer, merge, backup and sync consumers.
- tsuzuki_chapter_variants is unique on source_id/source_chapter_id; ordinary upsert can reassign canonical_chapter_id. A future reviewed promotion must transactionally veto reassignment of existing variants and preserve protected state.
- Reader target planning receives a canonical chapter ID and prepared content; the new candidate store must never grant that access. Existing OpenCanonicalChapter, source selection and delivery checks remain authoritative.

## Isolated executable candidate-store prototype

The SQL and Python test in this directory are not a migration, repository or production data path. The tests load the actual title/chapter DDL from SQLDelight, then add an isolated candidate store. The section key is derived from a versioned, unambiguous tuple of canonical title, publisher work and edition namespaces and section ID; ordinal and volume are separately constrained. Release observations retain source provider/HID/language/release ID, capture digest and observed numbering. No canonical chapter ID or permission is emitted. Identity conflicts abort the whole transaction. Prototype refuses to overwrite a changed capture; a future append-only evidence revision design is required for refresh. No real editorial review is represented.

## Promotion gate (not implemented)

1. Independently attest publisher section and exact source release content, edition correspondence and capture provenance. Do not infer from order or the words Final Chapter.
2. Audit existing editorial binding writer and sync/backup consumers. Decide stable canonical chapter identity namespace and migration; preserve old protected state and reject conflicting mappings.
3. Implement SQLDelight migration, transactional repository, re-open test against actual application database and exact source release revalidation.
4. Reader uses existing canonical opening and delivery gateway; verify visible label/order, progress continuity, restart, page decoding, and negative wrong-edition/release cases. No promotion based on synthetic controls or candidate storage.

No main merge, app wiring, live request or historical promotion.

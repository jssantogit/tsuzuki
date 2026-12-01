# Candidate-level historical diagnosis — 2026-12-01

Source: GitHub Actions run 46627218606, job 142572013793, on dc63afb3ca51f6233c03e9646cef54bcb106fcd8. Exact historical inputs and digests validated against the successful replay. No provider requests, chapter page requests, work binding or promotion.

## Findings

- fv30a-10 (Yahari Ore @comic): two observations, **one unique HID**, mangadex:23b51846-bec4-41e4-a9a2-a034064d01eb. Both match exact normalized Japanese and English aliases. One row includes Watari Wataru and Io Naomichi with VERIFIED_WITH_ALIASES; the other lacks credits and detail outcome. Preserve both observations; missing fields are not contradictory author evidence. The selected HID was queried, returning terminal empty EN inventory. All three historical lookups failed after one accepted page. Do not claim a second edition, an omitted candidate, or global absence of chapters.
- fv30c-14 (Air Gear): two unique HIDs, both exact-title candidates and both actually queried. MangaDex 15b458ec-71fc-40b0-af60-656d0904490e has creator Oogure Ito (Oh!great) and VERIFIED_WITH_ALIASES; terminal EN inventory contains releases labelled Ch. 1, Ch. 2, Ch. 3. MangaDot 727 has DETAIL_FAILED, no observed credits, HOST_ERROR retryable, no HTTP status, no releases. No identity approval from labels or exact titles alone. Fresh gated diagnostic run 46626554118 is the next evidence input.
- fv30c-29 (Feng Shen Ji): zero observed candidates across three terminal aliases. No inventory can be inferred; coverage limited to the historical dual-source package and EN facet. Do not extend the conclusion to other languages or providers.

## Next review

1. Air Gear: compare fresh and historical exact HID, source stop, chapter labels and credit evidence; if fresh run fails, classify the failure separately.
2. Yahari: distinguish repeated observations from multiple HIDs and missing metadata from incompatible authors; terminal empty EN inventory remains an unresolved availability condition.
3. Feng Shen Ji: verify source catalog discovery/alias support with authorized metadata evidence before changing matching.
4. Keep original bibliographic and reading evidence independent. No automatic promotion; chapter 1, complete inventory, credit reconciliation, persistence/restart and Reader gates remain mandatory.

Baseline: 99/112. Historical candidate row count 4, unique per-case HIDs 3, observed releases 3, promotions 0.

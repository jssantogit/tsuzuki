# Four-language audit plan — 2026-12-09

This is a planning-only branch change. Offline application gate #48267790217 passed at `e09fc3bc9ac456c78b62efc3f3f7880212759c61`; provider candidate `f25cae4abb5920abeedc5ae1b4991d3b0a9934db` remains unsigned and nonshipping.

Historical denominator: reproduce the exact 112 eligible records from consolidated run #46312303593, artifact #15329693786, not all 120 entries in the four original cohort locks. Historical 99/112 is unchanged; historical receipts do not prove complete inventories or Reader UI.

Fresh cohort: 30 proposed records, 15 manga / 10 manhwa / 5 manhua. MAL and Kitsu only for independent bibliographic identity. No claimed catalog existence or editorial equivalence before verification. Exact normalized titles must not overlap the four prior 30-work locks or the two earlier frozen cohorts; cross-language aliases and actual canonical IDs must be checked before this becomes an eligible holdout.

Source/facet contract: MangaDex en, pt-br, pt, es; MangaDot en, pt-br; MangaFire en (deferred pending legitimate access). 142 work slots yield 852 planned source/facet checks, 142 deferred, 710 unsupported; these are not requests, successes, or verified work identities.

Execution design (not implemented by this plan):
- Explicit scoped authorization before any live run; no automatic source networking on push; no challenge bypass, retries on refusal, CDN scraping, signed-package modification or publication.
- Verify canonical identity and independent credits first; exact source HID, facet, edition, chapter IDs, cursor terminality and duplicates; retain numberless rows provisionally.
- Collect bounded observed metadata only, report C1 separately from inventory completeness. Classify not found in observed scope, conflict, insufficient evidence, source/transport failure, and infrastructure separately.
- Source-specific elapsed time and request counts; no network count for reused previews. Preserve exact source/facet/identity and distinguish measured observations from planned slots.
- Separate synthetic, unsigned live research, installed trusted Host, persistence/restart and Reader evidence. An unsigned archive cannot establish installed-package native grant; do not weaken the gate for audit purposes.
- No baseline promotion from technical evidence. Evaluate fresh candidates only after identity review; report unsupported and not run separately; no forced 112/112.

The offline workflow reads only the historical GitHub artifact and produces the plan. It cannot execute source HTTP or claim live coverage.

# MangaALL code18 — Smoke8 bibliographic acceptance

## Purpose and comparison baseline

Run the same 40-work corpus used by Smoke7 against the updated Host, keeping the comparison reproducible. The application code baseline is `4b2ed0f3aaa3428fd7242af6a49d379b1ec41231`; this build must include the post-Smoke7 bibliographic remediation, not the earlier Smoke7 APK (`1194436`, Host commit `1194436`).

Smoke7 baseline: 40/40 searches; 27/40 bibliographic passes; 13 ambiguous works. Those 13 are targets for evidence-led re-evaluation, not automatic promotions.

## Bibliographic changes that must be exercised

1. **AniList work-local staff aliases**
   - Query aliases from the exact native AniList work and staff IDs.
   - Preserve each credit's role (author vs artist) and exact native person identity.
   - Use aliases only to corroborate an already published crosswalk or resolve a name conflict. Never persist an alias as a new canonical credit, create a provider ID, or establish an identity by alias alone.
   - Distinguish two different people credited on the same work; pairwise overlap with a multi-creator work is not proof that two names are aliases of the same person.

2. **Kitsu creator evidence**
   - Exercise the public REST include `staff.person`; use legacy `mangaStaff.person` only after an explicit unsupported-include response (HTTP 400/422).
   - Do not fall back after 401/403, 429, network/deadline failure, malformed JSON, or contradictory ownership evidence.
   - Require exact work ownership, bounded complete staff records, valid string fields, and role-consistent credits.

3. **Kitsu → AniList → MAL identity bridge**
   - Verify the exact Kitsu-to-AniList and AniList-to-MAL IDs against one unique native AniList record; reject competing native bridge snapshots and contradictory peer claims.
   - The one-day publication-date exception is limited to directly adjacent dates in the same year, with compatible format/title/origin, positive matching chapter extent, and same-role creator evidence tied to the same native person.
   - Conflicting native chapter/volume extents, creator identities, dates, formats, titles, or crosswalks remain quarantined. Do not use title similarity, arrival order, ratings, or chapter counts alone to select an identity.

4. **Consistent reconciliation**
   - Exercise the same verified creator/crosswalk comparator in preliminary adjudication and final consolidation, under all six arrival orders of three catalogs.
   - Preserve independently valid pairs when a third provider's claim conflicts; quarantine only the affected edge/group rather than deleting unrelated evidence.
   - Keep native provider IDs and all rejection reasons available for adjudication.

## Required evidence in the Smoke report

For every candidate and work, retain bounded, sanitized evidence for:
- Exact provider + provider item ID, native primary title and title map.
- Native author and artist credits as separate roles.
- Published external IDs/crosswalk claims and their verification scope.
- Format, publication date, positive chapter/volume extents when supplied, and origin evidence.
- `identityConflict` / quarantine state and the stage that accepted or rejected the association.
- Creator-alias acquisition outcome (`SUCCEEDED`, `EMPTY`, `REJECTED`, `TIMEOUT`, `FAILED`) and bounded counts, without exporting creator names or raw staff payloads.
- Source association verification, edition qualification, source, language/facet, and operation correlation as separate fields.

`VERIFIED` remains scoped to the exact provider + item ID; it does not certify cross-provider bibliographic identity. Work identity, edition identity, source chapter inventory, durable technical inventory, and Reader page delivery are separate gates. A cursor terminal or a technical inventory receipt is not editorial proof.

## Smoke7 ambiguous set to re-evaluate

- The Witch and the Beast
- Smoking Behind the Supermarket with You
- A Man and His Cat
- The Lady and the Beast
- The Makeup Remover
- Like Wind on a Dry Branch
- My S-Class Hunters
- Cheolsu Saves the World
- Song of the Sky Pacers
- The King's Avatar
- My Wife Is a Demon Queen
- The Demon King Who Lost His Job
- Blades of the Guardians

For each, report the exact native candidates and IDs, evidence fetched, alias query outcome, accepted identity group or precise quarantine reason. If evidence is still insufficient, keep it ambiguous. Do not manufacture a positive match to improve the pass rate.

## Acceptance and reporting

- Run the same 40 works and compare with Smoke7's 27/40 bibliography baseline.
- Report resolved, still ambiguous, rejected, and not attempted separately; never count a skipped, failed, or incomplete provider response as a negative identity match.
- Report the alias/crosswalk path that enabled each new resolution and the native evidence that independently supports it.
- Confirm negative controls still reject wrong work IDs, wrong roles, different creators on one work, conflicting extents, two-day date drift, duplicate/competing bridge records, and contradictory crosswalks.
- Keep WEBTOON/WebComics response-shape and access diagnostics separate from bibliography outcomes. No challenge bypass, access-policy relaxation, or raw HTML export.
- Do not call a work bibliographically resolved merely because chapters, inventory rows, a technical receipt, or Reader page references exist.

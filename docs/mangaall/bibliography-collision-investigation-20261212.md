# MangaALL bibliography collision investigation — 2026-12-12

## Scope

This note records the four same-format bibliography collisions observed in the 40-work code13 smoke archive. The rule remains fail-closed: **do not choose or merge an edition from title equality alone**.

The archive was inspected directly from `tsuzuki2(1).zip` (`smoke-report.json`, `catalog.jsonl`, and `runtime.jsonl`). It predates the current smoke-report evidence contract and does not contain the exact primary provider IDs or creator names needed to adjudicate these cases.

## Evidence in the code13 archive

| Query | Reader-eligible candidates in the report | What the archive actually establishes |
|---|---|---|
| The Fable | 2 × MAL / MANGA | Both exact-title candidates are conflict-free. Each has one creator and one artist; published-identity counts are 2 and 1. Names and IDs are absent. |
| My Wife Is a Demon Queen | Kitsu / MANHUA; MangaUpdates / MANHUA | Both exact-title candidates are conflict-free. Each has one published identity, but neither reports creators or artists. |
| Please Take My Brother Away | MangaUpdates / MANHUA; MAL / MANHUA; plus Kitsu / NOVEL | The Kitsu novel is identity-conflicted and is not a reader-format candidate. The two manhua candidates remain ambiguous. MAL reports one creator, one artist and two published identities; MangaUpdates reports no creator/artist evidence. The MAL display title is `Kuai Ba Wo Ge Dai Zou`. |
| A Man and His Cat | MAL / MANGA; Kitsu / MANGA | Both exact-title candidates are conflict-free. MAL reports one creator, one artist and two published identities; Kitsu reports no creator/artist evidence. Both display as `Ojisama to Neko`. |

The report's `catalogItemRef` values are pseudonymous references, not provider IDs. `publishedIdentityCount` is only a count. The `catalog_rating_values` field in catalog telemetry records rating evidence; its numeric values must not be interpreted as provider IDs. Consequently, the old archive cannot establish which source record is the intended edition, nor can it safely prove a cross-provider identity.

## Code changes for the next smoke

The Host branch now emits smoke-report schema **v4** for new runs while retaining schema-v2 and schema-v3 decoding for existing journals.

Each bibliography candidate now records:

- exact primary `providerItemId`, separately from cross-provider `publishedIdentities`;
- source title and bounded source title-map entries, alongside the display title and match basis;
- creator/artist names, format, dates, chapters/volumes, country/status, publishers, magazines, demographics, genres and tags;
- a bounded metadata-detail result for unresolved same-format candidate sets, including the detail endpoint's title map, identity-conflict flag, publishers, magazines, demographics, genres and tags.

For an ambiguous set, the probe requests details only from the matching metadata provider and only by the candidate's exact primary provider ID. It accepts detail evidence only when both provider and provider ID match the search candidate. A mismatch is recorded as a mismatch and its returned identity/title map are retained for diagnosis; its creators and crosswalks are not adopted. `VERIFIED` means only that provider and primary item ID match; it is not a cross-provider bibliographic identity proof. Schema-v2/v3 detail entries decode with `verificationScope` and `identityConflict` unset because those fields were not recorded then; schema v4 writes them explicitly.

The detail stage is bounded to four candidates per work, 2 seconds per candidate and 9 seconds per stage. Each candidate result is checkpointed immediately, so an outer timeout does not discard detail evidence already accepted. This stage is diagnostic only: it does not select a candidate, create a canonical binding, merge catalog identities or publish a crosswalk.

## External catalog cross-checks — 2026-12-12

These are independently checked canonical references, **not** provider IDs recovered from the old code13 smoke archive. They establish the intended works and published crosswalks for the next investigation; they do not prove which old smoke row represented each work.

| Work | Canonical published IDs and Kitsu mappings | Creator evidence | Reader-source reference |
|---|---|---|---|
| The Fable | Kitsu `35659` → MAL `87844`, AniList `94490`; MangaDex `5209fe10-4a14-403f-8837-2ccf8cced253` | Katsuhisa Minami (story and art); Japanese title `ザ・ファブル` | MangaDot `606` |
| My Wife Is a Demon Queen | Kitsu `54378` → AniList `107966`, MangaUpdates `152873`; MangaDex `16800ea3-d7cb-4a03-801e-bfbb4dc12bea`; Tencent `634724` | Rong Rong (story), DW (art); Chinese title `我老婆是魔王大人` | MangaFire `4q4nj`; MangaDot `5185` |
| Please Take My Brother Away | Kitsu `39698` → MAL `104937`, AniList `98808`; MangaDex `4002af95-b501-4cce-b1bd-ccf0b21d5bdc`; Kuaikan topic `116` | Ling You and Xi Liu (story), Ling You (art); Chinese title `快把我哥带走` | MangaDot `28557` |
| A Man and His Cat | Kitsu `40691` → AniList `101176`, MangaUpdates `147214`; MAL `112774`; MangaDex `8cc979c5-9c2d-4c16-9e83-e0a30dbcc6c7` | Umi Sakurai (story and art); Japanese title `おじさまと猫` | MangaDot `1551` |

Kitsu mapping evidence is available directly from its API:

- `https://kitsu.app/api/edge/manga/35659?include=mappings`
- `https://kitsu.app/api/edge/manga/54378?include=mappings`
- `https://kitsu.app/api/edge/manga/39698?include=mappings`
- `https://kitsu.app/api/edge/manga/40691?include=mappings`

### What this changes

The Kitsu catalog adapter previously retained only `myanimelist/manga` mappings. It now preserves the exact, unique published IDs for `myanimelist/manga`, `anilist/manga` and `mangaupdates`. A mapping is accepted only when its relationship belongs to the Kitsu manga; an explicit backlink to another manga rejects it. If a provider has multiple distinct IDs, that provider mapping is omitted rather than guessed.

`KitsuIntegrationProvider` now uses those supported published IDs for identity resolution and verified rating lookup, rather than treating MAL as the only possible bridge. Items already marked with an identity conflict are not used for crosswalk or verified-rating resolution. No title-only crosswalk is created.

The synthetic `My Wife Is a Demon Queen` report fixture previously included `mal:87844`. That was incorrect: `87844` is The Fable. The fixture now records the Kitsu-published `anilist:107966` and `mangaupdates:152873` mappings instead.

### Per-collision disposition

- **The Fable:** Kitsu's mapping identifies the original as MAL `87844` / AniList `94490`. Other Fable-branded sequels and spin-offs have their own published identities. The two old MAL candidates still need their actual primary IDs from the next smoke; same creator and same display title are not sufficient.
- **My Wife Is a Demon Queen:** Kitsu `54378` publishes both AniList `107966` and MangaUpdates `152873`. The new adapter should connect the Kitsu and MangaUpdates records when the MangaUpdates candidate is `152873`. There is no verified MAL ID for this work in the Kitsu mapping.
- **Please Take My Brother Away:** Kitsu `39698` publishes MAL `104937` and AniList `98808`. AniList `3787` is not an alternate record for this work; it identifies the unrelated OVA *The Supergal*. The Kitsu novel candidate from the old smoke remains excluded and identity-conflicted. The MangaUpdates manhua candidate still requires its exact ID and detail credits before any merge.
- **A Man and His Cat:** Kitsu `40691` publishes AniList `101176` and MangaUpdates `147214`, but no direct MAL mapping. If the MAL `112774` candidate carries either published bridge, the new Kitsu mapping support can connect them. Otherwise they remain separate until another published crosswalk is verified.
## Current disposition

- All four collisions remain unresolved on the old evidence.
- No candidate is selected by first-result order or title-only matching.
- No per-title hardcoded crosswalk or Reader permission was added. Kitsu now forwards only its exact, unique provider-published mappings; no identity is synthesized from title or creator similarity.
- The new code and regression tests have been committed with `[skip ci]`; CI and physical smoke have intentionally not been run. The next smoke must use the updated Host build and its schema-v4 report before any of these four cases can be adjudicated.

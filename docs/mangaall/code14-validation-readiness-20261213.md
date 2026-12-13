# Code14 cumulative validation readiness — 2026-12-13

Host candidate: `2ad1c3f5701c7132b516eb7e52e0f5f884c69d22` (or a descendant containing only this readiness document). Companion provider: `d1d11dd7bc46434d6350181617e4c6ab6317a745`, branch `diagnostics/mangaball-redirect-20261212`. No CI, compilation, publication or device smoke has been run for these revisions.

## Validation gates

1. Host: manually select CI v2.1 with mode **full** on `tsuzuki/mangaall-expansion-diagnostics-20261210`. Require formatting, Domain/Data/App/core regressions, compilation, migrations and applicable existing gates. Confirm actual tested SHA and required job results.
2. Provider: run the ordinary Provider CI against the pinned companion revision. Require the code14 exact unsigned package lane, expanded source regression suite, reviewed manifest delta and immutable signed sequence38 checks. The archive must remain unsigned and unpromoted. Record its SHA-256.
3. Exact package/Host compatibility: the existing `MangaAllCode14PackageIntegrationTest` requires `MANGAALL_CODE14_PACKAGE` and `MANGAALL_CODE14_SHA256` for the actual archive from gate 2. In a reviewed test environment execute `:app:testDebugUnitTest --tests '*MangaAllCode14PackageIntegrationTest'` with those inputs. Require one executed test, zero skips/failures/errors, and the `CODE14_REAL_PACKAGE_INSTALL=PASS` marker with the matching digest. Ordinary full Host CI alone does not satisfy this gate if the optional test is skipped. The workflow wiring was not applied; an authorized maintainer must arrange the exact-package test. The fixture uses an ephemeral test trust root, not the production signing key.
4. Only after the automated results are reviewed, plan a separately authorized physical smoke using the actual code14 candidate and updated Host. Replay the 40-work corpus and compare schema-v4 records with code13: identity, canonical chapters, source/facet counts, candidate loss, Reader delivery and log integrity. Reassess the four same-format bibliography collisions by exact IDs and evidence, not by title alone.

## Acceptance boundaries

The conventional CI can now be used to obtain the first complete compile/test evidence; the combined exact-package gate is still not automated. Green Host or Provider CI alone is not joint acceptance, nor evidence that sources work on device. Do not publish, sign, merge or relax access controls based on this document. No new expansion is part of this validation.

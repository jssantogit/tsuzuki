# MangaFire v2 session material

The Host obtains MangaFire v2 access material at runtime. Prefix, HMAC signing key and AES-GCM response key are read from the live site, following Keiyoushi `extensions-source` `src/all/mangafire/VrfSigner.kt` after:

- [PR 22118](https://github.com/keiyoushi/extensions-source/pull/22118) (v2 client, `8f3b1ea`)
- [PR 22137](https://github.com/keiyoushi/extensions-source/pull/22137) (read the site's rotating keys, `d39460e4`)

Older notes that forbade reading dynamic signing material are superseded by that owner decision. No signing or response key is hardcoded in Tsuzuki.

## Runtime path

1. `AndroidMangaFireV2MaterialSource` prefetches `https://mangafire.to/` when the Host source is created, and again when a MangaFire-enabled invocation starts. The fetch uses the app client, including Cloudflare clearance.
2. The homepage polyfill script URL is parsed.
3. A Host WebView loads the real `https://mangafire.to/` page, installs a document-start `SubtleCrypto.importKey` hook, and if the page itself does not sign a request, triggers the site signer. The captured `{ prefix, sign, data }` never enters diagnostics. Release builds keep the `@JavascriptInterface` bridge methods so R8 cannot delete `postMessage`.
4. `CachedMangaFireV2MaterialSource` keeps the snapshot for a 10-minute validity window. A provider request may wait only for its own deadline; cancelling that wait does not cancel the shared load.
5. The signed API hop reuses the app User-Agent and MangaFire clearance cookies.
6. A `403` body containing `"key_retired"` invalidates the cache, reloads material, and retries the signed request once.
7. If material is genuinely unavailable, the existing `ACCESS_PREREQUISITE_MISSING` path still maps to `AUTH_REQUIRED` and is not retryable.
8. Detailed capture records `mangafire_v2_material` started, succeeded, or failed events with stage, source, duration, and a closed failure code. Keys and cookies are never recorded.

The Provider script never receives the keys. AppBindings injects the source into `ProviderHostInvocationFactory`; the factory attaches it only when `mangaFireV2Enabled` is true.

## Out of scope for this Host change

The published MangaALL `code19` package is unchanged. Keiyoushi `ChallengeSolverInterceptor` handles only a `captcha_required` JSON response, and only when the extension setting to solve that captcha is on; it is not the Cloudflare challenge path. Physical-device smoke is still required for live SEARCH and READER_ACCESS.

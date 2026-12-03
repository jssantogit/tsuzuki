<div align="center">

  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/brand/tsuzuki-lockup-paper.svg">
    <source media="(prefers-color-scheme: light)" srcset="docs/brand/tsuzuki-lockup.svg">
    <img src="docs/brand/tsuzuki-lockup.svg" alt="Tsuzuki" width="460">
  </picture>

  <p>
    A free, open-source Android manga reader built around one unified library.
    <br />
    Bring your own sources. Tsuzuki keeps works, metadata, chapters, ratings and reading progress coherent across them.
  </p>

  [Source code](https://github.com/jssantogit/tsuzuki) · [Development builds](https://github.com/jssantogit/tsuzuki/actions/workflows/apk.yml) · [Issues](https://github.com/jssantogit/tsuzuki/issues)

</div>

## Get Tsuzuki

Tsuzuki is under active development and does not yet have a stable public release channel.

Development APKs are produced by the repository's signed [APK Build workflow](https://github.com/jssantogit/tsuzuki/actions/workflows/apk.yml) and should be treated as pre-release builds.

- Application ID: `app.tsuzuki`
- Minimum Android version: Android 8.0 (API 26)

Historical development builds used `app.mihon`. Android treats `app.tsuzuki` as a separate application, so existing private data does not migrate automatically. Export a compatible `.tachibk` backup from the older install and restore it in Tsuzuki.

## Build from source

```bash
git clone https://github.com/jssantogit/tsuzuki.git
cd tsuzuki
```

GitHub Actions is the authoritative validation environment for the project. See [CONTRIBUTING.md](./CONTRIBUTING.md) and `docs/superpowers/` for the current engineering constraints and implementation plans.

## Upstream and attribution

Tsuzuki is an independent project derived from [Mihon](https://github.com/mihonapp/mihon). Mihon remains a selective technical upstream for Android/Compose, Reader behavior, extension compatibility, security/dependency updates and other reusable fixes.

Existing upstream copyrights, attribution and third-party license obligations are preserved.

## ClearLogo artwork and attribution

ClearLogo artwork is resolved on demand from Wikimedia Commons only after the catalog's provider identifiers resolve to one unambiguous Wikidata work. The app keeps validated transparent thumbnails in private storage rather than bundling a fixed logo set.

The interface intentionally displays only the artwork, without overlaying author, license, trademark or source-page text. Each cached record retains its Commons file page, source image URL, license, creator/credit metadata and trademark signal for traceability. The individual Commons file page remains the authoritative source for reuse conditions; a public-domain text-logo designation does not automatically remove trademark considerations.

Examples covered by the live ClearLogo validation:

- [Bleach (manga) Logo.png](https://commons.wikimedia.org/wiki/File:Bleach_(manga)_Logo.png) — Tite Kubo; marked public domain as a text logo.
- [Chainsaw Man logo.png](https://commons.wikimedia.org/wiki/File:Chainsaw_Man_logo.png) — Tatsuki Fujimoto; marked public domain as a text logo, with a trademark notice.
- [Naruto logo.svg](https://commons.wikimedia.org/wiki/File:Naruto_logo.svg) — the existing live-resolution reference.
- [Mashle manga logo.svg](https://commons.wikimedia.org/wiki/File:Mashle_manga_logo.svg) — Hajime Kōmoto/Shueisha; Commons marks it as a public-domain text logo and includes a trademark notice.
- [Spy × Family logo.svg](https://commons.wikimedia.org/wiki/File:Spy_%C3%97_Family_logo.svg) — Tatsuya Endō/Shueisha and the SPY×FAMILY Production Committee; public-domain text-logo designation with a trademark notice.
- [My Hero Academia logo in Japan 20150106.png](https://commons.wikimedia.org/wiki/File:My_Hero_Academia_logo_in_Japan_20150106.png) — Kōhei Horikoshi/Shueisha; bilingual English/Japanese public-domain text logo with a trademark notice.

## Disclaimer

Tsuzuki does not host manga, comics or other third-party content. Content availability depends on the providers, sources and integrations configured by the user.

## License

[Apache License 2.0](./LICENSE)

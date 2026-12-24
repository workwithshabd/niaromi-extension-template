# Niaromi Search Extension & Store Template

A standalone template for building a [Niaromi](https://github.com/workwithshabd/niaromi) / Aniyomi-compatible **Watch extension** and hosting your own **custom extension store**.

Whenever a user searches in [Niaromi](https://github.com/workwithshabd/niaromi), the extension URL-encodes the search query, fills `{query}` (and optionally `{page}`) into your search URL template, fetches the response over HTTPS, parses either **JSON** or **HTML** results, and loads item details, episodes, and direct playable media URLs (`.mp4`, `.m3u8`, or `.mpd`).

> Intended for websites, APIs, and media catalogs you own or are authorized to stream (for example, self-hosted libraries or public-domain / open-movie archives).

## Structure

```text
extension-template/
├── build.gradle.kts
├── settings.gradle.kts
├── repo/
│   ├── apk/                  # Put your signed extension APK here
│   └── index.min.json        # Extension store index read by Niaromi
└── src/main/
    ├── AndroidManifest.xml
    └── kotlin/eu/kanade/tachiyomi/animeextension/en/searchtemplate/
        └── SearchEngineTemplate.kt
```

## 1. Configure your website

Open `src/main/kotlin/eu/kanade/tachiyomi/animeextension/en/searchtemplate/SearchEngineTemplate.kt` and update the default constants (or change them later inside the extension's **Settings** screen in Niaromi):

- `DEFAULT_BASE_URL` — HTTPS root of your site (e.g. `https://example.org`).
- `DEFAULT_SEARCH_URL` — search URL containing `{query}` and optional `{page}`, e.g.:
  - `https://example.org/search?q={query}&page={page}`
  - `https://example.org/api/search?term={query}`
- `DEFAULT_POPULAR_URL` — URL used when browsing Popular (leave blank to reuse search with an empty query).
- **JSON mode:** expects either a top-level array or an object containing `results` or `items`, where each entry exposes `title` (or `name`), `url` (or `link`/`id`), and optional `thumbnail` (or `image`/`poster`). Item/episode responses may return `episodes` (array of `{ name, url }`) and `videos` (array of `{ url, quality }`) or a single `videoUrl` / `url`.
- **HTML mode:** customize the CSS selectors (`itemSelector`, `titleSelector`, `linkSelector`, `thumbnailSelector`, `nextPageSelector`, `episodeSelector`, `videoSelector`) to match your page markup.

## 2. Match Niaromi's store requirements

Niaromi reads `index.min.json` over HTTPS (`AnimeIndex.kt` and `AnimeExtensions.kt`):

- Your APK package name (`applicationId`) **must** contain `.animeextension.` (or declare `lib >= 14`).
- `AndroidManifest.xml` **must** declare `<uses-feature android:name="tachiyomi.animeextension" />` and `<meta-data android:name="tachiyomi.animeextension.class" ... />`.
- All repository and APK URLs **must** use `https://`.
- The APK must be signed with your keystore; Niaromi verifies the certificate signature before trusting and loading it.

## 3. Publish as a standalone GitHub repo

1. Copy this `extension-template/` directory into its own GitHub repository.
2. Build and sign the release APK (passing your own `extensions-lib` dependency and signing keystore), then place it in `repo/apk/`.
3. Update `repo/index.min.json` with your `name`, `pkg`, `apk`, `lang`, `code`, `version`, and `sources` array.
4. Push to GitHub and add this URL in Niaromi (**Settings → Browse → Extension stores**):

```text
https://github.com/<your-username>/<your-repo>/tree/main/repo
```

Niaromi automatically converts GitHub `tree` / `blob` URLs to `raw.githubusercontent.com` and loads `index.min.json`.

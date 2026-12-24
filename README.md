# Niaromi Search Extension & Store Template

A standalone template for building a [Niaromi](https://github.com/workwithshabd/niaromi) / Aniyomi-compatible **Watch extension** and hosting your own **custom extension store**.

Includes two direct-stream sources:

1. **`SearchEngineTemplate`** — URL-encodes the user's search query, substitutes `{query}` (and optionally `{page}`) into your HTTPS search URL template, parses **JSON** or **HTML** results, and returns direct `.mp4` / `.m3u8` / `.mpd` links.
2. **`GoogleDriveSource`** — connects to the official **Google Drive API v3** so users can search, stream, and download their own or authorized videos stored in Google Drive (supports both a Drive API key for link-shared files and an optional OAuth bearer token for private files, plus an optional folder URL/ID).

> Intended for websites, APIs, and media libraries you own or are authorized to stream (for example, your own Google Drive folder, self-hosted server, or public-domain / open-movie archives).

## Structure

```text
niaromi-extension-template/
├── build.gradle.kts
├── settings.gradle.kts
├── repo/
│   ├── apk/                  # Put your signed extension APK here
│   └── index.min.json        # Extension store index read by Niaromi
└── src/main/
    ├── AndroidManifest.xml
    └── kotlin/eu/kanade/tachiyomi/animeextension/en/searchtemplate/
        ├── SearchEngineTemplate.kt
        └── GoogleDriveSource.kt
```

## 1. Set up Google Drive source

1. Enable **Google Drive API** in Google Cloud Console and create an API key (never commit keys to Git).
2. In Niaromi, open the **Google Drive** extension's **Settings**:
   - **Google Drive API key** — required for link-shared files (`Anyone with the link`).
   - **Folder ID or folder URL (optional)** — paste either the folder ID or full `https://drive.google.com/drive/folders/...` link to restrict browsing and searching to that folder.
   - **OAuth bearer token (optional)** — only needed for private Drive files not shared by link.
3. Search any video filename in **Explore**; Niaromi queries `https://www.googleapis.com/drive/v3/files` and streams/downloads directly via `?alt=media`.

## 2. Configure the generic search template

Open `src/main/kotlin/eu/kanade/tachiyomi/animeextension/en/searchtemplate/SearchEngineTemplate.kt` and update the default constants (or change them later inside the extension's **Settings** screen in Niaromi):

- `DEFAULT_BASE_URL` — HTTPS root of your site (e.g. `https://example.org`).
- `DEFAULT_SEARCH_URL` — search URL containing `{query}` and optional `{page}`, e.g.:
  - `https://example.org/search?q={query}&page={page}`
  - `https://example.org/api/search?term={query}`
- `DEFAULT_POPULAR_URL` — URL used when browsing Popular (leave blank to reuse search with an empty query).
- **JSON mode:** expects either a top-level array or an object containing `results` or `items`, where each entry exposes `title` (or `name`), `url` (or `link`/`id`), and optional `thumbnail` (or `image`/`poster`). Item/episode responses may return `episodes` (array of `{ name, url }`) and `videos` (array of `{ url, quality }`) or a single `videoUrl` / `url`.
- **HTML mode:** customize the CSS selectors (`itemSelector`, `titleSelector`, `linkSelector`, `thumbnailSelector`, `nextPageSelector`, `episodeSelector`, `videoSelector`) to match your page markup.

## 3. Match Niaromi's store requirements

Niaromi reads `index.min.json` over HTTPS (`AnimeIndex.kt` and `AnimeExtensions.kt`):

- Your APK package name (`applicationId`) **must** contain `.animeextension.` (or declare `lib >= 14`).
- `AndroidManifest.xml` **must** declare `<uses-feature android:name="tachiyomi.animeextension" />` and `<meta-data android:name="tachiyomi.animeextension.class" ... />`.
- All repository and APK URLs **must** use `https://`.
- The APK must be signed with your keystore; Niaromi verifies the certificate signature before trusting and loading it.

## 4. Publish your store repo

1. Build and sign the release APK using your keystore env vars (`KEYSTORE_PATH`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`), then place it in `repo/apk/`.
2. Update `repo/index.min.json` if you change `name`, `pkg`, `apk`, `version`, or `sources`.
3. Push to GitHub and add this URL in Niaromi (**Settings → Browse → Extension stores**):

```text
https://github.com/<your-username>/<your-repo>/tree/main/repo
```

Niaromi automatically converts GitHub `tree` / `blob` URLs to `raw.githubusercontent.com` and loads `index.min.json`.

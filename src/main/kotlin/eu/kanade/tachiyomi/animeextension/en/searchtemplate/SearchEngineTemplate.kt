package eu.kanade.tachiyomi.animeextension.en.searchtemplate

import android.content.SharedPreferences
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.PreferenceScreen
import eu.kanade.tachiyomi.animesource.ConfigurableAnimeSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.awaitSuccess
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.net.URLEncoder

/**
 * Search-driven Watch extension template.
 *
 * When a user searches in Niaromi, [buildSearchUrl] URL-encodes the query and substitutes
 * `{query}` and `{page}` into the configured search URL template, then parses either a JSON
 * API response or an HTML search results page.
 */
class SearchEngineTemplate :
    AnimeHttpSource(),
    ConfigurableAnimeSource {

    override val name = "Search Template"
    override val lang = "en"
    override val supportsLatest = true

    private val preferences: SharedPreferences by lazy { getSourcePreferences() }

    override val baseUrl: String
        get() = preferences.getString(PREF_BASE_URL, DEFAULT_BASE_URL)
            ?.trim()
            ?.trimEnd('/')
            ?.ifBlank { DEFAULT_BASE_URL }
            ?: DEFAULT_BASE_URL

    private val searchUrlTemplate: String
        get() = preferences.getString(PREF_SEARCH_URL, DEFAULT_SEARCH_URL)
            ?.trim()
            ?.ifBlank { DEFAULT_SEARCH_URL }
            ?: DEFAULT_SEARCH_URL

    private val popularUrlTemplate: String
        get() = preferences.getString(PREF_POPULAR_URL, DEFAULT_POPULAR_URL)
            ?.trim()
            .orEmpty()

    private val responseMode: String
        get() = preferences.getString(PREF_MODE, MODE_AUTO) ?: MODE_AUTO

    override suspend fun getPopularAnime(page: Int): AnimesPage {
        val template = popularUrlTemplate.ifBlank { searchUrlTemplate }
        val url = buildSearchUrl(template, query = "", page = page)
        return client.newCall(GET(url, headers)).awaitSuccess().use(::parseSearchResponse)
    }

    override suspend fun getLatestUpdates(page: Int): AnimesPage = getPopularAnime(page)

    override suspend fun getSearchAnime(
        page: Int,
        query: String,
        filters: AnimeFilterList,
    ): AnimesPage {
        val url = buildSearchUrl(searchUrlTemplate, query = query, page = page)
        return client.newCall(GET(url, headers)).awaitSuccess().use(::parseSearchResponse)
    }

    override suspend fun getAnimeDetails(anime: SAnime): SAnime {
        val url = resolveUrl(anime.url)
        return client.newCall(GET(url, headers)).awaitSuccess().use { response ->
            val body = response.body.string()
            val contentType = response.header("Content-Type").orEmpty()
            if (isJson(contentType, body)) {
                val obj = JSONObject(body)
                anime.apply {
                    title = obj.optString("title", obj.optString("name", anime.title))
                    description = obj.optString("description", obj.optString("overview", anime.description))
                    thumbnail_url = obj.optString("thumbnail", obj.optString("image", anime.thumbnail_url))
                        .takeIf(String::isNotBlank)
                        ?.let(::resolveUrl)
                    genre = obj.optJSONArray("genres")?.let { array ->
                        (0 until array.length()).mapNotNull { idx ->
                            array.optString(idx).takeIf(String::isNotBlank)
                        }.joinToString(", ")
                    } ?: anime.genre
                    initialized = true
                }
            } else {
                val doc = Jsoup.parse(body, url)
                anime.apply {
                    title = doc.selectFirst("h1, meta[property=og:title]")
                        ?.let { it.attr("content").ifBlank { it.text() } }
                        ?.takeIf(String::isNotBlank)
                        ?: anime.title
                    description = doc.selectFirst("meta[property=og:description], meta[name=description], p")
                        ?.let { it.attr("content").ifBlank { it.text() } }
                        ?.takeIf(String::isNotBlank)
                        ?: anime.description
                    thumbnail_url = doc.selectFirst("meta[property=og:image]")
                        ?.attr("content")
                        ?.takeIf(String::isNotBlank)
                        ?.let(::resolveUrl)
                        ?: anime.thumbnail_url
                    initialized = true
                }
            }
        }
    }

    override suspend fun getEpisodeList(anime: SAnime): List<SEpisode> {
        val url = resolveUrl(anime.url)
        return client.newCall(GET(url, headers)).awaitSuccess().use { response ->
            val body = response.body.string()
            val contentType = response.header("Content-Type").orEmpty()
            if (isJson(contentType, body)) {
                parseJsonEpisodes(body, fallbackUrl = url, fallbackTitle = anime.title)
            } else {
                parseHtmlEpisodes(body, pageUrl = url, fallbackTitle = anime.title)
            }
        }
    }

    override suspend fun getVideoList(episode: SEpisode): List<Video> {
        val url = resolveUrl(episode.url)
        if (isDirectMediaUrl(url)) {
            return listOf(Video(videoUrl = url, videoTitle = episode.name, headers = headers))
        }
        return client.newCall(GET(url, headers)).awaitSuccess().use { response ->
            val body = response.body.string()
            val contentType = response.header("Content-Type").orEmpty()
            if (isJson(contentType, body)) {
                parseJsonVideos(body)
            } else {
                parseHtmlVideos(body, pageUrl = url)
            }
        }
    }

    private fun parseSearchResponse(response: Response): AnimesPage {
        val pageUrl = response.request.url.toString()
        val body = response.body.string()
        val contentType = response.header("Content-Type").orEmpty()
        return if (isJson(contentType, body)) {
            parseJsonSearch(body)
        } else {
            parseHtmlSearch(body, pageUrl)
        }
    }

    private fun parseJsonSearch(body: String): AnimesPage {
        val trimmed = body.trim()
        val items: JSONArray
        val hasNextPage: Boolean
        if (trimmed.startsWith("[")) {
            items = JSONArray(trimmed)
            hasNextPage = false
        } else {
            val root = JSONObject(trimmed)
            items = root.optJSONArray("results")
                ?: root.optJSONArray("items")
                ?: root.optJSONArray("data")
                ?: JSONArray()
            hasNextPage = root.optBoolean("hasNextPage", false) || root.optBoolean("has_more", false)
        }
        val list = (0 until items.length()).mapNotNull { idx ->
            val obj = items.optJSONObject(idx) ?: return@mapNotNull null
            val rawTitle = obj.optString("title").ifBlank { obj.optString("name") }
            val rawUrl = obj.optString("url")
                .ifBlank { obj.optString("link") }
                .ifBlank { obj.optString("href") }
            if (rawTitle.isBlank() || rawUrl.isBlank()) return@mapNotNull null
            SAnime.create().apply {
                title = rawTitle
                url = toRelativeOrAbsolute(rawUrl)
                thumbnail_url = obj.optString("thumbnail")
                    .ifBlank { obj.optString("image") }
                    .ifBlank { obj.optString("poster") }
                    .takeIf(String::isNotBlank)
                    ?.let(::resolveUrl)
            }
        }
        return AnimesPage(list, hasNextPage)
    }

    private fun parseHtmlSearch(body: String, pageUrl: String): AnimesPage {
        val doc = Jsoup.parse(body, pageUrl)
        val itemSelector = pref(PREF_ITEM_SELECTOR, DEFAULT_ITEM_SELECTOR)
        val titleSelector = pref(PREF_TITLE_SELECTOR, DEFAULT_TITLE_SELECTOR)
        val linkSelector = pref(PREF_LINK_SELECTOR, DEFAULT_LINK_SELECTOR)
        val thumbSelector = pref(PREF_THUMB_SELECTOR, DEFAULT_THUMB_SELECTOR)
        val nextSelector = pref(PREF_NEXT_SELECTOR, DEFAULT_NEXT_SELECTOR)

        val items = doc.select(itemSelector).mapNotNull { element ->
            val linkEl = element.selectFirst(linkSelector) ?: element.takeIf { it.tagName() == "a" }
            val href = linkEl?.absUrl("href").orEmpty().ifBlank { linkEl?.attr("href").orEmpty() }
            val rawTitle = element.selectFirst(titleSelector)?.text().orEmpty()
                .ifBlank { linkEl?.attr("title").orEmpty() }
                .ifBlank { linkEl?.text().orEmpty() }
            if (rawTitle.isBlank() || href.isBlank()) return@mapNotNull null
            val thumb = element.selectFirst(thumbSelector)
                ?.let { it.absUrl("src").ifBlank { it.attr("data-src") }.ifBlank { it.attr("src") } }
                ?.takeIf(String::isNotBlank)
                ?.let(::resolveUrl)
            SAnime.create().apply {
                title = rawTitle
                url = toRelativeOrAbsolute(href)
                thumbnail_url = thumb
            }
        }
        val hasNextPage = nextSelector.isNotBlank() && doc.selectFirst(nextSelector) != null
        return AnimesPage(items, hasNextPage)
    }

    private fun parseJsonEpisodes(body: String, fallbackUrl: String, fallbackTitle: String): List<SEpisode> {
        val root = JSONObject(body)
        val episodes = root.optJSONArray("episodes")
        if (episodes != null && episodes.length() > 0) {
            return (0 until episodes.length()).mapNotNull { idx ->
                val obj = episodes.optJSONObject(idx) ?: return@mapNotNull null
                val rawUrl = obj.optString("url").ifBlank { obj.optString("link") }
                if (rawUrl.isBlank()) return@mapNotNull null
                SEpisode.create().apply {
                    name = obj.optString("name", obj.optString("title", "Episode ${idx + 1}"))
                    url = toRelativeOrAbsolute(rawUrl)
                    episode_number = obj.optDouble("number", (idx + 1).toDouble()).toFloat()
                }
            }
        }
        return listOf(
            SEpisode.create().apply {
                name = fallbackTitle.ifBlank { "Watch" }
                url = toRelativeOrAbsolute(fallbackUrl)
                episode_number = 1f
            },
        )
    }

    private fun parseHtmlEpisodes(body: String, pageUrl: String, fallbackTitle: String): List<SEpisode> {
        val doc = Jsoup.parse(body, pageUrl)
        val selector = pref(PREF_EPISODE_SELECTOR, DEFAULT_EPISODE_SELECTOR)
        val parsed = if (selector.isNotBlank()) {
            doc.select(selector).mapIndexedNotNull { idx, el ->
                val href = el.absUrl("href").ifBlank { el.attr("href") }
                if (href.isBlank()) return@mapIndexedNotNull null
                SEpisode.create().apply {
                    name = el.text().trim().ifBlank { "Episode ${idx + 1}" }
                    url = toRelativeOrAbsolute(href)
                    episode_number = (idx + 1).toFloat()
                }
            }
        } else {
            emptyList()
        }
        return parsed.ifEmpty {
            listOf(
                SEpisode.create().apply {
                    name = fallbackTitle.ifBlank { "Watch" }
                    url = toRelativeOrAbsolute(pageUrl)
                    episode_number = 1f
                },
            )
        }
    }

    private fun parseJsonVideos(body: String): List<Video> {
        val root = JSONObject(body)
        val videos = root.optJSONArray("videos") ?: root.optJSONArray("sources")
        if (videos != null) {
            return (0 until videos.length()).mapNotNull { idx ->
                val obj = videos.optJSONObject(idx) ?: return@mapNotNull null
                val streamUrl = obj.optString("url").ifBlank { obj.optString("videoUrl") }
                if (!streamUrl.startsWith("https://")) return@mapNotNull null
                val label = obj.optString("quality", obj.optString("label", "Default"))
                Video(videoUrl = streamUrl, videoTitle = label, headers = headers)
            }
        }
        val single = root.optString("videoUrl").ifBlank { root.optString("url") }
        return if (single.startsWith("https://")) {
            listOf(Video(videoUrl = single, videoTitle = "Default", headers = headers))
        } else {
            emptyList()
        }
    }

    private fun parseHtmlVideos(body: String, pageUrl: String): List<Video> {
        val doc = Jsoup.parse(body, pageUrl)
        val selector = pref(PREF_VIDEO_SELECTOR, DEFAULT_VIDEO_SELECTOR)
        return doc.select(selector).mapNotNull { el ->
            val src = el.absUrl("src").ifBlank { el.attr("src") }
            if (!src.startsWith("https://")) return@mapNotNull null
            val label = el.attr("label").ifBlank { el.attr("data-quality") }.ifBlank { "Default" }
            Video(videoUrl = src, videoTitle = label, headers = headers)
        }.distinctBy { it.videoUrl }
    }

    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        val context = screen.context
        screen.addPreference(
            EditTextPreference(context).apply {
                key = PREF_BASE_URL
                title = "Base URL"
                summary = baseUrl
                setDefaultValue(DEFAULT_BASE_URL)
                setOnPreferenceChangeListener { _, newValue ->
                    summary = newValue.toString()
                    true
                }
            },
        )
        screen.addPreference(
            EditTextPreference(context).apply {
                key = PREF_SEARCH_URL
                title = "Search URL template"
                summary = "Use {query} and optional {page}"
                setDefaultValue(DEFAULT_SEARCH_URL)
            },
        )
        screen.addPreference(
            EditTextPreference(context).apply {
                key = PREF_POPULAR_URL
                title = "Popular URL template (optional)"
                summary = "Leave blank to reuse the search template"
                setDefaultValue(DEFAULT_POPULAR_URL)
            },
        )
        screen.addPreference(
            ListPreference(context).apply {
                key = PREF_MODE
                title = "Response format"
                entries = arrayOf("Auto-detect", "JSON API", "HTML page")
                entryValues = arrayOf(MODE_AUTO, MODE_JSON, MODE_HTML)
                setDefaultValue(MODE_AUTO)
                summary = "%s"
            },
        )
        screen.addPreference(
            EditTextPreference(context).apply {
                key = PREF_ITEM_SELECTOR
                title = "HTML item selector"
                setDefaultValue(DEFAULT_ITEM_SELECTOR)
                summary = pref(PREF_ITEM_SELECTOR, DEFAULT_ITEM_SELECTOR)
            },
        )
        screen.addPreference(
            EditTextPreference(context).apply {
                key = PREF_VIDEO_SELECTOR
                title = "HTML video selector"
                setDefaultValue(DEFAULT_VIDEO_SELECTOR)
                summary = pref(PREF_VIDEO_SELECTOR, DEFAULT_VIDEO_SELECTOR)
            },
        )
    }

    internal fun buildSearchUrl(template: String, query: String, page: Int): HttpUrl {
        val encoded = URLEncoder.encode(query.trim(), Charsets.UTF_8.name())
        val raw = template
            .replace("{query}", encoded)
            .replace("{page}", page.toString())
        val resolved = if (raw.startsWith("https://") || raw.startsWith("http://")) {
            raw
        } else {
            "$baseUrl/${raw.trimStart('/')}"
        }
        val parsed = requireNotNull(resolved.toHttpUrlOrNull()) { "Invalid search URL: $resolved" }
        require(parsed.isHttps) { "Search URL must use HTTPS" }
        return parsed
    }

    private fun isJson(contentType: String, body: String): Boolean = when (responseMode) {
        MODE_JSON -> true
        MODE_HTML -> false
        else -> contentType.contains("json", ignoreCase = true) ||
            body.trimStart().startsWith("{") ||
            body.trimStart().startsWith("[")
    }

    private fun isDirectMediaUrl(url: String): Boolean {
        val clean = url.substringBefore('?').lowercase()
        return clean.endsWith(".mp4") || clean.endsWith(".m3u8") || clean.endsWith(".mpd")
    }

    private fun resolveUrl(raw: String): String {
        if (raw.startsWith("https://") || raw.startsWith("http://")) return raw
        return "$baseUrl/${raw.trimStart('/')}"
    }

    private fun toRelativeOrAbsolute(raw: String): String =
        if (raw.startsWith(baseUrl)) raw.removePrefix(baseUrl).ifBlank { "/" } else raw

    private fun pref(key: String, default: String): String =
        preferences.getString(key, default)?.trim()?.ifBlank { default } ?: default

    companion object {
        private const val DEFAULT_BASE_URL = "https://example.org"
        private const val DEFAULT_SEARCH_URL = "https://example.org/search?q={query}&page={page}"
        private const val DEFAULT_POPULAR_URL = ""
        private const val DEFAULT_ITEM_SELECTOR = "article, .result-item, li.item"
        private const val DEFAULT_TITLE_SELECTOR = "h2, h3, .title"
        private const val DEFAULT_LINK_SELECTOR = "a[href]"
        private const val DEFAULT_THUMB_SELECTOR = "img"
        private const val DEFAULT_NEXT_SELECTOR = "a[rel=next], .next"
        private const val DEFAULT_EPISODE_SELECTOR = ".episode a[href], a.episode[href]"
        private const val DEFAULT_VIDEO_SELECTOR = "video source[src], video[src]"

        private const val MODE_AUTO = "auto"
        private const val MODE_JSON = "json"
        private const val MODE_HTML = "html"

        private const val PREF_BASE_URL = "base_url"
        private const val PREF_SEARCH_URL = "search_url"
        private const val PREF_POPULAR_URL = "popular_url"
        private const val PREF_MODE = "response_mode"
        private const val PREF_ITEM_SELECTOR = "item_selector"
        private const val PREF_TITLE_SELECTOR = "title_selector"
        private const val PREF_LINK_SELECTOR = "link_selector"
        private const val PREF_THUMB_SELECTOR = "thumb_selector"
        private const val PREF_NEXT_SELECTOR = "next_selector"
        private const val PREF_EPISODE_SELECTOR = "episode_selector"
        private const val PREF_VIDEO_SELECTOR = "video_selector"
    }
}

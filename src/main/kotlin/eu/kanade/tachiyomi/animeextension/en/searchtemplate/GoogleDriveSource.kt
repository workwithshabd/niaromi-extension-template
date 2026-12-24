package eu.kanade.tachiyomi.animeextension.en.searchtemplate

import android.content.SharedPreferences
import androidx.preference.EditTextPreference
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
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject

/**
 * Watch extension source for personal or authorized videos stored in Google Drive.
 *
 * Uses the official Google Drive API v3:
 * - List / Search: `https://www.googleapis.com/drive/v3/files`
 * - Direct media stream: `https://www.googleapis.com/drive/v3/files/{fileId}?alt=media`
 *
 * Configure your Drive API key (for link-shared files) or an OAuth bearer token (for private
 * files), plus an optional Folder ID, in the extension settings screen inside Niaromi.
 */
class GoogleDriveSource :
    AnimeHttpSource(),
    ConfigurableAnimeSource {

    override val name = "Google Drive"
    override val lang = "en"
    override val supportsLatest = true
    override val baseUrl = DRIVE_API_BASE

    private val preferences: SharedPreferences by lazy { getSourcePreferences() }
    private val pageTokens = mutableMapOf<String, String?>()

    private val apiKey: String
        get() = preferences.getString(PREF_API_KEY, "").orEmpty().trim()

    private val folderId: String
        get() = extractFolderId(preferences.getString(PREF_FOLDER_ID, "").orEmpty().trim())

    private val bearerToken: String
        get() = preferences.getString(PREF_BEARER_TOKEN, "").orEmpty().trim()

    private fun authHeaders(): Headers = Headers.Builder().apply {
        add("User-Agent", network.defaultUserAgentProvider())
        if (bearerToken.isNotBlank()) add("Authorization", "Bearer $bearerToken")
    }.build()

    override suspend fun getPopularAnime(page: Int): AnimesPage =
        queryFiles(query = "", orderBy = "name", page = page)

    override suspend fun getLatestUpdates(page: Int): AnimesPage =
        queryFiles(query = "", orderBy = "modifiedTime desc", page = page)

    override suspend fun getSearchAnime(
        page: Int,
        query: String,
        filters: AnimeFilterList,
    ): AnimesPage = queryFiles(query = query.trim(), orderBy = "name", page = page)

    private suspend fun queryFiles(query: String, orderBy: String, page: Int): AnimesPage {
        check(apiKey.isNotBlank() || bearerToken.isNotBlank()) {
            "Set a Google Drive API key or OAuth bearer token in extension settings"
        }
        val cacheKey = "$orderBy|$query|$folderId"
        if (page == 1) pageTokens.remove(cacheKey)
        val token = if (page > 1) pageTokens[cacheKey] else null
        if (page > 1 && token.isNullOrBlank()) return AnimesPage(emptyList(), hasNextPage = false)

        val url = buildFilesListUrl(
            query = query,
            folderId = folderId,
            apiKey = apiKey,
            orderBy = orderBy,
            pageToken = token,
        )
        return client.newCall(GET(url.toString(), authHeaders())).awaitSuccess().use { response ->
            val root = JSONObject(response.body.string())
            val nextToken = root.optString("nextPageToken").ifBlank { null }
            pageTokens[cacheKey] = nextToken
            val files = root.optJSONArray("files")
            val items = if (files != null) {
                (0 until files.length()).mapNotNull { idx ->
                    val file = files.optJSONObject(idx) ?: return@mapNotNull null
                    val id = file.optString("id")
                    val title = file.optString("name")
                    if (id.isBlank() || title.isBlank()) return@mapNotNull null
                    SAnime.create().apply {
                        this.title = title
                        this.url = id
                        this.thumbnail_url = file.optString("thumbnailLink").ifBlank { null }
                        this.description = buildDescription(file)
                    }
                }
            } else {
                emptyList()
            }
            AnimesPage(items, hasNextPage = nextToken != null)
        }
    }

    override suspend fun getAnimeDetails(anime: SAnime): SAnime {
        val fileId = anime.url.trim()
        val url = buildFileMetadataUrl(fileId = fileId, apiKey = apiKey)
        return client.newCall(GET(url.toString(), authHeaders())).awaitSuccess().use { response ->
            val file = JSONObject(response.body.string())
            anime.apply {
                title = file.optString("name", anime.title)
                thumbnail_url = file.optString("thumbnailLink").ifBlank { anime.thumbnail_url }
                description = buildDescription(file)
                initialized = true
            }
        }
    }

    override suspend fun getEpisodeList(anime: SAnime): List<SEpisode> = listOf(
        SEpisode.create().apply {
            name = anime.title.ifBlank { "Video" }
            url = anime.url.trim()
            episode_number = 1f
        },
    )

    override suspend fun getVideoList(episode: SEpisode): List<Video> {
        check(apiKey.isNotBlank() || bearerToken.isNotBlank()) {
            "Set a Google Drive API key or OAuth bearer token in extension settings"
        }
        val fileId = episode.url.trim()
        val mediaUrl = buildMediaUrl(fileId = fileId, apiKey = apiKey)
        return listOf(
            Video(
                videoUrl = mediaUrl.toString(),
                videoTitle = episode.name.ifBlank { "Original" },
                headers = authHeaders(),
            ),
        )
    }

    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        val context = screen.context
        screen.addPreference(
            EditTextPreference(context).apply {
                key = PREF_API_KEY
                title = "Google Drive API key"
                summary = if (apiKey.isBlank()) "Required for link-shared files" else "Configured"
                setOnPreferenceChangeListener { _, newValue ->
                    summary = if (newValue.toString().isBlank()) "Required for link-shared files" else "Configured"
                    true
                }
            },
        )
        screen.addPreference(
            EditTextPreference(context).apply {
                key = PREF_FOLDER_ID
                title = "Folder ID or folder URL (optional)"
                summary = folderId.ifBlank { "Searches all accessible videos" }
                setOnPreferenceChangeListener { _, newValue ->
                    val parsed = extractFolderId(newValue.toString())
                    summary = parsed.ifBlank { "Searches all accessible videos" }
                    true
                }
            },
        )
        screen.addPreference(
            EditTextPreference(context).apply {
                key = PREF_BEARER_TOKEN
                title = "OAuth bearer token (optional)"
                summary = if (bearerToken.isBlank()) "Needed only for private files" else "Configured"
                setOnPreferenceChangeListener { _, newValue ->
                    summary = if (newValue.toString().isBlank()) "Needed only for private files" else "Configured"
                    true
                }
            },
        )
    }

    internal fun buildFilesListUrl(
        query: String,
        folderId: String,
        apiKey: String,
        orderBy: String = "name",
        pageToken: String? = null,
    ): HttpUrl {
        val filters = mutableListOf(
            "mimeType contains 'video/'",
            "trashed = false",
        )
        if (folderId.isNotBlank()) {
            filters.add("'${escapeDriveQuery(folderId)}' in parents")
        }
        if (query.isNotBlank()) {
            filters.add("name contains '${escapeDriveQuery(query)}'")
        }
        return "$DRIVE_API_BASE/files".toHttpUrl().newBuilder()
            .addQueryParameter("q", filters.joinToString(" and "))
            .addQueryParameter("orderBy", orderBy)
            .addQueryParameter("pageSize", "30")
            .addQueryParameter("supportsAllDrives", "true")
            .addQueryParameter("includeItemsFromAllDrives", "true")
            .addQueryParameter(
                "fields",
                "nextPageToken,files(id,name,mimeType,size,thumbnailLink,description,videoMediaMetadata)",
            )
            .apply {
                if (apiKey.isNotBlank()) addQueryParameter("key", apiKey)
                if (!pageToken.isNullOrBlank()) addQueryParameter("pageToken", pageToken)
            }
            .build()
    }

    internal fun buildFileMetadataUrl(fileId: String, apiKey: String): HttpUrl =
        "$DRIVE_API_BASE/files/$fileId".toHttpUrl().newBuilder()
            .addQueryParameter("supportsAllDrives", "true")
            .addQueryParameter("fields", "id,name,mimeType,size,thumbnailLink,description,videoMediaMetadata")
            .apply { if (apiKey.isNotBlank()) addQueryParameter("key", apiKey) }
            .build()

    internal fun buildMediaUrl(fileId: String, apiKey: String): HttpUrl =
        "$DRIVE_API_BASE/files/$fileId".toHttpUrl().newBuilder()
            .addQueryParameter("alt", "media")
            .addQueryParameter("supportsAllDrives", "true")
            .apply { if (apiKey.isNotBlank()) addQueryParameter("key", apiKey) }
            .build()

    internal fun extractFolderId(input: String): String {
        val trimmed = input.trim()
        if (trimmed.isBlank()) return ""
        val match = Regex("""/folders/([a-zA-Z0-9_-]+)""").find(trimmed)
        return match?.groupValues?.get(1) ?: trimmed
    }

    private fun escapeDriveQuery(value: String): String =
        value.replace("\\", "\\\\").replace("'", "\\'")

    private fun buildDescription(file: JSONObject): String? {
        val lines = mutableListOf<String>()
        file.optString("description").takeIf(String::isNotBlank)?.let(lines::add)
        val meta = file.optJSONObject("videoMediaMetadata")
        if (meta != null) {
            val width = meta.optInt("width", 0)
            val height = meta.optInt("height", 0)
            if (width > 0 && height > 0) lines.add("Resolution: ${width}x$height")
            val durationMs = meta.optLong("durationMillis", 0L)
            if (durationMs > 0L) {
                val totalSeconds = durationMs / 1000L
                val minutes = totalSeconds / 60L
                val seconds = totalSeconds % 60L
                lines.add("Duration: $minutes:${seconds.toString().padStart(2, '0')}")
            }
        }
        val sizeBytes = file.optLong("size", 0L)
        if (sizeBytes > 0L) {
            lines.add("Size: ${"%.1f".format(sizeBytes / (1024.0 * 1024.0))} MB")
        }
        return lines.joinToString("\n").ifBlank { null }
    }

    companion object {
        private const val DRIVE_API_BASE = "https://www.googleapis.com/drive/v3"
        private const val PREF_API_KEY = "drive_api_key"
        private const val PREF_FOLDER_ID = "drive_folder_id"
        private const val PREF_BEARER_TOKEN = "drive_bearer_token"
    }
}

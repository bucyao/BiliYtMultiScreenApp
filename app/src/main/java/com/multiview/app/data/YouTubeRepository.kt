package com.multiview.app.data

import android.webkit.CookieManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.ProxySelector
import java.util.concurrent.TimeUnit

data class ParsedYouTubeLink(
    val videoId: String? = null,
    val playlistId: String? = null,
    val startSec: Int = 0,
    val isLiveHint: Boolean = false
)

class YouTubeRepository {

    companion object {
        const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/129.0.0.0 Safari/537.36"

        private val INVALID_YT_TITLES = setOf(
            "[deleted video]",
            "[private video]",
            "已删除的视频",
            "私享视频",
            "deleted video",
            "private video"
        )

        fun isInvalidYouTubeVideo(videoId: String, title: String, isPlayable: Boolean?): Boolean {
            if (videoId.isBlank()) return true
            if (isPlayable == false) return true
            val normalized = title.trim().lowercase()
            if (normalized in INVALID_YT_TITLES) return true
            return false
        }

        fun parseYouTubeUrl(raw: String): ParsedYouTubeLink? {
            val text = raw.trim()
            if (!text.contains("youtube.com", ignoreCase = true) &&
                !text.contains("youtu.be", ignoreCase = true)
            ) {
                return null
            }

            var videoId: String? = null
            var playlistId: String? = null
            var startSec = 0
            var isLiveHint = false

            // Extract list= parameter
            Regex("[?&]list=([A-Za-z0-9_-]+)").find(text)?.let {
                playlistId = it.groupValues[1]
            }

            // Extract t= or start= parameter (supports 90, 90s, 1m30s, 1h2m3s)
            Regex("[?&](?:t|start)=([0-9hmsHMS]+)").find(text)?.let {
                startSec = parseYouTubeTimeParam(it.groupValues[1])
            }

            // Extract videoId from various YouTube URL formats
            when {
                text.contains("youtu.be/", ignoreCase = true) -> {
                    Regex("youtu\\.be/([A-Za-z0-9_-]{11})").find(text)?.let {
                        videoId = it.groupValues[1]
                    }
                }

                text.contains("/shorts/", ignoreCase = true) -> {
                    Regex("/shorts/([A-Za-z0-9_-]{11})").find(text)?.let {
                        videoId = it.groupValues[1]
                    }
                }

                text.contains("/live/", ignoreCase = true) -> {
                    isLiveHint = true
                    Regex("/live/([A-Za-z0-9_-]{11})").find(text)?.let {
                        videoId = it.groupValues[1]
                    }
                }

                text.contains("/embed/", ignoreCase = true) -> {
                    Regex("/embed/([A-Za-z0-9_-]{11})").find(text)?.let {
                        videoId = it.groupValues[1]
                    }
                }

                else -> {
                    Regex("[?&]v=([A-Za-z0-9_-]{11})").find(text)?.let {
                        videoId = it.groupValues[1]
                    }
                }
            }

            if (videoId == null && playlistId == null) return null
            return ParsedYouTubeLink(
                videoId = videoId,
                playlistId = playlistId,
                startSec = startSec,
                isLiveHint = isLiveHint
            )
        }

        fun parseYouTubeTimeParam(raw: String): Int {
            val trimmed = raw.trim().lowercase()
            trimmed.toIntOrNull()?.let { return it.coerceAtLeast(0) }
            if (trimmed.endsWith("s") && trimmed.dropLast(1).toIntOrNull() != null) {
                return trimmed.dropLast(1).toInt().coerceAtLeast(0)
            }
            var total = 0
            Regex("(\\d+)h").find(trimmed)?.let { total += it.groupValues[1].toInt() * 3600 }
            Regex("(\\d+)m").find(trimmed)?.let { total += it.groupValues[1].toInt() * 60 }
            Regex("(\\d+)s").find(trimmed)?.let { total += it.groupValues[1].toInt() }
            return total.coerceAtLeast(0)
        }
    }

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val client: OkHttpClient = OkHttpClient.Builder()
        .proxySelector(ProxySelector.getDefault())
        .connectTimeout(18, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private fun buildGetRequest(url: String): Request {
        val cookie = runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull().orEmpty()
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", DESKTOP_UA)
            .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
        if (cookie.isNotBlank()) {
            builder.header("Cookie", cookie)
        }
        return builder.build()
    }

    /**
     * Fetches single YouTube video metadata via oEmbed (lightweight, no API key).
     */
    suspend fun fetchVideoTitle(videoId: String): String = withContext(Dispatchers.IO) {
        val url = "https://www.youtube.com/oembed?url=https://www.youtube.com/watch?v=$videoId&format=json"
        runCatching {
            client.newCall(buildGetRequest(url)).execute().use { resp ->
                if (!resp.isSuccessful) return@use "YouTube $videoId"
                val body = resp.body?.string().orEmpty()
                val obj = json.parseToJsonElement(body).jsonObject
                obj["title"]?.jsonPrimitive?.content.orEmpty().ifBlank { "YouTube $videoId" }
            }
        }.getOrDefault("YouTube $videoId")
    }

    /**
     * Parses a YouTube playlist without API Key by reading ytInitialData and auto-paginating
     * via youtubei/v1/browse when continuation tokens exist (>100 items, 400ms throttle).
     */
    suspend fun fetchPlaylist(
        playlistId: String,
        onProgress: ((fetched: Int, total: Int) -> Unit)? = null
    ): CollectionMeta? = withContext(Dispatchers.IO) {
        val pageUrl = "https://www.youtube.com/playlist?list=$playlistId"
        val html = runCatching {
            client.newCall(buildGetRequest(pageUrl)).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                resp.body?.string()
            }
        }.getOrNull() ?: return@withContext null

        val initialDataJsonStr = extractJsonAfterMarker(html, "var ytInitialData = ")
            ?: extractJsonAfterMarker(html, "window[\"ytInitialData\"] = ")
            ?: return@withContext null

        val initialRoot = runCatching {
            json.parseToJsonElement(initialDataJsonStr).jsonObject
        }.getOrNull() ?: return@withContext null

        val playlistTitle = extractPlaylistTitle(initialRoot).ifBlank { "YouTube 播放列表 $playlistId" }
        val apiKey = Regex("\"INNERTUBE_API_KEY\"\\s*:\\s*\"([^\"]+)\"").find(html)?.groupValues?.get(1)
        val clientVersion = Regex("\"INNERTUBE_CLIENT_VERSION\"\\s*:\\s*\"([^\"]+)\"")
            .find(html)?.groupValues?.get(1) ?: "2.20240901.00.00"

        val collected = mutableListOf<MediaItem>()
        var continuationToken = extractPlaylistRenderersAndToken(initialRoot, collected)
        onProgress?.invoke(collected.size, collected.size)

        var safetyPages = 0
        while (!continuationToken.isNullOrBlank() && !apiKey.isNullOrBlank() && safetyPages < 40) {
            delay(400L)
            safetyPages++
            val browseRoot = fetchContinuationPage(apiKey, clientVersion, continuationToken) ?: break
            val nextToken = extractPlaylistRenderersAndToken(browseRoot, collected)
            onProgress?.invoke(collected.size, collected.size)
            if (nextToken == continuationToken) break
            continuationToken = nextToken
        }

        if (collected.isEmpty()) return@withContext null
        val deduped = CollectionParser.dedupAndEnrich(collected)
        CollectionMeta(
            collectionKey = "yt_playlist:$playlistId",
            title = playlistTitle,
            platform = Platform.YOUTUBE,
            totalCount = deduped.size,
            items = deduped,
            sourceMeta = CollectionSourceMeta(
                sourceType = "yt_playlist",
                playlistId = playlistId
            )
        )
    }

    private fun fetchContinuationPage(
        apiKey: String,
        clientVersion: String,
        continuationToken: String
    ): JsonObject? {
        val url = "https://www.youtube.com/youtubei/v1/browse?key=$apiKey"
        val payload = buildJsonObject {
            putJsonObject("context") {
                putJsonObject("client") {
                    put("clientName", "WEB")
                    put("clientVersion", clientVersion)
                    put("hl", "zh-CN")
                }
            }
            put("continuation", continuationToken)
        }.toString()

        val cookie = runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull().orEmpty()
        val reqBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", DESKTOP_UA)
            .header("Origin", "https://www.youtube.com")
            .header("Referer", "https://www.youtube.com/")
            .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
        if (cookie.isNotBlank()) {
            reqBuilder.header("Cookie", cookie)
        }

        return runCatching {
            client.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val body = resp.body?.string().orEmpty()
                if (body.isBlank()) return@use null
                json.parseToJsonElement(body).jsonObject
            }
        }.getOrNull()
    }

    private fun extractPlaylistTitle(root: JsonObject): String {
        val metaTitle = root["metadata"]?.jsonObject
            ?.get("playlistMetadataRenderer")?.jsonObject
            ?.get("title")?.jsonPrimitive?.content
        if (!metaTitle.isNullOrBlank()) return metaTitle

        val headerTitle = root["header"]?.jsonObject
            ?.get("playlistHeaderRenderer")?.jsonObject
            ?.get("title")?.jsonObject
            ?.get("simpleText")?.jsonPrimitive?.content
        return headerTitle.orEmpty()
    }

    /**
     * Recursively walks JSON to gather all playlistVideoRenderer entries and any continuation token.
     */
    private fun extractPlaylistRenderersAndToken(
        element: JsonElement,
        outItems: MutableList<MediaItem>
    ): String? {
        var foundToken: String? = null
        fun walk(node: JsonElement) {
            when (node) {
                is JsonObject -> {
                    val renderer = node["playlistVideoRenderer"]?.jsonObject
                    if (renderer != null) {
                        val videoId = renderer["videoId"]?.jsonPrimitive?.content.orEmpty()
                        val isPlayable = renderer["isPlayable"]?.jsonPrimitive?.booleanOrNull
                        val titleObj = renderer["title"]?.jsonObject
                        val title = titleObj?.get("simpleText")?.jsonPrimitive?.content
                            ?: titleObj?.get("runs")?.jsonArray?.joinToString("") {
                                it.jsonObject["text"]?.jsonPrimitive?.content.orEmpty()
                            }.orEmpty()
                        val lengthSec = renderer["lengthSeconds"]?.jsonPrimitive?.intOrNull ?: 0
                        if (!isInvalidYouTubeVideo(videoId, title, isPlayable)) {
                            outItems.add(
                                MediaItem(
                                    platform = Platform.YOUTUBE,
                                    videoId = videoId,
                                    title = title.ifBlank { videoId },
                                    duration = lengthSec
                                )
                            )
                        }
                    }

                    val cont = node["continuationItemRenderer"]?.jsonObject
                    if (cont != null && foundToken == null) {
                        val token = cont["continuationEndpoint"]?.jsonObject
                            ?.get("continuationCommand")?.jsonObject
                            ?.get("token")?.jsonPrimitive?.content
                        if (!token.isNullOrBlank()) {
                            foundToken = token
                        }
                    }

                    for ((_, v) in node) {
                        walk(v)
                    }
                }

                is JsonArray -> {
                    for (child in node) {
                        walk(child)
                    }
                }

                else -> Unit
            }
        }
        walk(element)
        return foundToken
    }

    /**
     * Balanced-brace JSON object extractor starting after a given JS assignment marker.
     */
    private fun extractJsonAfterMarker(html: String, marker: String): String? {
        val idx = html.indexOf(marker)
        if (idx < 0) return null
        val start = html.indexOf('{', idx + marker.length)
        if (start < 0) return null

        var depth = 0
        var inString = false
        var escaped = false
        for (i in start until html.length) {
            val c = html[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (c == '\\') {
                    escaped = true
                } else if (c == '"') {
                    inString = false
                }
            } else {
                when (c) {
                    '"' -> inString = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) {
                            return html.substring(start, i + 1)
                        }
                    }
                }
            }
        }
        return null
    }
}

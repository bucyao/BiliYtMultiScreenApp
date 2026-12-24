package com.multiview.app.data

import android.webkit.CookieManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.ProxySelector
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

class BiliApiRepository {

    companion object {
        const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/129.0.0.0 Safari/537.36"

        private val INVALID_TITLE_REGEX = Regex("已失效视频|已删除|已下架")

        fun isInvalidBiliEntry(bvid: String, aid: Long, state: Int?, title: String): Boolean {
            if (bvid.isBlank() && aid <= 0L) return true
            if (state != null && state < 0) return true
            if (INVALID_TITLE_REGEX.containsMatchIn(title)) return true
            return false
        }
    }

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val client: OkHttpClient = OkHttpClient.Builder()
        .proxySelector(ProxySelector.getDefault())
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val noRedirectClient: OkHttpClient = OkHttpClient.Builder()
        .proxySelector(ProxySelector.getDefault())
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private fun buildRequest(url: String, referer: String = "https://www.bilibili.com/"): Request {
        val cookie = runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull().orEmpty()
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", DESKTOP_UA)
            .header("Referer", referer)
            .header("Accept", "application/json, text/plain, */*")
        if (cookie.isNotBlank()) {
            builder.header("Cookie", cookie)
        }
        return builder.build()
    }

    private suspend fun getJsonObject(url: String, referer: String = "https://www.bilibili.com/"): JsonObject? =
        withContext(Dispatchers.IO) {
            runCatching {
                client.newCall(buildRequest(url, referer)).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val body = resp.body?.string().orEmpty()
                    if (body.isBlank()) return@use null
                    json.parseToJsonElement(body).jsonObject
                }
            }.getOrNull()
        }

    suspend fun resolveB23ShortLink(shortUrl: String): String = withContext(Dispatchers.IO) {
        val normalized = if (shortUrl.startsWith("http")) shortUrl else "https://$shortUrl"
        runCatching {
            noRedirectClient.newCall(buildRequest(normalized)).execute().use { resp ->
                resp.header("Location") ?: normalized
            }
        }.getOrDefault(normalized)
    }

    /**
     * Resolves 1~4 digit Bilibili short room IDs to real room_id via room_init.
     */
    suspend fun resolveRoomId(rawId: String): Pair<String, String> = withContext(Dispatchers.IO) {
        val clean = rawId.trim()
        if (clean.length > 4) {
            // Optionally fetch title asynchronously, return immediately if long ID
            val info = fetchRoomTitle(clean)
            return@withContext Pair(clean, info)
        }
        val url = "https://api.live.bilibili.com/room/v1/Room/room_init?id=$clean"
        val obj = getJsonObject(url, "https://live.bilibili.com/")
        val data = obj?.get("data")?.jsonObject
        val realId = data?.get("room_id")?.jsonPrimitive?.content ?: clean
        val title = fetchRoomTitle(realId)
        Pair(realId, title)
    }

    private suspend fun fetchRoomTitle(roomId: String): String {
        val url = "https://api.live.bilibili.com/room/v1/Room/get_info?room_id=$roomId"
        val obj = getJsonObject(url, "https://live.bilibili.com/")
        val data = obj?.get("data")?.jsonObject ?: return "B站直播 $roomId"
        val title = data["title"]?.jsonPrimitive?.content.orEmpty()
        return if (title.isNotBlank()) title else "B站直播 $roomId"
    }

    /**
     * Fetch Bilibili video view: prefers ugc_season (collection), then multi-P pages, else single video.
     */
    suspend fun fetchVideoOrCollectionByBvid(bvid: String): CollectionMeta? = withContext(Dispatchers.IO) {
        val url = "https://api.bilibili.com/x/web-interface/view?bvid=$bvid"
        val root = getJsonObject(url) ?: return@withContext null
        val data = root["data"]?.jsonObject ?: return@withContext null
        val mainTitle = data["title"]?.jsonPrimitive?.content.orEmpty().ifBlank { bvid }
        val mainAid = data["aid"]?.jsonPrimitive?.longOrNull ?: 0L
        val mainDuration = data["duration"]?.jsonPrimitive?.intOrNull ?: 0
        val mainCid = data["cid"]?.jsonPrimitive?.longOrNull ?: 0L

        // 1. Check ugc_season
        val ugcSeason = data["ugc_season"]?.jsonObject
        if (ugcSeason != null) {
            val seasonId = ugcSeason["id"]?.jsonPrimitive?.content.orEmpty()
            val mid = ugcSeason["mid"]?.jsonPrimitive?.content.orEmpty()
            val seasonTitle = ugcSeason["title"]?.jsonPrimitive?.content.orEmpty().ifBlank { mainTitle }
            val sections = ugcSeason["sections"]?.jsonArray.orEmpty()
            val collected = mutableListOf<MediaItem>()
            for (secElem in sections) {
                val episodes = secElem.jsonObject["episodes"]?.jsonArray.orEmpty()
                for (epElem in episodes) {
                    val ep = epElem.jsonObject
                    val epBvid = ep["bvid"]?.jsonPrimitive?.content.orEmpty()
                    val epAid = ep["aid"]?.jsonPrimitive?.longOrNull ?: 0L
                    val epCid = ep["cid"]?.jsonPrimitive?.longOrNull ?: 0L
                    val epTitle = ep["title"]?.jsonPrimitive?.content.orEmpty()
                    val arc = ep["arc"]?.jsonObject
                    val state = arc?.get("state")?.jsonPrimitive?.intOrNull
                    val dur = arc?.get("duration")?.jsonPrimitive?.intOrNull
                        ?: ep["page"]?.jsonObject?.get("duration")?.jsonPrimitive?.intOrNull
                        ?: 0
                    if (isInvalidBiliEntry(epBvid, epAid, state, epTitle)) continue
                    collected.add(
                        MediaItem(
                            platform = Platform.BILIBILI,
                            bvid = epBvid,
                            aid = epAid,
                            cid = epCid,
                            p = 1,
                            title = epTitle.ifBlank { epBvid },
                            duration = dur
                        )
                    )
                }
            }
            if (collected.isNotEmpty()) {
                val deduped = CollectionParser.dedupAndEnrich(collected)
                val key = if (seasonId.isNotBlank()) "bili_season:$seasonId" else "bili_bvid:$bvid"
                return@withContext CollectionMeta(
                    collectionKey = key,
                    title = seasonTitle,
                    platform = Platform.BILIBILI,
                    totalCount = deduped.size,
                    items = deduped,
                    sourceMeta = CollectionSourceMeta(
                        sourceType = if (mid.isNotBlank() && seasonId.isNotBlank()) "bili_season" else "bili_bvid",
                        mid = mid,
                        seasonId = seasonId,
                        bvid = bvid
                    )
                )
            }
        }

        // 2. Check multi-P pages
        val pages = data["pages"]?.jsonArray.orEmpty()
        if (pages.size > 1) {
            val items = pages.mapIndexed { idx, pElem ->
                val pObj = pElem.jsonObject
                val pageNum = pObj["page"]?.jsonPrimitive?.intOrNull ?: (idx + 1)
                val part = pObj["part"]?.jsonPrimitive?.content.orEmpty()
                val dur = pObj["duration"]?.jsonPrimitive?.intOrNull ?: 0
                val cid = pObj["cid"]?.jsonPrimitive?.longOrNull ?: 0L
                MediaItem(
                    platform = Platform.BILIBILI,
                    bvid = bvid,
                    aid = mainAid,
                    cid = cid,
                    p = pageNum,
                    title = if (part.isNotBlank()) "P$pageNum $part" else "$mainTitle P$pageNum",
                    duration = dur
                )
            }
            return@withContext CollectionMeta(
                collectionKey = "bili_bvid:$bvid",
                title = mainTitle,
                platform = Platform.BILIBILI,
                totalCount = items.size,
                items = items,
                sourceMeta = CollectionSourceMeta(
                    sourceType = "bili_bvid",
                    bvid = bvid
                )
            )
        }

        // 3. Single video
        val single = MediaItem(
            platform = Platform.BILIBILI,
            bvid = bvid,
            aid = mainAid,
            cid = mainCid,
            p = 1,
            title = mainTitle,
            duration = mainDuration
        )
        CollectionMeta(
            collectionKey = "bili_bvid:$bvid",
            title = mainTitle,
            platform = Platform.BILIBILI,
            totalCount = 1,
            items = listOf(single),
            sourceMeta = CollectionSourceMeta(
                sourceType = "bili_bvid",
                bvid = bvid
            )
        )
    }

    /**
     * Auto-paginated fetch for UP space season (>100 episodes supported with 400ms throttle).
     */
    suspend fun fetchSpaceSeason(
        mid: String,
        seasonId: String,
        onProgress: ((fetched: Int, total: Int) -> Unit)? = null
    ): CollectionMeta? = withContext(Dispatchers.IO) {
        val allItems = mutableListOf<MediaItem>()
        var pageNum = 1
        var total = 0
        var title = "B站合集 $seasonId"

        while (true) {
            val url =
                "https://api.bilibili.com/x/polymer/web-space/seasons_archives_list?mid=$mid&season_id=$seasonId&page_num=$pageNum&page_size=100"
            val root = getJsonObject(url, "https://space.bilibili.com/$mid") ?: break
            val data = root["data"]?.jsonObject ?: break
            val meta = data["meta"]?.jsonObject
            if (pageNum == 1) {
                title = meta?.get("name")?.jsonPrimitive?.content.orEmpty().ifBlank { title }
                total = meta?.get("total")?.jsonPrimitive?.intOrNull
                    ?: data["page"]?.jsonObject?.get("total")?.jsonPrimitive?.intOrNull
                    ?: 0
            }
            val archives = data["archives"]?.jsonArray ?: JsonArray(emptyList())
            if (archives.isEmpty()) break

            for (elem in archives) {
                val arc = elem.jsonObject
                val bvid = arc["bvid"]?.jsonPrimitive?.content.orEmpty()
                val aid = arc["aid"]?.jsonPrimitive?.longOrNull ?: 0L
                val state = arc["state"]?.jsonPrimitive?.intOrNull
                val arcTitle = arc["title"]?.jsonPrimitive?.content.orEmpty()
                val dur = arc["duration"]?.jsonPrimitive?.intOrNull ?: 0
                if (isInvalidBiliEntry(bvid, aid, state, arcTitle)) continue
                allItems.add(
                    MediaItem(
                        platform = Platform.BILIBILI,
                        bvid = bvid,
                        aid = aid,
                        p = 1,
                        title = arcTitle.ifBlank { bvid },
                        duration = dur
                    )
                )
            }

            onProgress?.invoke(allItems.size, maxOf(total, allItems.size))
            if (archives.size < 100 || (total > 0 && pageNum * 100 >= total)) break
            pageNum++
            delay(400L)
        }

        if (allItems.isEmpty()) return@withContext null
        val deduped = CollectionParser.dedupAndEnrich(allItems)
        CollectionMeta(
            collectionKey = "bili_season:$seasonId",
            title = title,
            platform = Platform.BILIBILI,
            totalCount = maxOf(total, deduped.size),
            items = deduped,
            sourceMeta = CollectionSourceMeta(
                sourceType = "bili_season",
                mid = mid,
                seasonId = seasonId
            )
        )
    }

    /**
     * Auto-paginated fetch for UP space series (>100 episodes supported with 400ms throttle).
     */
    suspend fun fetchSpaceSeries(
        mid: String,
        seriesId: String,
        onProgress: ((fetched: Int, total: Int) -> Unit)? = null
    ): CollectionMeta? = withContext(Dispatchers.IO) {
        val allItems = mutableListOf<MediaItem>()
        var pn = 1
        var total = 0
        val title = "B站系列 $seriesId"

        while (true) {
            val url =
                "https://api.bilibili.com/x/series/archives?mid=$mid&series_id=$seriesId&pn=$pn&ps=100"
            val root = getJsonObject(url, "https://space.bilibili.com/$mid") ?: break
            val data = root["data"]?.jsonObject ?: break
            if (pn == 1) {
                total = data["page"]?.jsonObject?.get("total")?.jsonPrimitive?.intOrNull ?: 0
            }
            val archives = data["archives"]?.jsonArray ?: JsonArray(emptyList())
            if (archives.isEmpty()) break

            for (elem in archives) {
                val arc = elem.jsonObject
                val bvid = arc["bvid"]?.jsonPrimitive?.content.orEmpty()
                val aid = arc["aid"]?.jsonPrimitive?.longOrNull ?: 0L
                val state = arc["state"]?.jsonPrimitive?.intOrNull
                val arcTitle = arc["title"]?.jsonPrimitive?.content.orEmpty()
                val dur = arc["duration"]?.jsonPrimitive?.intOrNull ?: 0
                if (isInvalidBiliEntry(bvid, aid, state, arcTitle)) continue
                allItems.add(
                    MediaItem(
                        platform = Platform.BILIBILI,
                        bvid = bvid,
                        aid = aid,
                        p = 1,
                        title = arcTitle.ifBlank { bvid },
                        duration = dur
                    )
                )
            }

            onProgress?.invoke(allItems.size, maxOf(total, allItems.size))
            if (archives.size < 100 || (total > 0 && pn * 100 >= total)) break
            pn++
            delay(400L)
        }

        if (allItems.isEmpty()) return@withContext null
        val deduped = CollectionParser.dedupAndEnrich(allItems)
        CollectionMeta(
            collectionKey = "bili_series:$seriesId",
            title = title,
            platform = Platform.BILIBILI,
            totalCount = maxOf(total, deduped.size),
            items = deduped,
            sourceMeta = CollectionSourceMeta(
                sourceType = "bili_series",
                mid = mid,
                seriesId = seriesId
            )
        )
    }

    /**
     * Searches Bilibili live rooms without requiring login.
     */
    suspend fun searchLiveRooms(keyword: String): List<SearchResultEntry> = withContext(Dispatchers.IO) {
        val encoded = URLEncoder.encode(keyword.trim(), "UTF-8")
        val url =
            "https://api.bilibili.com/x/web-interface/search/type?search_type=live_room&keyword=$encoded&page=1"
        val root = getJsonObject(url, "https://search.bilibili.com/") ?: return@withContext emptyList()
        val results = root["data"]?.jsonObject?.get("result")?.jsonArray ?: return@withContext emptyList()
        results.mapNotNull { elem ->
            val obj = elem.jsonObject
            val roomId = obj["roomid"]?.jsonPrimitive?.content.orEmpty()
            if (roomId.isBlank()) return@mapNotNull null
            val rawTitle = obj["title"]?.jsonPrimitive?.content.orEmpty()
                .replace(Regex("<[^>]+>"), "")
            val uname = obj["uname"]?.jsonPrimitive?.content.orEmpty()
            val online = obj["online"]?.jsonPrimitive?.intOrNull ?: 0
            SearchResultEntry(
                platform = Platform.BILIBILI,
                type = MediaType.LIVE,
                id = roomId,
                title = rawTitle.ifBlank { uname.ifBlank { "房间 $roomId" } },
                subtitle = "UP: $uname · 房间号 $roomId · 人气 $online"
            )
        }
    }
}

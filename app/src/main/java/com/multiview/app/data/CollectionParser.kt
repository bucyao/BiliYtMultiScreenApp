package com.multiview.app.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

sealed class SmartInputToken {
    data class BiliLive(val roomId: String) : SmartInputToken()
    data class BiliShortLink(val url: String) : SmartInputToken()
    data class BiliVideo(val bvid: String, val startSec: Int = 0) : SmartInputToken()
    data class BiliSpaceSeason(val mid: String, val seasonId: String) : SmartInputToken()
    data class BiliSpaceSeries(val mid: String, val seriesId: String) : SmartInputToken()
    data class YouTubeVideo(
        val videoId: String,
        val playlistId: String? = null,
        val startSec: Int = 0,
        val isLiveHint: Boolean = false
    ) : SmartInputToken()

    data class YouTubePlaylist(val playlistId: String) : SmartInputToken()
}

sealed class OfflineParseResult {
    data class Success(
        val collection: CollectionMeta,
        val filteredInvalidCount: Int = 0
    ) : OfflineParseResult()

    data class AllInvalid(val filteredCount: Int) : OfflineParseResult()
    data class Error(val message: String) : OfflineParseResult()
}

data class MergeUpdateResult(
    val mergedCollection: CollectionMeta,
    val addedCount: Int,
    val prependedCount: Int,
    val newCurrentIndex: Int,
    val newShufflePool: List<Int>
)

object CollectionParser {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    /**
     * Parses mixed batch input (separated by whitespace, Chinese/English comma, semicolon, newline).
     */
    fun parseSmartInput(raw: String): List<SmartInputToken> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return emptyList()

        // Check if raw input is a room_init JSON snippet
        if (trimmed.startsWith("{") && trimmed.contains("\"room_id\"")) {
            val roomId = Regex("\"room_id\"\\s*:\\s*(\\d+)").find(trimmed)?.groupValues?.get(1)
            if (!roomId.isNullOrBlank()) {
                return listOf(SmartInputToken.BiliLive(roomId))
            }
        }

        val tokens = trimmed.split(Regex("[\\s,，;；]+")).filter { it.isNotBlank() }
        val result = mutableListOf<SmartInputToken>()

        for (token in tokens) {
            parseSingleToken(token)?.let { result.add(it) }
        }
        return result
    }

    fun parseSingleToken(token: String): SmartInputToken? {
        val t = token.trim()
        if (t.isEmpty()) return null

        // 1. YouTube links
        val yt = YouTubeRepository.parseYouTubeUrl(t)
        if (yt != null) {
            return if (yt.videoId != null) {
                SmartInputToken.YouTubeVideo(
                    videoId = yt.videoId,
                    playlistId = yt.playlistId,
                    startSec = yt.startSec,
                    isLiveHint = yt.isLiveHint
                )
            } else if (yt.playlistId != null) {
                SmartInputToken.YouTubePlaylist(yt.playlistId)
            } else {
                null
            }
        }

        // 2. b23.tv short link
        if (t.contains("b23.tv/", ignoreCase = true)) {
            return SmartInputToken.BiliShortLink(t)
        }

        // 3. Bilibili live URL
        Regex("live\\.bilibili\\.com/(?:h5/|blanc/)?(\\d+)", RegexOption.IGNORE_CASE).find(t)?.let {
            return SmartInputToken.BiliLive(it.groupValues[1])
        }

        // 4. Bilibili space season/series URL
        // space.bilibili.com/{mid}/lists/{sid}?type=season or type=series
        Regex("space\\.bilibili\\.com/(\\d+)/lists/(\\d+)", RegexOption.IGNORE_CASE).find(t)?.let {
            val mid = it.groupValues[1]
            val sid = it.groupValues[2]
            return if (t.contains("type=series", ignoreCase = true)) {
                SmartInputToken.BiliSpaceSeries(mid, sid)
            } else {
                SmartInputToken.BiliSpaceSeason(mid, sid)
            }
        }

        // collectiondetail?sid={sid} or seriesdetail?sid={sid}
        Regex("space\\.bilibili\\.com/(\\d+)/channel/collectiondetail\\?[^\\s]*sid=(\\d+)", RegexOption.IGNORE_CASE)
            .find(t)?.let {
                return SmartInputToken.BiliSpaceSeason(it.groupValues[1], it.groupValues[2])
            }
        Regex("space\\.bilibili\\.com/(\\d+)/channel/seriesdetail\\?[^\\s]*sid=(\\d+)", RegexOption.IGNORE_CASE)
            .find(t)?.let {
                return SmartInputToken.BiliSpaceSeries(it.groupValues[1], it.groupValues[2])
            }

        // 5. Bilibili BV ID or video URL
        Regex("(BV[0-9A-Za-z]{10})").find(t)?.let {
            val bvid = it.groupValues[1]
            val startSec = Regex("[?&]t=(\\d+)").find(t)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            return SmartInputToken.BiliVideo(bvid, startSec)
        }

        // 6. Pure digits -> Bilibili live room ID
        if (Regex("^\\d{1,12}$").matches(t)) {
            return SmartInputToken.BiliLive(t)
        }

        return null
    }

    /**
     * Cross-source deduplication & metadata enrichment.
     * Dedup keys: bili:{bvid}#{p} (or bili:av{aid}#{p}), yt:{videoId}.
     */
    fun dedupAndEnrich(items: List<MediaItem>): List<MediaItem> {
        val map = LinkedHashMap<String, MediaItem>()
        for (item in items) {
            val key = item.dedupKey()
            val existing = map[key]
            if (existing == null) {
                map[key] = item
            } else {
                val bestTitle = when {
                    existing.title.isBlank() || existing.title == existing.primaryId() ->
                        item.title.ifBlank { existing.title }
                    else -> existing.title
                }
                val bestDuration = if (existing.duration > 0) existing.duration else item.duration
                val bestAid = if (existing.aid > 0) existing.aid else item.aid
                val bestCid = if (existing.cid > 0) existing.cid else item.cid
                map[key] = existing.copy(
                    title = bestTitle,
                    duration = bestDuration,
                    aid = bestAid,
                    cid = bestCid
                )
            }
        }
        return map.values.toList()
    }

    /**
     * Parses offline Bilibili JSON (including truncated JSON!) OR mixed Bilibili + YouTube links.
     * CRITICAL ANTI-BUG RULE: If truncated/complete JSON contains `episodes` or `archives` blocks
     * and ALL entries are invalid/filtered out, returns OfflineParseResult.AllInvalid immediately
     * without falling back to generic BV regex scanning.
     */
    fun parseOfflineText(rawText: String, titleHint: String = "导入合集"): OfflineParseResult {
        val text = rawText.trim()
        if (text.isEmpty()) return OfflineParseResult.Error("输入内容为空")

        val looksLikeBiliJson = text.contains("\"archives\"") ||
            text.contains("\"episodes\"") ||
            text.contains("\"pages\"") ||
            text.startsWith("{")

        if (looksLikeBiliJson) {
            // 1. Try strict JSON parse first
            val strictResult = tryParseCompleteBiliJson(text, titleHint)
            if (strictResult != null) return strictResult

            // 2. Truncated JSON fault-tolerant scanner
            val hasStructuredArray = text.contains("\"episodes\"") || text.contains("\"archives\"")
            if (hasStructuredArray) {
                val (validItems, filteredCount) = scanTruncatedStructuredEntries(text)
                if (validItems.isEmpty()) {
                    return if (filteredCount > 0) {
                        // CRITICAL: Do NOT fall back to generic BV regex!
                        OfflineParseResult.AllInvalid(filteredCount)
                    } else {
                        OfflineParseResult.Error("未能从截断 JSON 的 episodes/archives 中解析出有效视频")
                    }
                }
                val deduped = dedupAndEnrich(validItems)
                val firstKey = deduped.first().primaryId()
                return OfflineParseResult.Success(
                    collection = CollectionMeta(
                        collectionKey = "import_bili:$firstKey",
                        title = titleHint,
                        platform = Platform.BILIBILI,
                        totalCount = deduped.size,
                        items = deduped,
                        sourceMeta = CollectionSourceMeta(sourceType = "mixed")
                    ),
                    filteredInvalidCount = filteredCount
                )
            }
        }

        // 3. Parse mixed Bilibili + YouTube links line by line
        val tokens = parseSmartInput(text)
        val mixedItems = mutableListOf<MediaItem>()
        for (tok in tokens) {
            when (tok) {
                is SmartInputToken.BiliVideo -> mixedItems.add(
                    MediaItem(
                        platform = Platform.BILIBILI,
                        bvid = tok.bvid,
                        p = 1,
                        title = tok.bvid
                    )
                )

                is SmartInputToken.YouTubeVideo -> mixedItems.add(
                    MediaItem(
                        platform = Platform.YOUTUBE,
                        videoId = tok.videoId,
                        title = "YouTube ${tok.videoId}",
                        isLive = tok.isLiveHint
                    )
                )

                else -> Unit
            }
        }

        if (mixedItems.isEmpty()) {
            return OfflineParseResult.Error("未识别到有效的 B站 JSON、BV号 或 YouTube 链接")
        }

        val deduped = dedupAndEnrich(mixedItems)
        val platforms = deduped.map { it.platform }.toSet()
        val mainPlatform = if (platforms.size == 1) platforms.first() else Platform.BILIBILI
        val colKey = "mixed:${deduped.first().dedupKey()}"
        return OfflineParseResult.Success(
            collection = CollectionMeta(
                collectionKey = colKey,
                title = titleHint,
                platform = mainPlatform,
                totalCount = deduped.size,
                items = deduped,
                sourceMeta = CollectionSourceMeta(sourceType = "mixed")
            )
        )
    }

    private fun tryParseCompleteBiliJson(text: String, titleHint: String): OfflineParseResult? {
        val root = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return null
        val data = root["data"]?.jsonObject ?: root
        val items = mutableListOf<MediaItem>()
        var filteredCount = 0
        var sawStructuredList = false
        var detectedTitle = titleHint

        data["meta"]?.jsonObject?.get("name")?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }?.let {
            detectedTitle = it
        }
        data["title"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }?.let {
            detectedTitle = it
        }

        // archives
        data["archives"]?.jsonArray?.let { archives ->
            sawStructuredList = true
            for (elem in archives) {
                val obj = elem.jsonObject
                val bvid = obj["bvid"]?.jsonPrimitive?.content.orEmpty()
                val aid = obj["aid"]?.jsonPrimitive?.longOrNull ?: 0L
                val state = obj["state"]?.jsonPrimitive?.intOrNull
                val title = obj["title"]?.jsonPrimitive?.content.orEmpty()
                val dur = obj["duration"]?.jsonPrimitive?.intOrNull ?: 0
                if (BiliApiRepository.isInvalidBiliEntry(bvid, aid, state, title)) {
                    filteredCount++
                    continue
                }
                items.add(MediaItem(Platform.BILIBILI, bvid, aid, 0L, 1, "", title.ifBlank { bvid }, dur))
            }
        }

        // ugc_season -> sections -> episodes OR direct episodes
        val ugcSections = data["ugc_season"]?.jsonObject?.get("sections")?.jsonArray
        if (ugcSections != null) {
            sawStructuredList = true
            for (sec in ugcSections) {
                sec.jsonObject["episodes"]?.jsonArray?.forEach { epElem ->
                    val ep = epElem.jsonObject
                    val bvid = ep["bvid"]?.jsonPrimitive?.content.orEmpty()
                    val aid = ep["aid"]?.jsonPrimitive?.longOrNull ?: 0L
                    val title = ep["title"]?.jsonPrimitive?.content.orEmpty()
                    val arc = ep["arc"]?.jsonObject
                    val state = arc?.get("state")?.jsonPrimitive?.intOrNull
                    val dur = arc?.get("duration")?.jsonPrimitive?.intOrNull ?: 0
                    if (BiliApiRepository.isInvalidBiliEntry(bvid, aid, state, title)) {
                        filteredCount++
                        return@forEach
                    }
                    items.add(MediaItem(Platform.BILIBILI, bvid, aid, 0L, 1, "", title.ifBlank { bvid }, dur))
                }
            }
        }

        data["episodes"]?.jsonArray?.let { eps ->
            sawStructuredList = true
            for (epElem in eps) {
                val ep = epElem.jsonObject
                val bvid = ep["bvid"]?.jsonPrimitive?.content.orEmpty()
                val aid = ep["aid"]?.jsonPrimitive?.longOrNull ?: 0L
                val title = ep["title"]?.jsonPrimitive?.content.orEmpty()
                val state = ep["state"]?.jsonPrimitive?.intOrNull
                    ?: ep["arc"]?.jsonObject?.get("state")?.jsonPrimitive?.intOrNull
                val dur = ep["duration"]?.jsonPrimitive?.intOrNull
                    ?: ep["arc"]?.jsonObject?.get("duration")?.jsonPrimitive?.intOrNull
                    ?: 0
                if (BiliApiRepository.isInvalidBiliEntry(bvid, aid, state, title)) {
                    filteredCount++
                    continue
                }
                items.add(MediaItem(Platform.BILIBILI, bvid, aid, 0L, 1, "", title.ifBlank { bvid }, dur))
            }
        }

        if (items.isEmpty() && sawStructuredList) {
            return if (filteredCount > 0) {
                OfflineParseResult.AllInvalid(filteredCount)
            } else {
                OfflineParseResult.Error("JSON 中未包含有效剧集")
            }
        }

        // pages (multi-P)
        if (items.isEmpty()) {
            val bvid = data["bvid"]?.jsonPrimitive?.content.orEmpty()
            val aid = data["aid"]?.jsonPrimitive?.longOrNull ?: 0L
            data["pages"]?.jsonArray?.forEachIndexed { idx, pElem ->
                val pObj = pElem.jsonObject
                val pNum = pObj["page"]?.jsonPrimitive?.intOrNull ?: (idx + 1)
                val part = pObj["part"]?.jsonPrimitive?.content.orEmpty()
                val dur = pObj["duration"]?.jsonPrimitive?.intOrNull ?: 0
                if (bvid.isNotBlank() || aid > 0) {
                    items.add(
                        MediaItem(
                            platform = Platform.BILIBILI,
                            bvid = bvid,
                            aid = aid,
                            p = pNum,
                            title = if (part.isNotBlank()) "P$pNum $part" else "P$pNum",
                            duration = dur
                        )
                    )
                }
            }
        }

        if (items.isEmpty()) return null
        val deduped = dedupAndEnrich(items)
        val colKey = "import_bili:${deduped.first().primaryId()}"
        return OfflineParseResult.Success(
            collection = CollectionMeta(
                collectionKey = colKey,
                title = detectedTitle,
                platform = Platform.BILIBILI,
                totalCount = deduped.size,
                items = deduped,
                sourceMeta = CollectionSourceMeta(sourceType = "mixed")
            ),
            filteredInvalidCount = filteredCount
        )
    }

    /**
     * Scans individual {...} object blocks inside truncated JSON's episodes/archives arrays.
     */
    private fun scanTruncatedStructuredEntries(text: String): Pair<List<MediaItem>, Int> {
        val valid = mutableListOf<MediaItem>()
        var filtered = 0

        val startIdx = listOf(
            text.indexOf("\"episodes\""),
            text.indexOf("\"archives\"")
        ).filter { it >= 0 }.minOrNull() ?: return Pair(emptyList(), 0)

        val arrayStart = text.indexOf('[', startIdx)
        if (arrayStart < 0) return Pair(emptyList(), 0)

        var i = arrayStart + 1
        while (i < text.length) {
            val objStart = text.indexOf('{', i)
            if (objStart < 0) break
            var depth = 0
            var inStr = false
            var esc = false
            var objEnd = -1
            for (j in objStart until text.length) {
                val c = text[j]
                if (inStr) {
                    if (esc) esc = false
                    else if (c == '\\') esc = true
                    else if (c == '"') inStr = false
                } else {
                    when (c) {
                        '"' -> inStr = true
                        '{' -> depth++
                        '}' -> {
                            depth--
                            if (depth == 0) {
                                objEnd = j
                                break
                            }
                        }
                    }
                }
            }
            if (objEnd < 0) break // Truncated tail object

            val block = text.substring(objStart, objEnd + 1)
            val parsedObj = runCatching { json.parseToJsonElement(block).jsonObject }.getOrNull()
            if (parsedObj != null) {
                val bvid = parsedObj["bvid"]?.jsonPrimitive?.content.orEmpty()
                val aid = parsedObj["aid"]?.jsonPrimitive?.longOrNull ?: 0L
                val title = parsedObj["title"]?.jsonPrimitive?.content.orEmpty()
                val arc = parsedObj["arc"]?.jsonObject
                val state = parsedObj["state"]?.jsonPrimitive?.intOrNull
                    ?: arc?.get("state")?.jsonPrimitive?.intOrNull
                val dur = parsedObj["duration"]?.jsonPrimitive?.intOrNull
                    ?: arc?.get("duration")?.jsonPrimitive?.intOrNull
                    ?: 0
                if (BiliApiRepository.isInvalidBiliEntry(bvid, aid, state, title)) {
                    filtered++
                } else {
                    valid.add(
                        MediaItem(
                            platform = Platform.BILIBILI,
                            bvid = bvid,
                            aid = aid,
                            p = 1,
                            title = title.ifBlank { bvid },
                            duration = dur
                        )
                    )
                }
            }
            i = objEnd + 1
        }
        return Pair(valid, filtered)
    }

    /**
     * Merges multiple imported text/JSON files sorted by filename.
     */
    fun mergeMultipleFiles(files: List<Pair<String, String>>, titleHint: String): OfflineParseResult {
        val sorted = files.sortedBy { it.first.lowercase() }
        val allItems = mutableListOf<MediaItem>()
        var totalFiltered = 0
        var sawAllInvalid = false

        for ((name, content) in sorted) {
            when (val res = parseOfflineText(content, name)) {
                is OfflineParseResult.Success -> {
                    allItems.addAll(res.collection.items)
                    totalFiltered += res.filteredInvalidCount
                }

                is OfflineParseResult.AllInvalid -> {
                    sawAllInvalid = true
                    totalFiltered += res.filteredCount
                }

                is OfflineParseResult.Error -> Unit
            }
        }

        if (allItems.isEmpty()) {
            return if (sawAllInvalid) {
                OfflineParseResult.AllInvalid(totalFiltered)
            } else {
                OfflineParseResult.Error("所选文件中未解析到有效视频")
            }
        }

        val deduped = dedupAndEnrich(allItems)
        val firstPlatform = deduped.first().platform
        return OfflineParseResult.Success(
            collection = CollectionMeta(
                collectionKey = "import_batch:${deduped.first().dedupKey()}",
                title = titleHint.ifBlank { sorted.first().first.substringBeforeLast('.') },
                platform = firstPlatform,
                totalCount = deduped.size,
                items = deduped,
                sourceMeta = CollectionSourceMeta(sourceType = "mixed")
            ),
            filteredInvalidCount = totalFiltered
        )
    }

    /**
     * Zero-interruption update merge with reverse-order detection & auto-prepend.
     * If new episodes appear BEFORE the original first episode in the remote list,
     * prepends them at the head and shifts currentIndex & shufflePool indices accordingly!
     */
    fun mergeUpdatedCollection(
        existing: CollectionMeta,
        fetched: CollectionMeta,
        currentIndex: Int,
        shufflePool: List<Int>
    ): MergeUpdateResult {
        val existingKeys = existing.items.map { it.dedupKey() }.toSet()
        val firstExistingKey = existing.items.firstOrNull()?.dedupKey()

        val firstExistingPosInFetched = if (firstExistingKey != null) {
            fetched.items.indexOfFirst { it.dedupKey() == firstExistingKey }
        } else {
            -1
        }

        val prependItems = mutableListOf<MediaItem>()
        val appendItems = mutableListOf<MediaItem>()

        if (firstExistingPosInFetched > 0) {
            // Reverse-order update detected: items before original head are brand new!
            for (idx in 0 until firstExistingPosInFetched) {
                val item = fetched.items[idx]
                if (item.dedupKey() !in existingKeys) {
                    prependItems.add(item)
                }
            }
            for (idx in firstExistingPosInFetched until fetched.items.size) {
                val item = fetched.items[idx]
                if (item.dedupKey() !in existingKeys) {
                    appendItems.add(item)
                }
            }
        } else {
            for (item in fetched.items) {
                if (item.dedupKey() !in existingKeys) {
                    appendItems.add(item)
                }
            }
        }

        // Enrich existing items from fetched metadata
        val fetchedMap = fetched.items.associateBy { it.dedupKey() }
        val enrichedExisting = existing.items.map { old ->
            val fresh = fetchedMap[old.dedupKey()]
            if (fresh != null) {
                old.copy(
                    title = if (fresh.title.isNotBlank() && fresh.title != fresh.primaryId()) fresh.title else old.title,
                    duration = if (fresh.duration > 0) fresh.duration else old.duration
                )
            } else {
                old
            }
        }

        val mergedList = dedupAndEnrich(prependItems + enrichedExisting + appendItems)
        val prependedCount = prependItems.size
        val addedCount = prependedCount + appendItems.size

        val shiftedIndex = (currentIndex + prependedCount).coerceIn(0, (mergedList.size - 1).coerceAtLeast(0))
        val shiftedPool = shufflePool.map { it + prependedCount } +
            (0 until prependedCount).toList() +
            ((enrichedExisting.size + prependedCount) until mergedList.size).toList()

        val mergedCol = existing.copy(
            title = existing.title.ifBlank { fetched.title },
            totalCount = maxOf(existing.totalCount, fetched.totalCount, mergedList.size),
            items = mergedList
        )

        return MergeUpdateResult(
            mergedCollection = mergedCol,
            addedCount = addedCount,
            prependedCount = prependedCount,
            newCurrentIndex = shiftedIndex,
            newShufflePool = shiftedPool.distinct()
        )
    }
}

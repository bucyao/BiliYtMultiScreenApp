package com.multiview.app.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
enum class Platform(val wireName: String) {
    @SerialName("bilibili")
    BILIBILI("bilibili"),

    @SerialName("youtube")
    YOUTUBE("youtube");

    companion object {
        fun fromWire(value: String?): Platform {
            return when (value?.lowercase()) {
                "youtube", "yt" -> YOUTUBE
                else -> BILIBILI
            }
        }
    }
}

@Serializable
enum class MediaType(val wireName: String) {
    @SerialName("live")
    LIVE("live"),

    @SerialName("video")
    VIDEO("video")
}

@Serializable
enum class AppMode {
    GRID,
    SIDEBAR
}

@Serializable
enum class ColumnMode(val label: String) {
    AUTO("自动列数"),
    ONE("1列"),
    TWO("2列"),
    THREE("3列")
}

@Serializable
enum class FavClickMode(val label: String) {
    APPEND("点收藏：追加窗口"),
    SINGLE("点收藏：单独加载")
}

@Serializable
data class MediaItem(
    val platform: Platform = Platform.BILIBILI,
    val bvid: String = "",
    val aid: Long = 0L,
    val cid: Long = 0L,
    val p: Int = 1,
    val videoId: String = "",
    val title: String = "",
    val duration: Int = 0,
    val isLive: Boolean = false
) {
    fun dedupKey(): String {
        return when (platform) {
            Platform.YOUTUBE -> "yt:${videoId.trim()}"
            Platform.BILIBILI -> {
                val page = if (p > 0) p else 1
                if (bvid.isNotBlank()) {
                    "bili:${bvid.trim()}#$page"
                } else {
                    "bili:av$aid#$page"
                }
            }
        }
    }

    fun primaryId(): String {
        return when (platform) {
            Platform.YOUTUBE -> videoId.ifBlank { bvid }
            Platform.BILIBILI -> bvid.ifBlank { if (aid > 0) "av$aid" else videoId }
        }
    }

    fun displayTitle(fallbackIndex: Int = 0): String {
        if (title.isNotBlank()) return title
        val id = primaryId()
        return if (id.isNotBlank()) id else "视频 #${fallbackIndex + 1}"
    }

    fun buildPlayUrl(startSec: Int = 0, useEmbed: Boolean = false): String {
        val sec = startSec.coerceAtLeast(0)
        return when (platform) {
            Platform.BILIBILI -> {
                if (isLive) {
                    val roomId = primaryId()
                    "https://www.bilibili.com/blackboard/live/live-activity-player.html?cid=$roomId&quality=0&danmaku=0"
                } else if (useEmbed) {
                    val page = if (p > 0) p else 1
                    val idParam = if (bvid.isNotBlank()) "bvid=$bvid" else "aid=$aid"
                    val cidParam = if (cid > 0) "&cid=$cid" else ""
                    val tParam = if (sec > 0) "&t=$sec" else ""
                    "https://player.bilibili.com/player.html?$idParam$cidParam&page=$page&autoplay=1&high_quality=1$tParam"
                } else {
                    val page = if (p > 0) p else 1
                    val idPath = if (bvid.isNotBlank()) bvid else "av$aid"
                    val tParam = if (sec > 0) "&t=$sec" else ""
                    "https://www.bilibili.com/video/$idPath?p=$page$tParam"
                }
            }

            Platform.YOUTUBE -> {
                val vid = videoId.ifBlank { primaryId() }
                if (useEmbed) {
                    val startParam = if (sec > 0) "&start=$sec" else ""
                    "https://www.youtube.com/embed/$vid?autoplay=1&enablejsapi=1&playsinline=1$startParam"
                } else {
                    val tParam = if (sec > 0) "&t=${sec}s" else ""
                    "https://www.youtube.com/watch?v=$vid$tParam"
                }
            }
        }
    }
}

@Serializable
data class CollectionSourceMeta(
    val sourceType: String = "", // bili_bvid, bili_season, bili_series, yt_playlist, mixed
    val mid: String = "",
    val seasonId: String = "",
    val seriesId: String = "",
    val bvid: String = "",
    val playlistId: String = ""
)

@Serializable
data class CollectionMeta(
    val collectionKey: String,
    val title: String,
    val platform: Platform = Platform.BILIBILI,
    val totalCount: Int = 0,
    val items: List<MediaItem> = emptyList(),
    val sourceMeta: CollectionSourceMeta = CollectionSourceMeta()
) {
    val effectiveTotal: Int
        get() = maxOf(totalCount, items.size)
}

@Serializable
data class ProgressRecord(
    val index: Int = 0,
    val itemKey: String = "",
    val sec: Int = 0,
    val total: Int = 0,
    val title: String = "",
    val updatedAt: Long = System.currentTimeMillis()
)

@Serializable
data class FavoriteItem(
    val type: MediaType = MediaType.LIVE,
    val platform: Platform = Platform.BILIBILI,
    val name: String = "",
    val id: String = "",
    val collectionKey: String? = null,
    val totalCount: Int? = null,
    val items: List<MediaItem>? = null,
    val sourceMeta: CollectionSourceMeta? = null
) {
    fun uniqueKey(): String {
        if (!collectionKey.isNullOrBlank()) return collectionKey
        return "${platform.wireName}:${type.wireName}:$id"
    }
}

@Serializable
data class BackupPayload(
    val format: String = "bili-multi-live-backup",
    val version: Int = 3,
    val exportedAt: String = "",
    val favs: List<FavoriteItem> = emptyList(),
    val progressMap: Map<String, ProgressRecord> = emptyMap()
)

@Serializable
data class SidebarRoom(
    val slotId: String = UUID.randomUUID().toString(),
    val platform: Platform = Platform.BILIBILI,
    val roomId: String,
    val title: String = "",
    val isMuted: Boolean = false
) {
    fun buildLiveUrl(): String {
        return when (platform) {
            Platform.BILIBILI ->
                "https://www.bilibili.com/blackboard/live/live-activity-player.html?cid=$roomId&quality=0&danmaku=0"
            Platform.YOUTUBE ->
                "https://www.youtube.com/watch?v=$roomId"
        }
    }
}

@Serializable
data class SidebarState(
    val activeRooms: List<SidebarRoom> = emptyList(),
    val lastRooms: List<SidebarRoom> = emptyList(),
    val autoRestore: Boolean = true,
    val widthPercent: Int = 42, // 35, 42, 50, 60
    val columns: Int = 1, // 1, 2
    val antiOcclusion: Boolean = true,
    val headerCollapsed: Boolean = false,
    val isExpanded: Boolean = true,
    val mainVideoMuted: Boolean = false,
    val mainUrl: String = "https://www.bilibili.com/"
)

@Serializable
data class AppPreferences(
    val mode: AppMode = AppMode.GRID,
    val columnMode: ColumnMode = ColumnMode.AUTO,
    val favClickMode: FavClickMode = FavClickMode.APPEND,
    val topBarHidden: Boolean = false,
    val ecoModeEnabled: Boolean = false,
    val seekStepSec: Int = 5
)

data class WindowSlot(
    val slotId: String = UUID.randomUUID().toString(),
    val type: MediaType,
    val platform: Platform,
    val roomId: String = "",
    val title: String = "",
    val collection: CollectionMeta? = null,
    val currentIndex: Int = 0,
    val currentSec: Int = 0,
    val durationSec: Int = 0,
    val isMuted: Boolean = false,
    val isPaused: Boolean = false,
    val autoPlayNext: Boolean = true,
    val loopEnabled: Boolean = false,
    val shuffleEnabled: Boolean = false,
    val useEmbedFallback: Boolean = false,
    val fallbackTimerActive: Boolean = false,
    val fallbackTimerToken: Long = 0L,
    val reloadToken: Long = 0L,
    val initialSeekSec: Int = 0,
    val skipCleanupSave: Boolean = false,
    val shufflePool: List<Int> = emptyList(),
    val shuffleHistory: List<Int> = emptyList(),
    val pendingCrossPageIndex: Int? = null,
    val pendingCrossPageKey: String? = null,
    val pendingCrossPageSec: Int = 0
) {
    val currentItem: MediaItem?
        get() = collection?.items?.getOrNull(currentIndex)

    val isCollection: Boolean
        get() = type == MediaType.VIDEO && (collection?.items?.size ?: 0) > 1

    fun progressKey(): String? {
        if (type != MediaType.VIDEO) return null
        val col = collection ?: return null
        if (col.collectionKey.isNotBlank()) return col.collectionKey
        return currentItem?.dedupKey()
    }

    fun currentUrl(): String {
        return when (type) {
            MediaType.LIVE -> {
                when (platform) {
                    Platform.BILIBILI ->
                        "https://www.bilibili.com/blackboard/live/live-activity-player.html?cid=$roomId&quality=0&danmaku=0"
                    Platform.YOUTUBE -> {
                        if (useEmbedFallback) {
                            "https://www.youtube.com/embed/$roomId?autoplay=1&enablejsapi=1&playsinline=1"
                        } else {
                            "https://www.youtube.com/watch?v=$roomId"
                        }
                    }
                }
            }

            MediaType.VIDEO -> {
                val item = currentItem
                item?.buildPlayUrl(startSec = initialSeekSec, useEmbed = useEmbedFallback)
                    ?: "about:blank"
            }
        }
    }
}

data class UndoDeleteSnapshot(
    val slotId: String,
    val deletedItem: MediaItem,
    val deletedIndex: Int,
    val previousCollection: CollectionMeta,
    val previousIndex: Int,
    val previousSec: Int,
    val previousFavorite: FavoriteItem?,
    val createdAtMs: Long = System.currentTimeMillis()
)

data class SearchResultEntry(
    val platform: Platform,
    val type: MediaType,
    val id: String,
    val title: String,
    val subtitle: String = ""
)

fun formatSeconds(totalSeconds: Int): String {
    val safe = totalSeconds.coerceAtLeast(0)
    val h = safe / 3600
    val m = (safe % 3600) / 60
    val s = safe % 60
    return if (h > 0) {
        String.format("%d:%02d:%02d", h, m, s)
    } else {
        String.format("%02d:%02d", m, s)
    }
}

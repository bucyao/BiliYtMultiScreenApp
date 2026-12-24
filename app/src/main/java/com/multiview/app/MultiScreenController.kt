package com.multiview.app

import android.content.Context
import android.net.Uri
import android.webkit.CookieManager
import com.multiview.app.data.AppMode
import com.multiview.app.data.AppPreferences
import com.multiview.app.data.BiliApiRepository
import com.multiview.app.data.CollectionMeta
import com.multiview.app.data.CollectionSourceMeta
import com.multiview.app.data.CollectionParser
import com.multiview.app.data.ColumnMode
import com.multiview.app.data.FavClickMode
import com.multiview.app.data.FavoriteItem
import com.multiview.app.data.LocalStore
import com.multiview.app.data.MediaItem
import com.multiview.app.data.MediaType
import com.multiview.app.data.OfflineParseResult
import com.multiview.app.data.Platform
import com.multiview.app.data.ProgressRecord
import com.multiview.app.data.SearchResultEntry
import com.multiview.app.data.SidebarRoom
import com.multiview.app.data.SidebarState
import com.multiview.app.data.SmartInputToken
import com.multiview.app.data.UndoDeleteSnapshot
import com.multiview.app.data.WindowSlot
import com.multiview.app.data.YouTubeRepository
import com.multiview.app.data.formatSeconds
import com.multiview.app.player.MultiWebViewPool
import com.multiview.app.player.PlayerBridgeCallbacks
import com.multiview.app.player.PlayerJsBridge
import com.multiview.app.player.PlaylistController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class MultiScreenUiState(
    val prefs: AppPreferences = AppPreferences(),
    val slots: List<WindowSlot> = emptyList(),
    val fullscreenSlotId: String? = null,
    val favorites: List<FavoriteItem> = emptyList(),
    val progressMap: Map<String, ProgressRecord> = emptyMap(),
    val sidebarState: SidebarState = SidebarState(),
    val statusBanner: String? = null,
    val loadingProgress: String? = null,
    val undoSnapshot: UndoDeleteSnapshot? = null,
    val searchResults: List<SearchResultEntry> = emptyList(),
    val isSearching: Boolean = false,
    val biliLoggedIn: Boolean = false,
    val ytLoggedIn: Boolean = false
)

class MultiScreenController(context: Context) : PlayerBridgeCallbacks {

    companion object {
        const val SIDEBAR_MAIN_SLOT_ID = "__sidebar_main_video__"
    }

    private val appContext = context.applicationContext
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val store = LocalStore(appContext)
    val biliRepo = BiliApiRepository()
    val ytRepo = YouTubeRepository()
    val webViewPool = MultiWebViewPool(appContext, this)

    private val _uiState = MutableStateFlow(loadInitialState())
    val uiState: StateFlow<MultiScreenUiState> = _uiState.asStateFlow()

    private val seekAccumulators = HashMap<String, Int>()
    private val seekDebounceJobs = HashMap<String, Job>()
    private var undoTimerJob: Job? = null
    private var bannerTimerJob: Job? = null
    private var tickerJob: Job? = null

    init {
        refreshLoginStatus()
        startTickerLoop()
    }

    private fun loadInitialState(): MultiScreenUiState {
        val prefs = store.loadPrefs()
        val favs = store.loadFavorites()
        val progress = store.loadProgressMap()
        val rawSidebar = store.loadSidebarState()

        // Sidebar auto-restore logic:
        // If autoRestore is enabled and activeRooms is non-empty, keep expanded & restore them.
        // If user manually cleared rooms (activeRooms empty), stay collapsed until user clicks 恢复上次.
        val resolvedSidebar = if (rawSidebar.autoRestore && rawSidebar.activeRooms.isNotEmpty()) {
            rawSidebar.copy(isExpanded = true)
        } else {
            rawSidebar.copy(isExpanded = false)
        }

        return MultiScreenUiState(
            prefs = prefs,
            favorites = favs,
            progressMap = progress,
            sidebarState = resolvedSidebar
        )
    }

    private fun startTickerLoop() {
        tickerJob?.cancel()
        tickerJob = scope.launch {
            var tick = 0
            while (true) {
                delay(1000L)
                tick++
                val currentSlots = _uiState.value.slots
                val autoAdvanceIds = mutableListOf<String>()

                if (currentSlots.any { it.fallbackTimerActive && !it.isPaused && it.type == MediaType.VIDEO }) {
                    _uiState.update { state ->
                        val updated = state.slots.map { slot ->
                            if (slot.fallbackTimerActive && !slot.isPaused && slot.type == MediaType.VIDEO) {
                                val nextSec = slot.currentSec + 1
                                val dur = slot.durationSec.takeIf { it > 0 }
                                    ?: slot.currentItem?.duration ?: 0
                                if (slot.autoPlayNext && dur > 0 && nextSec >= dur + 3) {
                                    autoAdvanceIds.add(slot.slotId)
                                }
                                slot.copy(currentSec = nextSec)
                            } else {
                                slot
                            }
                        }
                        state.copy(slots = updated)
                    }
                }

                for (id in autoAdvanceIds) {
                    handleAutoAdvance(id)
                }

                if (tick % 5 == 0) {
                    flushAllProgress()
                }
            }
        }
    }

    fun showStatus(message: String) {
        _uiState.update { it.copy(statusBanner = message) }
        bannerTimerJob?.cancel()
        bannerTimerJob = scope.launch {
            delay(3600L)
            _uiState.update { it.copy(statusBanner = null) }
        }
    }

    fun refreshLoginStatus() {
        val cm = CookieManager.getInstance()
        val biliCookie = runCatching { cm.getCookie("https://www.bilibili.com") }.getOrNull().orEmpty()
        val ytCookie = runCatching { cm.getCookie("https://www.youtube.com") }.getOrNull().orEmpty()
        val biliOk = biliCookie.contains("SESSDATA=")
        val ytOk = ytCookie.contains("SID=") || ytCookie.contains("SAPISID=") || ytCookie.contains("__Secure-3PSID=")
        _uiState.update { it.copy(biliLoggedIn = biliOk, ytLoggedIn = ytOk) }
    }

    // ==================== Preferences & Layout ====================

    fun setAppMode(mode: AppMode) {
        flushAllProgress()
        updatePrefs { it.copy(mode = mode) }
    }

    fun setColumnMode(columnMode: ColumnMode) = updatePrefs { it.copy(columnMode = columnMode) }
    fun setFavClickMode(mode: FavClickMode) = updatePrefs { it.copy(favClickMode = mode) }
    fun toggleTopBarHidden() = updatePrefs { it.copy(topBarHidden = !it.topBarHidden) }
    fun toggleEcoMode() = updatePrefs { it.copy(ecoModeEnabled = !it.ecoModeEnabled) }
    fun setSeekStep(sec: Int) = updatePrefs { it.copy(seekStepSec = sec) }

    private fun updatePrefs(transform: (AppPreferences) -> AppPreferences) {
        _uiState.update { state ->
            val next = transform(state.prefs)
            store.savePrefs(next)
            state.copy(prefs = next)
        }
    }

    // ==================== Smart Input & Parsing ====================

    fun submitSmartInput(rawInput: String, targetSidebar: Boolean = false) {
        val tokens = CollectionParser.parseSmartInput(rawInput)
        if (tokens.isEmpty()) {
            showStatus("未识别到有效的 B站 或 YouTube 房间号/链接")
            return
        }

        scope.launch {
            for (token in tokens) {
                resolveAndOpenToken(token, targetSidebar)
            }
        }
    }

    private suspend fun resolveAndOpenToken(token: SmartInputToken, targetSidebar: Boolean) {
        when (token) {
            is SmartInputToken.BiliShortLink -> {
                _uiState.update { it.copy(loadingProgress = "正在还原短链...") }
                val expanded = biliRepo.resolveB23ShortLink(token.url)
                _uiState.update { it.copy(loadingProgress = null) }
                val inner = CollectionParser.parseSingleToken(expanded)
                if (inner != null && inner !is SmartInputToken.BiliShortLink) {
                    resolveAndOpenToken(inner, targetSidebar)
                } else {
                    showStatus("短链解析失败：$expanded")
                }
            }

            is SmartInputToken.BiliLive -> {
                _uiState.update { it.copy(loadingProgress = "正在解析 B站直播间 ${token.roomId}...") }
                val (realId, title) = biliRepo.resolveRoomId(token.roomId)
                _uiState.update { it.copy(loadingProgress = null) }
                if (targetSidebar) {
                    addSidebarRoom(Platform.BILIBILI, realId, title)
                } else {
                    addLiveSlot(Platform.BILIBILI, realId, title)
                }
            }

            is SmartInputToken.BiliVideo -> {
                _uiState.update { it.copy(loadingProgress = "正在加载 B站视频 ${token.bvid}...") }
                val col = biliRepo.fetchVideoOrCollectionByBvid(token.bvid)
                _uiState.update { it.copy(loadingProgress = null) }
                if (col != null) {
                    val startIdx = col.items.indexOfFirst { it.bvid.equals(token.bvid, ignoreCase = true) }
                        .takeIf { it >= 0 } ?: 0
                    openCollectionSlot(col, explicitIndex = if (col.items.size == 1) 0 else startIdx, explicitSec = token.startSec)
                } else {
                    // Fallback single video without API metadata
                    val fallbackItem = MediaItem(Platform.BILIBILI, bvid = token.bvid, p = 1, title = token.bvid)
                    val fallbackCol = CollectionMeta(
                        collectionKey = "bili_bvid:${token.bvid}",
                        title = token.bvid,
                        platform = Platform.BILIBILI,
                        totalCount = 1,
                        items = listOf(fallbackItem)
                    )
                    openCollectionSlot(fallbackCol, explicitIndex = 0, explicitSec = token.startSec)
                }
            }

            is SmartInputToken.BiliSpaceSeason -> {
                _uiState.update { it.copy(loadingProgress = "正在拉取 B站合集...") }
                val col = biliRepo.fetchSpaceSeason(token.mid, token.seasonId) { fetched, total ->
                    _uiState.update { it.copy(loadingProgress = "正在分页拉取 B站合集：$fetched / $total") }
                }
                _uiState.update { it.copy(loadingProgress = null) }
                if (col != null) {
                    openCollectionSlot(col)
                    showStatus("已加载 B站合集「${col.title}」共 ${col.items.size} 集")
                } else {
                    showStatus("B站合集拉取失败，可使用「导入合集」离线 JSON 兜底")
                }
            }

            is SmartInputToken.BiliSpaceSeries -> {
                _uiState.update { it.copy(loadingProgress = "正在拉取 B站系列...") }
                val col = biliRepo.fetchSpaceSeries(token.mid, token.seriesId) { fetched, total ->
                    _uiState.update { it.copy(loadingProgress = "正在分页拉取 B站系列：$fetched / $total") }
                }
                _uiState.update { it.copy(loadingProgress = null) }
                if (col != null) {
                    openCollectionSlot(col)
                    showStatus("已加载 B站系列「${col.title}」共 ${col.items.size} 集")
                } else {
                    showStatus("B站系列拉取失败，可使用「导入合集」离线 JSON 兜底")
                }
            }

            is SmartInputToken.YouTubeVideo -> {
                if (targetSidebar || token.isLiveHint) {
                    val title = ytRepo.fetchVideoTitle(token.videoId)
                    if (targetSidebar) {
                        addSidebarRoom(Platform.YOUTUBE, token.videoId, title)
                    } else {
                        addLiveSlot(Platform.YOUTUBE, token.videoId, title)
                    }
                    return
                }

                // If both videoId and playlistId are present, import whole playlist and locate current video
                if (!token.playlistId.isNullOrBlank()) {
                    _uiState.update { it.copy(loadingProgress = "正在拉取 YouTube 播放列表...") }
                    val col = ytRepo.fetchPlaylist(token.playlistId) { fetched, _ ->
                        _uiState.update { it.copy(loadingProgress = "正在分页拉取 YouTube 播放列表：已加载 $fetched 条") }
                    }
                    _uiState.update { it.copy(loadingProgress = null) }
                    if (col != null) {
                        val targetIdx = col.items.indexOfFirst { it.videoId == token.videoId }
                            .takeIf { it >= 0 }
                        openCollectionSlot(col, explicitIndex = targetIdx, explicitSec = token.startSec)
                        showStatus("已导入 YouTube 播单「${col.title}」(${col.items.size} 条)")
                        return
                    }
                }

                val title = ytRepo.fetchVideoTitle(token.videoId)
                val item = MediaItem(
                    platform = Platform.YOUTUBE,
                    videoId = token.videoId,
                    title = title
                )
                val singleCol = CollectionMeta(
                    collectionKey = "yt_video:${token.videoId}",
                    title = title,
                    platform = Platform.YOUTUBE,
                    totalCount = 1,
                    items = listOf(item)
                )
                openCollectionSlot(singleCol, explicitIndex = 0, explicitSec = token.startSec)
            }

            is SmartInputToken.YouTubePlaylist -> {
                _uiState.update { it.copy(loadingProgress = "正在解析 YouTube 播放列表...") }
                val col = ytRepo.fetchPlaylist(token.playlistId) { fetched, _ ->
                    _uiState.update { it.copy(loadingProgress = "正在拉取 YouTube 播放列表：已加载 $fetched 条") }
                }
                _uiState.update { it.copy(loadingProgress = null) }
                if (col != null) {
                    openCollectionSlot(col)
                    showStatus("已加载 YouTube 播单「${col.title}」共 ${col.items.size} 条")
                } else {
                    showStatus("YouTube 播放列表解析失败，已切换至主视频页打开或可在导入面板粘贴链接")
                    navigateSidebarMain("https://www.youtube.com/playlist?list=${token.playlistId}")
                }
            }
        }
    }

    // ==================== Grid Window Management ====================

    fun addLiveSlot(platform: Platform, roomId: String, title: String) {
        val slot = WindowSlot(
            type = MediaType.LIVE,
            platform = platform,
            roomId = roomId,
            title = title.ifBlank { if (platform == Platform.YOUTUBE) "YT直播 $roomId" else "B站直播 $roomId" }
        )
        _uiState.update { it.copy(slots = it.slots + slot) }
        checkMultiWindowHint()
    }

    fun openCollectionSlot(
        collection: CollectionMeta,
        explicitIndex: Int? = null,
        explicitSec: Int = 0,
        replaceAll: Boolean = false
    ) {
        if (replaceAll) {
            clearAllGridSlots()
        }

        val saved = _uiState.value.progressMap[collection.collectionKey]
        val (startIdx, startSec, isCrossPage) = if (explicitIndex != null && explicitSec > 0) {
            Triple(explicitIndex.coerceIn(0, (collection.items.size - 1).coerceAtLeast(0)), explicitSec, false)
        } else if (saved != null) {
            PlaylistController.computeResumeStart(collection, saved)
        } else {
            Triple(
                (explicitIndex ?: 0).coerceIn(0, (collection.items.size - 1).coerceAtLeast(0)),
                explicitSec.coerceAtLeast(0),
                false
            )
        }

        val initialDuration = collection.items.getOrNull(startIdx)?.duration ?: 0
        val slot = WindowSlot(
            type = MediaType.VIDEO,
            platform = collection.items.getOrNull(startIdx)?.platform ?: collection.platform,
            title = collection.title,
            collection = collection,
            currentIndex = startIdx,
            currentSec = startSec,
            initialSeekSec = startSec,
            durationSec = initialDuration,
            pendingCrossPageIndex = if (isCrossPage) saved?.index else null,
            pendingCrossPageKey = if (isCrossPage) saved?.itemKey else null,
            pendingCrossPageSec = if (isCrossPage) (saved?.sec ?: 0) else 0,
            reloadToken = System.nanoTime()
        )
        _uiState.update { it.copy(slots = it.slots + slot) }
        if (isCrossPage) {
            showStatus("记忆点位于未载入分页（第 ${(saved?.index ?: 0) + 1} 集），已保护原进度，追加后续页后将自动跳转")
        }
        checkMultiWindowHint()
    }

    /**
     * CRITICAL ANTI-BUG RULE #1:
     * When upgrading a single video slot in-place into a full collection,
     * mark old slot skipCleanupSave = true and destroy it FIRST before initializing the new collection slot,
     * preventing old single-video progress from overwriting collection progress.
     */
    fun upgradeSlotToCollection(oldSlotId: String, newCollection: CollectionMeta) {
        _uiState.update { state ->
            state.copy(
                slots = state.slots.map {
                    if (it.slotId == oldSlotId) it.copy(skipCleanupSave = true) else it
                }
            )
        }
        webViewPool.destroySlot(oldSlotId, onBeforeDestroySave = null)
        _uiState.update { state ->
            state.copy(
                slots = state.slots.filterNot { it.slotId == oldSlotId },
                fullscreenSlotId = if (state.fullscreenSlotId == oldSlotId) null else state.fullscreenSlotId
            )
        }
        openCollectionSlot(newCollection)
    }

    fun closeGridSlot(slotId: String) {
        val slot = _uiState.value.slots.find { it.slotId == slotId }
        webViewPool.destroySlot(slotId) {
            if (slot != null && !slot.skipCleanupSave) {
                saveProgressForSlot(slot)
            }
        }
        _uiState.update { state ->
            state.copy(
                slots = state.slots.filterNot { it.slotId == slotId },
                fullscreenSlotId = if (state.fullscreenSlotId == slotId) null else state.fullscreenSlotId
            )
        }
    }

    fun clearAllGridSlots() {
        val slotsToClear = _uiState.value.slots
        for (slot in slotsToClear) {
            webViewPool.destroySlot(slot.slotId) {
                if (!slot.skipCleanupSave) saveProgressForSlot(slot)
            }
        }
        _uiState.update { it.copy(slots = emptyList(), fullscreenSlotId = null) }
    }

    fun toggleFullscreenSlot(slotId: String) {
        _uiState.update { state ->
            val next = if (state.fullscreenSlotId == slotId) null else slotId
            state.copy(fullscreenSlotId = next)
        }
    }

    fun toggleSlotMute(slotId: String) {
        var newMuted = false
        _uiState.update { state ->
            state.copy(
                slots = state.slots.map { slot ->
                    if (slot.slotId == slotId) {
                        newMuted = !slot.isMuted
                        slot.copy(isMuted = newMuted)
                    } else slot
                }
            )
        }
        webViewPool.updateMuted(slotId, newMuted)
    }

    fun toggleSlotEmbedMode(slotId: String) {
        _uiState.update { state ->
            state.copy(
                slots = state.slots.map { slot ->
                    if (slot.slotId == slotId) {
                        slot.copy(
                            useEmbedFallback = !slot.useEmbedFallback,
                            initialSeekSec = slot.currentSec,
                            reloadToken = System.nanoTime()
                        )
                    } else slot
                }
            )
        }
    }

    private fun checkMultiWindowHint() {
        val count = _uiState.value.slots.size
        if (count >= 3 && !_uiState.value.prefs.ecoModeEnabled) {
            showStatus("当前已开 $count 窗，若平板硬件解码吃紧可在顶栏开启「多开省流」")
        }
    }

    // ==================== Playback Controls ====================

    fun stepSeek(slotId: String, deltaSec: Int) {
        val accumulated = (seekAccumulators[slotId] ?: 0) + deltaSec
        seekAccumulators[slotId] = accumulated

        seekDebounceJobs[slotId]?.cancel()
        seekDebounceJobs[slotId] = scope.launch {
            delay(350L)
            val totalDelta = seekAccumulators.remove(slotId) ?: 0
            if (totalDelta == 0) return@launch
            val slot = _uiState.value.slots.find { it.slotId == slotId } ?: return@launch
            val targetSec = (slot.currentSec + totalDelta).coerceAtLeast(0)
            val wv = webViewPool.get(slotId)

            PlayerJsBridge.evaluateSeekDelta(wv, totalDelta) { handled ->
                if (handled) {
                    updateSlot(slotId) { it.copy(currentSec = targetSec) }
                    saveProgressForSlot(slot.copy(currentSec = targetSec))
                } else {
                    // Fallback: reload with t= parameter
                    val updated = slot.copy(
                        currentSec = targetSec,
                        initialSeekSec = targetSec,
                        reloadToken = System.nanoTime()
                    )
                    updateSlot(slotId) { updated }
                    saveProgressForSlot(updated)
                }
            }
        }
    }

    fun jumpToExactTime(slotId: String, expr: String) {
        val slot = _uiState.value.slots.find { it.slotId == slotId } ?: return
        val target = PlaylistController.parseTimeExpression(expr, slot.currentSec)
        if (target == null) {
            showStatus("时间格式无效，请输入如 90、1:30、+15 或 -10")
            return
        }
        val wv = webViewPool.get(slotId)
        PlayerJsBridge.evaluateSeekTo(wv, target) { handled ->
            if (handled) {
                updateSlot(slotId) { it.copy(currentSec = target) }
                saveProgressForSlot(slot.copy(currentSec = target))
            } else {
                val updated = slot.copy(
                    currentSec = target,
                    initialSeekSec = target,
                    reloadToken = System.nanoTime()
                )
                updateSlot(slotId) { updated }
                saveProgressForSlot(updated)
            }
        }
    }

    fun togglePlayPause(slotId: String) {
        val slot = _uiState.value.slots.find { it.slotId == slotId } ?: return
        PlayerJsBridge.evaluateTogglePlay(webViewPool.get(slotId))
        val updated = slot.copy(isPaused = !slot.isPaused)
        updateSlot(slotId) { updated }
        saveProgressForSlot(updated)
    }

    fun replayCurrent(slotId: String) {
        val slot = _uiState.value.slots.find { it.slotId == slotId } ?: return
        PlayerJsBridge.evaluateReplay(webViewPool.get(slotId)) { handled ->
            if (handled) {
                updateSlot(slotId) { it.copy(currentSec = 0, isPaused = false, fallbackTimerToken = System.nanoTime()) }
            } else {
                updateSlot(slotId) {
                    it.copy(
                        currentSec = 0,
                        initialSeekSec = 0,
                        isPaused = false,
                        fallbackTimerToken = System.nanoTime(),
                        reloadToken = System.nanoTime()
                    )
                }
            }
        }
    }

    /**
     * CRITICAL ANTI-BUG RULE #2:
     * Re-enabling autoPlayNext after finishing a non-loop playlist MUST restart the countdown/timer cleanly.
     */
    fun toggleAutoPlayNext(slotId: String) {
        updateSlot(slotId) { slot ->
            val nextEnabled = !slot.autoPlayNext
            slot.copy(
                autoPlayNext = nextEnabled,
                isPaused = if (nextEnabled) false else slot.isPaused,
                fallbackTimerToken = if (nextEnabled) System.nanoTime() else slot.fallbackTimerToken
            )
        }
    }

    fun toggleLoop(slotId: String) {
        updateSlot(slotId) { it.copy(loopEnabled = !it.loopEnabled) }
    }

    fun toggleShuffle(slotId: String) {
        updateSlot(slotId) { slot ->
            val enable = !slot.shuffleEnabled
            val total = slot.collection?.items?.size ?: 0
            val pool = if (enable) PlaylistController.buildShuffledPool(total, slot.currentIndex) else emptyList()
            slot.copy(shuffleEnabled = enable, shufflePool = pool)
        }
    }

    fun nextEpisode(slotId: String) {
        val slot = _uiState.value.slots.find { it.slotId == slotId } ?: return
        saveProgressForSlot(slot)
        val next = PlaylistController.nextEpisode(slot)
        if (next != null) {
            updateSlot(slotId) { next }
            saveProgressForSlot(next)
        } else {
            showStatus("已是合集最后一集（可开启「循环」重新播放）")
        }
    }

    fun prevEpisode(slotId: String) {
        val slot = _uiState.value.slots.find { it.slotId == slotId } ?: return
        saveProgressForSlot(slot)
        val prev = PlaylistController.prevEpisode(slot)
        if (prev != null) {
            updateSlot(slotId) { prev }
            saveProgressForSlot(prev)
        } else {
            showStatus("已是合集第 1 集")
        }
    }

    fun selectEpisode(slotId: String, index: Int) {
        val slot = _uiState.value.slots.find { it.slotId == slotId } ?: return
        saveProgressForSlot(slot)
        val jumped = PlaylistController.jumpTo(slot, index, 0)
        updateSlot(slotId) { jumped }
        saveProgressForSlot(jumped)
    }

    private fun handleAutoAdvance(slotId: String) {
        val slot = _uiState.value.slots.find { it.slotId == slotId } ?: return
        if (!slot.autoPlayNext) return
        val next = PlaylistController.nextEpisode(slot)
        if (next != null) {
            updateSlot(slotId) { next }
            saveProgressForSlot(next)
        } else {
            // Reached end of non-looping playlist: pause auto-play so re-enabling restarts cleanly
            updateSlot(slotId) { it.copy(autoPlayNext = false, isPaused = true) }
            showStatus("合集「${slot.title}」已播放完毕")
        }
    }

    // ==================== Delete Current Episode + 4.5s Undo ====================

    fun deleteCurrentEpisode(slotId: String) {
        val slot = _uiState.value.slots.find { it.slotId == slotId } ?: return
        val oldCol = slot.collection ?: return
        val oldFav = _uiState.value.favorites.find { it.collectionKey == oldCol.collectionKey }

        val (updatedSlot, deletedItem) = PlaylistController.deleteCurrentEpisode(slot)
        if (deletedItem == null) return

        val snapshot = UndoDeleteSnapshot(
            slotId = slotId,
            deletedItem = deletedItem,
            deletedIndex = slot.currentIndex,
            previousCollection = oldCol,
            previousIndex = slot.currentIndex,
            previousSec = slot.currentSec,
            previousFavorite = oldFav
        )

        if (updatedSlot == null) {
            // Deleted the last remaining item in this collection
            closeGridSlot(slotId)
        } else {
            updateSlot(slotId) { updatedSlot }
            saveProgressForSlot(updatedSlot)

            // Sync back to favorites (migrate favorite ID if index 0 was deleted)
            val newCol = updatedSlot.collection
            if (oldFav != null && newCol != null) {
                val migratedFav = oldFav.copy(
                    id = newCol.items.firstOrNull()?.primaryId() ?: oldFav.id,
                    totalCount = newCol.items.size,
                    items = newCol.items
                )
                upsertFavorite(migratedFav)
            }
        }

        _uiState.update { it.copy(undoSnapshot = snapshot) }
        undoTimerJob?.cancel()
        undoTimerJob = scope.launch {
            delay(4500L)
            _uiState.update { it.copy(undoSnapshot = null) }
        }
    }

    fun undoDeleteEpisode() {
        val snap = _uiState.value.undoSnapshot ?: return
        undoTimerJob?.cancel()
        _uiState.update { it.copy(undoSnapshot = null) }

        val existingSlot = _uiState.value.slots.find { it.slotId == snap.slotId }
        if (existingSlot != null) {
            val restored = existingSlot.copy(
                collection = snap.previousCollection,
                currentIndex = snap.previousIndex,
                currentSec = snap.previousSec,
                initialSeekSec = snap.previousSec,
                reloadToken = System.nanoTime()
            )
            updateSlot(snap.slotId) { restored }
            saveProgressForSlot(restored)
        } else {
            openCollectionSlot(
                collection = snap.previousCollection,
                explicitIndex = snap.previousIndex,
                explicitSec = snap.previousSec
            )
        }

        if (snap.previousFavorite != null) {
            upsertFavorite(snap.previousFavorite)
        }
        showStatus("已撤销删除：${snap.deletedItem.displayTitle(snap.deletedIndex)}")
    }

    // ==================== Collection Update & Append Pages ====================

    fun checkCollectionUpdate(slotId: String) {
        val slot = _uiState.value.slots.find { it.slotId == slotId } ?: return
        val col = slot.collection ?: return
        val meta = col.sourceMeta

        scope.launch {
            _uiState.update { it.copy(loadingProgress = "正在检查「${col.title}」更新...") }
            val fetched: CollectionMeta? = when (meta.sourceType) {
                "bili_season" -> biliRepo.fetchSpaceSeason(meta.mid, meta.seasonId) { f, t ->
                    _uiState.update { it.copy(loadingProgress = "查更新中：$f / $t") }
                }

                "bili_series" -> biliRepo.fetchSpaceSeries(meta.mid, meta.seriesId) { f, t ->
                    _uiState.update { it.copy(loadingProgress = "查更新中：$f / $t") }
                }

                "bili_bvid" -> biliRepo.fetchVideoOrCollectionByBvid(meta.bvid)
                "yt_playlist" -> ytRepo.fetchPlaylist(meta.playlistId) { f, _ ->
                    _uiState.update { it.copy(loadingProgress = "查 YouTube 更新中：已扫描 $f 条") }
                }

                else -> {
                    // Try inferring from collectionKey
                    when {
                        col.collectionKey.startsWith("yt_playlist:") ->
                            ytRepo.fetchPlaylist(col.collectionKey.removePrefix("yt_playlist:"))
                        col.collectionKey.startsWith("bili_bvid:") ->
                            biliRepo.fetchVideoOrCollectionByBvid(col.collectionKey.removePrefix("bili_bvid:"))
                        else -> null
                    }
                }
            }
            _uiState.update { it.copy(loadingProgress = null) }

            if (fetched == null) {
                showStatus("无法自动拉取更新（请确认合集来源或使用「+追加页」手动合并）")
                return@launch
            }

            val merge = CollectionParser.mergeUpdatedCollection(
                existing = col,
                fetched = fetched,
                currentIndex = slot.currentIndex,
                shufflePool = slot.shufflePool
            )

            // Zero-interruption update: DO NOT touch reloadToken so current video keeps playing seamlessly!
            var updatedSlot = slot.copy(
                collection = merge.mergedCollection,
                currentIndex = merge.newCurrentIndex,
                shufflePool = merge.newShufflePool
            )

            // Check if a protected cross-page bookmark is now loaded!
            updatedSlot = resolveCrossPageIfReady(updatedSlot)
            updateSlot(slotId) { updatedSlot }

            // Sync updated collection back to favorites if favorited
            val fav = _uiState.value.favorites.find { it.collectionKey == col.collectionKey }
            if (fav != null) {
                upsertFavorite(
                    fav.copy(
                        totalCount = merge.mergedCollection.effectiveTotal,
                        items = merge.mergedCollection.items
                    )
                )
            }

            val msg = when {
                merge.addedCount == 0 -> "已是最新（共 ${merge.mergedCollection.items.size} 集）"
                merge.prependedCount > 0 ->
                    "发现倒序新集！已置顶 ${merge.prependedCount} 集（共新增 ${merge.addedCount} 集），当前播放不中断"
                else -> "已新增 ${merge.addedCount} 集（共 ${merge.mergedCollection.items.size} 集），当前播放不中断"
            }
            showStatus(msg)
        }
    }

    fun appendOfflineTextToSlot(slotId: String, rawText: String) {
        val slot = _uiState.value.slots.find { it.slotId == slotId } ?: return
        val col = slot.collection ?: return
        when (val res = CollectionParser.parseOfflineText(rawText, col.title)) {
            is OfflineParseResult.AllInvalid -> {
                showStatus("已过滤全部 ${res.filteredCount} 条失效视频，未追加任何条目")
            }

            is OfflineParseResult.Error -> showStatus(res.message)
            is OfflineParseResult.Success -> {
                val merge = CollectionParser.mergeUpdatedCollection(
                    existing = col,
                    fetched = res.collection,
                    currentIndex = slot.currentIndex,
                    shufflePool = slot.shufflePool
                )
                var updatedSlot = slot.copy(
                    collection = merge.mergedCollection,
                    currentIndex = merge.newCurrentIndex,
                    shufflePool = merge.newShufflePool
                )
                updatedSlot = resolveCrossPageIfReady(updatedSlot)
                updateSlot(slotId) { updatedSlot }

                val fav = _uiState.value.favorites.find { it.collectionKey == col.collectionKey }
                if (fav != null) {
                    upsertFavorite(
                        fav.copy(
                            totalCount = merge.mergedCollection.effectiveTotal,
                            items = merge.mergedCollection.items
                        )
                    )
                }
                showStatus("已追加合并 ${merge.addedCount} 集（过滤失效 ${res.filteredInvalidCount} 条）")
            }
        }
    }

    private fun resolveCrossPageIfReady(slot: WindowSlot): WindowSlot {
        val pendingKey = slot.pendingCrossPageKey
        val pendingIdx = slot.pendingCrossPageIndex
        val items = slot.collection?.items ?: return slot
        if (pendingKey.isNullOrBlank() && pendingIdx == null) return slot

        val matchIdx = when {
            !pendingKey.isNullOrBlank() -> items.indexOfFirst { it.dedupKey() == pendingKey }
            pendingIdx != null && pendingIdx in items.indices -> pendingIdx
            else -> -1
        }
        if (matchIdx >= 0) {
            showStatus("已载入记忆点所在分页，自动跳回第 ${matchIdx + 1} 集 ${formatSeconds(slot.pendingCrossPageSec)}")
            return PlaylistController.jumpTo(slot, matchIdx, slot.pendingCrossPageSec)
        }
        return slot
    }

    // ==================== Offline Import & Multi-File Import ====================

    fun importOfflineTextAsNewSlot(rawText: String, titleHint: String) {
        when (val res = CollectionParser.parseOfflineText(rawText, titleHint.ifBlank { "导入合集" })) {
            is OfflineParseResult.AllInvalid -> {
                showStatus("解析完成：JSON 中的 ${res.filteredCount} 条视频均为已失效/已删除视频，已全部拦截")
            }

            is OfflineParseResult.Error -> showStatus(res.message)
            is OfflineParseResult.Success -> {
                openCollectionSlot(res.collection)
                val filterNote = if (res.filteredInvalidCount > 0) "（已自动过滤 ${res.filteredInvalidCount} 条失效视频）" else ""
                showStatus("已导入「${res.collection.title}」共 ${res.collection.items.size} 集$filterNote")
            }
        }
    }

    fun importMultipleFiles(uris: List<Uri>, titleHint: String) {
        val pairs = uris.mapIndexedNotNull { idx, uri ->
            val content = store.readTextFromUri(uri) ?: return@mapIndexedNotNull null
            val name = uri.lastPathSegment ?: "file_$idx.json"
            Pair(name, content)
        }
        if (pairs.isEmpty()) {
            showStatus("未能读取所选文件")
            return
        }
        when (val res = CollectionParser.mergeMultipleFiles(pairs, titleHint)) {
            is OfflineParseResult.AllInvalid -> {
                showStatus("所选文件中 ${res.filteredCount} 条均为失效视频，已全部过滤")
            }

            is OfflineParseResult.Error -> showStatus(res.message)
            is OfflineParseResult.Success -> {
                openCollectionSlot(res.collection)
                showStatus("已排序合并 ${pairs.size} 个文件，共 ${res.collection.items.size} 集")
            }
        }
    }

    // ==================== Progress & Bookmarking ====================

    fun saveProgressForSlot(slot: WindowSlot) {
        if (slot.type != MediaType.VIDEO) return
        if (PlaylistController.shouldSkipProgressWrite(slot)) return
        val key = slot.progressKey() ?: return
        val item = slot.currentItem ?: return
        val record = ProgressRecord(
            index = slot.currentIndex,
            itemKey = item.dedupKey(),
            sec = slot.currentSec.coerceAtLeast(0),
            total = slot.collection?.effectiveTotal ?: 1,
            title = item.displayTitle(slot.currentIndex),
            updatedAt = System.currentTimeMillis()
        )
        _uiState.update { state ->
            val nextMap = state.progressMap.toMutableMap()
            nextMap[key] = record
            store.saveProgressMap(nextMap)
            state.copy(progressMap = nextMap)
        }
    }

    fun manualBookmarkOrReset(slotId: String, inputExpr: String) {
        val slot = _uiState.value.slots.find { it.slotId == slotId } ?: return
        val trimmed = inputExpr.trim().lowercase()
        if (trimmed == "r" || trimmed == "reset" || trimmed == "重置") {
            val key = slot.progressKey()
            if (key != null) {
                _uiState.update { state ->
                    val nextMap = state.progressMap.toMutableMap()
                    nextMap.remove(key)
                    store.saveProgressMap(nextMap)
                    state.copy(progressMap = nextMap)
                }
            }
            val resetSlot = PlaylistController.jumpTo(slot, 0, 0)
            updateSlot(slotId) { resetSlot }
            showStatus("已重置记忆点并回到第 1 集 00:00")
            return
        }

        if (trimmed.isEmpty()) {
            saveProgressForSlot(slot)
            showStatus("已保存当前进度：第 ${slot.currentIndex + 1} 集 ${formatSeconds(slot.currentSec)}")
            return
        }

        val parsedSec = PlaylistController.parseTimeExpression(trimmed, slot.currentSec)
        if (parsedSec == null) {
            showStatus("格式错误：请输入 分:秒、秒数 或 r/reset/重置")
            return
        }

        // Non-refresh calibration via JS Bridge if possible
        PlayerJsBridge.evaluateSeekTo(webViewPool.get(slotId), parsedSec) { handled ->
            val calibrated = if (handled) {
                slot.copy(currentSec = parsedSec)
            } else {
                slot.copy(currentSec = parsedSec, initialSeekSec = parsedSec, reloadToken = System.nanoTime())
            }
            updateSlot(slotId) { calibrated }
            saveProgressForSlot(calibrated)
            showStatus("已校准并记录进度：${formatSeconds(parsedSec)}")
        }
    }

    fun flushAllProgress() {
        val slots = _uiState.value.slots
        var changed = false
        val nextMap = _uiState.value.progressMap.toMutableMap()
        for (slot in slots) {
            if (slot.type != MediaType.VIDEO || PlaylistController.shouldSkipProgressWrite(slot)) continue
            val key = slot.progressKey() ?: continue
            val item = slot.currentItem ?: continue
            nextMap[key] = ProgressRecord(
                index = slot.currentIndex,
                itemKey = item.dedupKey(),
                sec = slot.currentSec.coerceAtLeast(0),
                total = slot.collection?.effectiveTotal ?: 1,
                title = item.displayTitle(slot.currentIndex),
                updatedAt = System.currentTimeMillis()
            )
            changed = true
        }
        if (changed) {
            store.saveProgressMap(nextMap)
            _uiState.update { it.copy(progressMap = nextMap) }
        }
    }

    // ==================== Favorites & Backup v2/v3 ====================

    fun favoriteSlot(slotId: String) {
        val slot = _uiState.value.slots.find { it.slotId == slotId } ?: return
        val fav = when (slot.type) {
            MediaType.LIVE -> FavoriteItem(
                type = MediaType.LIVE,
                platform = slot.platform,
                name = slot.title.ifBlank { slot.roomId },
                id = slot.roomId
            )

            MediaType.VIDEO -> {
                val col = slot.collection ?: return
                FavoriteItem(
                    type = MediaType.VIDEO,
                    platform = col.platform,
                    name = col.title,
                    id = col.items.firstOrNull()?.primaryId().orEmpty(),
                    collectionKey = col.collectionKey,
                    totalCount = col.effectiveTotal,
                    items = col.items,
                    sourceMeta = col.sourceMeta
                )
            }
        }
        upsertFavorite(fav)
        showStatus("已收藏：${fav.name}")
    }

    fun upsertFavorite(fav: FavoriteItem) {
        _uiState.update { state ->
            val key = fav.uniqueKey()
            val list = state.favorites.filterNot { it.uniqueKey() == key } + fav
            store.saveFavorites(list)
            state.copy(favorites = list)
        }
    }

    fun removeFavorite(fav: FavoriteItem) {
        _uiState.update { state ->
            val key = fav.uniqueKey()
            val list = state.favorites.filterNot { it.uniqueKey() == key }
            store.saveFavorites(list)
            state.copy(favorites = list)
        }
        showStatus("已移除收藏：${fav.name}")
    }

    fun openFavorite(fav: FavoriteItem) {
        val replace = _uiState.value.prefs.favClickMode == FavClickMode.SINGLE
        if (fav.type == MediaType.LIVE) {
            if (replace) clearAllGridSlots()
            addLiveSlot(fav.platform, fav.id, fav.name)
            return
        }

        val items = fav.items.orEmpty()
        if (items.isNotEmpty()) {
            val col = CollectionMeta(
                collectionKey = fav.collectionKey ?: "${fav.platform.wireName}:${fav.id}",
                title = fav.name,
                platform = fav.platform,
                totalCount = fav.totalCount ?: items.size,
                items = items,
                sourceMeta = fav.sourceMeta ?: CollectionSourceMeta()
            )
            openCollectionSlot(col, replaceAll = replace)
        } else if (fav.id.isNotBlank()) {
            if (replace) clearAllGridSlots()
            val input = if (fav.platform == Platform.YOUTUBE) {
                "https://www.youtube.com/watch?v=${fav.id}"
            } else {
                fav.id
            }
            submitSmartInput(input)
        }
    }

    fun exportBackup(uri: Uri) {
        flushAllProgress()
        val state = _uiState.value
        store.exportBackupToUri(uri, state.favorites, state.progressMap)
            .onSuccess { showStatus("已导出完整备份 (v3，含 ${state.favorites.size} 条收藏)") }
            .onFailure { showStatus("备份导出失败：${it.message}") }
    }

    fun importBackup(uri: Uri) {
        store.importBackupFromUri(uri)
            .onSuccess { payload ->
                applyBackupPayload(payload)
            }
            .onFailure { showStatus("备份导入失败：${it.message}") }
    }

    fun importBackupText(rawJson: String) {
        store.parseBackupJson(rawJson)
            .onSuccess { payload -> applyBackupPayload(payload) }
            .onFailure { showStatus("备份文本解析失败：${it.message}") }
    }

    private fun applyBackupPayload(payload: com.multiview.app.data.BackupPayload) {
        _uiState.update { state ->
            val mergedFavs = (state.favorites + payload.favs)
                .associateBy { it.uniqueKey() }
                .values.toList()
            val mergedProgress = state.progressMap.toMutableMap().apply {
                putAll(payload.progressMap)
            }
            store.saveFavorites(mergedFavs)
            store.saveProgressMap(mergedProgress)
            state.copy(favorites = mergedFavs, progressMap = mergedProgress)
        }
        showStatus("已无损导入 v${payload.version} 备份：${payload.favs.size} 条收藏、${payload.progressMap.size} 条进度")
    }

    // ==================== Search ====================

    fun searchBiliRooms(keyword: String) {
        if (keyword.isBlank()) return
        scope.launch {
            _uiState.update { it.copy(isSearching = true, searchResults = emptyList()) }
            val results = biliRepo.searchLiveRooms(keyword)
            _uiState.update { it.copy(isSearching = false, searchResults = results) }
        }
    }

    fun openSearchResult(entry: SearchResultEntry, addToFavOnly: Boolean = false) {
        if (addToFavOnly) {
            upsertFavorite(
                FavoriteItem(
                    type = entry.type,
                    platform = entry.platform,
                    name = entry.title,
                    id = entry.id
                )
            )
            showStatus("已加入收藏：${entry.title}")
        } else {
            if (entry.type == MediaType.LIVE) {
                addLiveSlot(entry.platform, entry.id, entry.title)
            } else {
                submitSmartInput(entry.id)
            }
            showStatus("已追加到多屏：${entry.title}")
        }
    }

    // ==================== Mode B: Sidebar Mode ====================

    fun navigateSidebarMain(url: String) {
        val clean = url.trim().let {
            if (it.startsWith("http://") || it.startsWith("https://")) it else "https://$it"
        }
        updateSidebarState { it.copy(mainUrl = clean) }
        webViewPool.navigate(SIDEBAR_MAIN_SLOT_ID, clean)
    }

    fun switchSidebarPlatform(platform: Platform) {
        val url = if (platform == Platform.YOUTUBE) "https://www.youtube.com/" else "https://www.bilibili.com/"
        navigateSidebarMain(url)
    }

    fun toggleSidebarExpanded() {
        updateSidebarState { it.copy(isExpanded = !it.isExpanded) }
    }

    fun toggleSidebarHeaderCollapsed() {
        updateSidebarState { it.copy(headerCollapsed = !it.headerCollapsed) }
    }

    fun setSidebarWidth(percent: Int) {
        updateSidebarState { it.copy(widthPercent = percent) }
    }

    fun setSidebarColumns(cols: Int) {
        updateSidebarState { it.copy(columns = cols) }
    }

    fun toggleSidebarAutoRestore() {
        updateSidebarState { it.copy(autoRestore = !it.autoRestore) }
    }

    fun toggleSidebarAntiOcclusion() {
        var nextEnabled = true
        updateSidebarState {
            nextEnabled = !it.antiOcclusion
            it.copy(antiOcclusion = nextEnabled)
        }
        webViewPool.updateAntiOcclusion(SIDEBAR_MAIN_SLOT_ID, nextEnabled)
    }

    fun toggleMainVideoMuted() {
        var nextMuted = false
        updateSidebarState {
            nextMuted = !it.mainVideoMuted
            it.copy(mainVideoMuted = nextMuted)
        }
        webViewPool.updateMuted(SIDEBAR_MAIN_SLOT_ID, nextMuted)
    }

    fun addSidebarRoom(platform: Platform, roomId: String, title: String) {
        val room = SidebarRoom(
            platform = platform,
            roomId = roomId,
            title = title.ifBlank { if (platform == Platform.YOUTUBE) "YT直播 $roomId" else "B站直播 $roomId" }
        )
        updateSidebarState { state ->
            val nextActive = state.activeRooms + room
            state.copy(
                activeRooms = nextActive,
                lastRooms = nextActive,
                isExpanded = true
            )
        }
    }

    fun removeSidebarRoom(slotId: String) {
        webViewPool.destroySlot(slotId)
        updateSidebarState { state ->
            val nextActive = state.activeRooms.filterNot { it.slotId == slotId }
            state.copy(
                activeRooms = nextActive,
                lastRooms = if (nextActive.isNotEmpty()) nextActive else state.lastRooms
            )
        }
    }

    fun toggleSidebarRoomMute(slotId: String) {
        var newMuted = false
        updateSidebarState { state ->
            state.copy(
                activeRooms = state.activeRooms.map { r ->
                    if (r.slotId == slotId) {
                        newMuted = !r.isMuted
                        r.copy(isMuted = newMuted)
                    } else r
                }
            )
        }
        webViewPool.updateMuted(slotId, newMuted)
    }

    fun clearSidebarRooms() {
        val current = _uiState.value.sidebarState.activeRooms
        for (room in current) {
            webViewPool.destroySlot(room.slotId)
        }
        // Preserve lastRooms so user can click 恢复上次, while activeRooms becomes empty
        updateSidebarState { state ->
            state.copy(
                lastRooms = if (state.activeRooms.isNotEmpty()) state.activeRooms else state.lastRooms,
                activeRooms = emptyList()
            )
        }
        showStatus("已清空侧边栏直播（可点「恢复上次」找回）")
    }

    fun restoreLastSidebarRooms() {
        val last = _uiState.value.sidebarState.lastRooms
        if (last.isEmpty()) {
            showStatus("暂无可恢复的历史直播间")
            return
        }
        updateSidebarState { it.copy(activeRooms = last, isExpanded = true) }
    }

    private fun updateSidebarState(transform: (SidebarState) -> SidebarState) {
        _uiState.update { state ->
            val next = transform(state.sidebarState)
            store.saveSidebarState(next)
            state.copy(sidebarState = next)
        }
    }

    // ==================== PlayerBridgeCallbacks ====================

    override fun onTimeUpdate(
        slotId: String,
        currentSec: Int,
        durationSec: Int,
        isPaused: Boolean,
        isMuted: Boolean
    ) {
        if (slotId == SIDEBAR_MAIN_SLOT_ID) {
            if (_uiState.value.sidebarState.mainVideoMuted != isMuted) {
                updateSidebarState { it.copy(mainVideoMuted = isMuted) }
            }
            return
        }

        updateSlot(slotId) { slot ->
            slot.copy(
                currentSec = currentSec,
                durationSec = if (durationSec > 0) durationSec else slot.durationSec,
                isPaused = isPaused,
                isMuted = isMuted,
                fallbackTimerActive = false
            )
        }
    }

    override fun onVideoEnded(slotId: String) {
        if (slotId == SIDEBAR_MAIN_SLOT_ID) return
        handleAutoAdvance(slotId)
    }

    override fun onMuteChanged(slotId: String, isMuted: Boolean) {
        if (slotId == SIDEBAR_MAIN_SLOT_ID) {
            updateSidebarState { it.copy(mainVideoMuted = isMuted) }
            return
        }
        updateSlot(slotId) { it.copy(isMuted = isMuted) }
    }

    override fun onFallbackNeeded(slotId: String) {
        if (slotId == SIDEBAR_MAIN_SLOT_ID) return
        updateSlot(slotId) { it.copy(fallbackTimerActive = true) }
    }

    private fun updateSlot(slotId: String, transform: (WindowSlot) -> WindowSlot) {
        _uiState.update { state ->
            state.copy(
                slots = state.slots.map { if (it.slotId == slotId) transform(it) else it }
            )
        }
    }

    fun onDestroy() {
        tickerJob?.cancel()
        webViewPool.destroyAll { flushAllProgress() }
    }
}

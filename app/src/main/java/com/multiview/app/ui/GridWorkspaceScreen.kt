@file:OptIn(ExperimentalMaterial3Api::class)

package com.multiview.app.ui

import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.multiview.app.MultiScreenController
import com.multiview.app.MultiScreenUiState
import com.multiview.app.data.AppMode
import com.multiview.app.data.ColumnMode
import com.multiview.app.data.FavClickMode
import com.multiview.app.data.MediaType
import com.multiview.app.data.Platform
import com.multiview.app.data.WindowSlot
import com.multiview.app.data.formatSeconds
import com.multiview.app.player.WebViewSlotConfig

@Composable
fun GridWorkspaceScreen(
    controller: MultiScreenController,
    state: MultiScreenUiState,
    onExportBackupClick: () -> Unit,
    onImportBackupClick: () -> Unit,
    onPickMultiImportFiles: (String) -> Unit,
    onOpenAccountDialog: () -> Unit,
    onOpenSearchDialog: () -> Unit
) {
    var inputText by remember { mutableStateOf("") }
    var showOfflineImport by remember { mutableStateOf(false) }
    var appendTargetSlotId by remember { mutableStateOf<String?>(null) }
    var timeJumpSlot by remember { mutableStateOf<WindowSlot?>(null) }
    var bookmarkSlot by remember { mutableStateOf<WindowSlot?>(null) }

    val fullscreenSlot = state.slots.find { it.slotId == state.fullscreenSlotId }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0B0E14))
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top Control Bar (collapsible)
            if (!state.prefs.topBarHidden && fullscreenSlot == null) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF141821))
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    // Row 1: Mode switcher, smart input, actions
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        CompactChipButton(
                            text = "切到侧边栏模式",
                            active = true,
                            activeColor = Color(0xFF0284C7),
                            onClick = { controller.setAppMode(AppMode.SIDEBAR) }
                        )

                        // Unified smart input box (always starts empty, no hardcoded streamers/videos)
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(32.dp)
                                .background(Color(0xFF1E2433), RoundedCornerShape(6.dp))
                                .border(1.dp, Color(0xFF334155), RoundedCornerShape(6.dp))
                                .padding(horizontal = 8.dp),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            if (inputText.isEmpty()) {
                                Text(
                                    text = "输入 B站房号/BV/合集 或 YouTube 链接/播单（支持空格/逗号批量混排）",
                                    color = Color(0xFF64748B),
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            BasicTextField(
                                value = inputText,
                                onValueChange = { inputText = it },
                                singleLine = true,
                                textStyle = TextStyle(color = Color.White, fontSize = 12.sp),
                                cursorBrush = SolidColor(Color(0xFF38BDF8)),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        CompactChipButton(
                            text = "+ 打开/追加",
                            active = true,
                            activeColor = Color(0xFF16A34A),
                            onClick = {
                                if (inputText.isNotBlank()) {
                                    controller.submitSmartInput(inputText, targetSidebar = false)
                                    inputText = ""
                                }
                            }
                        )
                        CompactChipButton(text = "🔍查房/搜YT", onClick = onOpenSearchDialog)
                        CompactChipButton(text = "导入合集", onClick = { showOfflineImport = true })
                        CompactChipButton(
                            text = if (state.biliLoggedIn || state.ytLoggedIn) "账号(已登)" else "账号管理",
                            active = state.biliLoggedIn || state.ytLoggedIn,
                            activeColor = Color(0xFF7C3AED),
                            onClick = onOpenAccountDialog
                        )
                        CompactChipButton(text = "隐藏顶栏 ▲", onClick = { controller.toggleTopBarHidden() })
                    }

                    // Row 2: Layout controls, eco mode, backup, clear
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        ColumnMode.entries.forEach { mode ->
                            CompactChipButton(
                                text = mode.label,
                                active = state.prefs.columnMode == mode,
                                onClick = { controller.setColumnMode(mode) }
                            )
                        }

                        Spacer(Modifier.width(4.dp))

                        CompactChipButton(
                            text = state.prefs.favClickMode.label,
                            inactiveColor = Color(0xFF1E293B),
                            onClick = {
                                val next = if (state.prefs.favClickMode == FavClickMode.APPEND) {
                                    FavClickMode.SINGLE
                                } else {
                                    FavClickMode.APPEND
                                }
                                controller.setFavClickMode(next)
                            }
                        )

                        if (state.slots.size >= 3 || state.prefs.ecoModeEnabled) {
                            CompactChipButton(
                                text = if (state.prefs.ecoModeEnabled) "多开省流:开" else "多开省流:关",
                                active = state.prefs.ecoModeEnabled,
                                activeColor = Color(0xFFD97706),
                                onClick = { controller.toggleEcoMode() }
                            )
                        }

                        CompactChipButton(text = "导出备份", onClick = onExportBackupClick)
                        CompactChipButton(text = "导入备份", onClick = onImportBackupClick)

                        if (state.slots.isNotEmpty()) {
                            CompactChipButton(
                                text = "清屏(${state.slots.size})",
                                inactiveColor = Color(0xFF7F1D1D),
                                onClick = { controller.clearAllGridSlots() }
                            )
                        }
                    }

                    // Row 3: Favorites bar with live progress & [YT] badge
                    if (state.favorites.isNotEmpty()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text("收藏:", color = Color(0xFF94A3B8), fontSize = 11.sp)
                            state.favorites.forEach { fav ->
                                val ytPrefix = if (fav.platform == Platform.YOUTUBE) "[YT] " else ""
                                val prog = fav.collectionKey?.let { state.progressMap[it] }
                                val isPlaying = state.slots.any {
                                    (fav.collectionKey != null && it.collection?.collectionKey == fav.collectionKey) ||
                                        (it.type == MediaType.LIVE && it.roomId == fav.id && it.platform == fav.platform)
                                }
                                val label = buildString {
                                    if (isPlaying) append("▶ ")
                                    append(ytPrefix)
                                    append(fav.name.take(16))
                                    if (prog != null && fav.type == MediaType.VIDEO) {
                                        val total = maxOf(prog.total, fav.totalCount ?: 1)
                                        append(" (${prog.index + 1}/$total ${formatSeconds(prog.sec)})")
                                    }
                                }
                                Row(
                                    modifier = Modifier
                                        .background(
                                            if (isPlaying) Color(0xFF1D4ED8) else Color(0xFF1E2433),
                                            RoundedCornerShape(6.dp)
                                        )
                                        .clickable { controller.openFavorite(fav) }
                                        .padding(horizontal = 7.dp, vertical = 3.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Text(label, color = Color.White, fontSize = 11.sp, maxLines = 1)
                                    Text(
                                        text = "×",
                                        color = Color(0xFF94A3B8),
                                        fontSize = 12.sp,
                                        modifier = Modifier.clickable { controller.removeFavorite(fav) }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Loading progress strip
            if (!state.loadingProgress.isNullOrBlank()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF0F766E))
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(state.loadingProgress, color = Color.White, fontSize = 11.sp)
                }
            }

            // Main Grid Viewport (fills 100% remaining height with zero bottom clipping)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                if (state.slots.isEmpty()) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "B站 + YouTube 多屏同看工作台",
                                color = Color(0xFFE2E8F0),
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "在顶部输入 B站房号/BV/合集 或 YouTube 视频/直播/播放列表，支持任意混排同屏出声",
                                color = Color(0xFF94A3B8),
                                fontSize = 13.sp
                            )
                        }
                    }
                } else if (fullscreenSlot != null) {
                    // In-place fullscreen zoom: re-parents the exact same WebView without reload
                    GridWindowCard(
                        slot = fullscreenSlot,
                        isFullscreen = true,
                        ecoMode = state.prefs.ecoModeEnabled,
                        seekStepSec = state.prefs.seekStepSec,
                        controller = controller,
                        onTimeJumpClick = { timeJumpSlot = fullscreenSlot },
                        onBookmarkClick = { bookmarkSlot = fullscreenSlot },
                        onAppendPageClick = { appendTargetSlotId = fullscreenSlot.slotId },
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    val colCount = when (state.prefs.columnMode) {
                        ColumnMode.AUTO -> when {
                            state.slots.size <= 1 -> 1
                            state.slots.size <= 4 -> 2
                            else -> 3
                        }
                        ColumnMode.ONE -> 1
                        ColumnMode.TWO -> 2
                        ColumnMode.THREE -> 3
                    }
                    val rows = state.slots.chunked(colCount)

                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(3.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        rows.forEach { rowSlots ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f),
                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                rowSlots.forEach { slot ->
                                    key(slot.slotId) {
                                        GridWindowCard(
                                            slot = slot,
                                            isFullscreen = false,
                                            ecoMode = state.prefs.ecoModeEnabled,
                                            seekStepSec = state.prefs.seekStepSec,
                                            controller = controller,
                                            onTimeJumpClick = { timeJumpSlot = slot },
                                            onBookmarkClick = { bookmarkSlot = slot },
                                            onAppendPageClick = { appendTargetSlotId = slot.slotId },
                                            modifier = Modifier
                                                .weight(1f)
                                                .fillMaxHeight()
                                        )
                                    }
                                }
                                // Keep grid cells evenly sized on partial last row
                                repeat(colCount - rowSlots.size) {
                                    Spacer(Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
            }
        }

        // Translucent top-right expand button when top bar is hidden
        if (state.prefs.topBarHidden && fullscreenSlot == null) {
            Surface(
                color = Color(0x991E293B),
                shape = RoundedCornerShape(6.dp),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(8.dp)
                    .clickable { controller.toggleTopBarHidden() }
            ) {
                Text(
                    text = "显示顶栏 ▼",
                    color = Color.White,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                )
            }
        }

        // Status Toast / Banner
        if (!state.statusBanner.isNullOrBlank()) {
            Surface(
                color = Color(0xE60F172A),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(12.dp)
            ) {
                Text(
                    text = state.statusBanner,
                    color = Color(0xFF38BDF8),
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                )
            }
        }

        // 4.5s Undo Delete Banner
        state.undoSnapshot?.let { snap ->
            UndoDeleteBanner(
                snapshot = snap,
                onUndo = { controller.undoDeleteEpisode() },
                modifier = Modifier.align(Alignment.BottomCenter)
            )
        }
    }

    if (showOfflineImport) {
        OfflineImportDialog(
            onImportText = { raw, title -> controller.importOfflineTextAsNewSlot(raw, title) },
            onPickFilesClick = { title -> onPickMultiImportFiles(title) },
            onDismiss = { showOfflineImport = false }
        )
    }

    appendTargetSlotId?.let { targetId ->
        OfflineImportDialog(
            title = "追加后续页 / 混合链接到当前合集",
            isAppendMode = true,
            onImportText = { raw, _ -> controller.appendOfflineTextToSlot(targetId, raw) },
            onPickFilesClick = {},
            onDismiss = { appendTargetSlotId = null }
        )
    }

    timeJumpSlot?.let { slot ->
        TimeJumpDialog(
            currentSec = slot.currentSec,
            onConfirm = { expr -> controller.jumpToExactTime(slot.slotId, expr) },
            onDismiss = { timeJumpSlot = null }
        )
    }

    bookmarkSlot?.let { slot ->
        BookmarkDialog(
            currentIndex = slot.currentIndex,
            currentSec = slot.currentSec,
            onConfirm = { expr -> controller.manualBookmarkOrReset(slot.slotId, expr) },
            onDismiss = { bookmarkSlot = null }
        )
    }
}

@Composable
private fun GridWindowCard(
    slot: WindowSlot,
    isFullscreen: Boolean,
    ecoMode: Boolean,
    seekStepSec: Int,
    controller: MultiScreenController,
    onTimeJumpClick: () -> Unit,
    onBookmarkClick: () -> Unit,
    onAppendPageClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val activePlatform = slot.currentItem?.platform ?: slot.platform
    val badgeText = when {
        activePlatform == Platform.YOUTUBE && slot.type == MediaType.LIVE -> "YT直播"
        activePlatform == Platform.YOUTUBE -> "YT"
        slot.type == MediaType.LIVE -> "B站直播"
        else -> "B站"
    }
    val badgeColor = if (activePlatform == Platform.YOUTUBE) Color(0xFFDC2626) else Color(0xFFFB7299)
    val displayTitle = slot.currentItem?.displayTitle(slot.currentIndex) ?: slot.title

    Column(
        modifier = modifier
            .background(Color.Black)
            .border(1.dp, if (isFullscreen) Color(0xFF38BDF8) else Color(0xFF1E293B))
    ) {
        // Window Header Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xFF141821))
                .padding(horizontal = 6.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Surface(color = badgeColor, shape = RoundedCornerShape(4.dp)) {
                Text(
                    text = badgeText,
                    color = Color.White,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                )
            }
            Text(
                text = displayTitle,
                color = Color.White,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            CompactChipButton(
                text = if (slot.isMuted) "🔇" else "🔊",
                active = slot.isMuted,
                activeColor = Color(0xFFB91C1C),
                onClick = { controller.toggleSlotMute(slot.slotId) }
            )
            CompactChipButton(
                text = if (isFullscreen) "还原多屏" else "放大调设置",
                active = isFullscreen,
                activeColor = Color(0xFF0284C7),
                onClick = { controller.toggleFullscreenSlot(slot.slotId) }
            )
            if (slot.type == MediaType.VIDEO || activePlatform == Platform.YOUTUBE) {
                CompactChipButton(
                    text = if (slot.useEmbedFallback) "完整页" else "轻量页",
                    onClick = { controller.toggleSlotEmbedMode(slot.slotId) }
                )
            }
            CompactChipButton(
                text = "★收藏",
                onClick = { controller.favoriteSlot(slot.slotId) }
            )
            CompactChipButton(
                text = "✕",
                inactiveColor = Color(0xFF7F1D1D),
                onClick = { controller.closeGridSlot(slot.slotId) }
            )
        }

        // WebView Container (re-parents existing WebView in-place on fullscreen toggle)
        val playUrl = slot.currentUrl()
        val config = WebViewSlotConfig(
            slotId = slot.slotId,
            platform = activePlatform,
            isGridPurePlayer = !slot.useEmbedFallback && slot.type == MediaType.VIDEO,
            isBilibiliVideo = activePlatform == Platform.BILIBILI && slot.type == MediaType.VIDEO,
            lockedMuted = slot.isMuted,
            ecoMode = ecoMode
        )

        AndroidView(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            factory = { ctx ->
                FrameLayout(ctx).also { container ->
                    val wv = controller.webViewPool.getOrCreate(
                        config = config,
                        url = playUrl,
                        reloadToken = slot.reloadToken
                    )
                    controller.webViewPool.attachToContainer(wv, container)
                }
            },
            update = { container ->
                val wv = controller.webViewPool.getOrCreate(
                    config = config,
                    url = playUrl,
                    reloadToken = slot.reloadToken
                )
                controller.webViewPool.attachToContainer(wv, container)
            }
        )

        // Video Playback Control Bar (shown for both Bilibili and YouTube videos/collections)
        if (slot.type == MediaType.VIDEO) {
            VideoControlBar(
                slot = slot,
                seekStepSec = seekStepSec,
                onSeekStepChange = { controller.setSeekStep(it) },
                onPrevEpisode = { controller.prevEpisode(slot.slotId) },
                onNextEpisode = { controller.nextEpisode(slot.slotId) },
                onSelectEpisode = { controller.selectEpisode(slot.slotId, it) },
                onDeleteEpisode = { controller.deleteCurrentEpisode(slot.slotId) },
                onCheckUpdate = { controller.checkCollectionUpdate(slot.slotId) },
                onAppendPageClick = onAppendPageClick,
                onSeekDelta = { controller.stepSeek(slot.slotId, it) },
                onTimeJumpClick = onTimeJumpClick,
                onTogglePlayPause = { controller.togglePlayPause(slot.slotId) },
                onBookmarkClick = onBookmarkClick,
                onToggleAutoPlay = { controller.toggleAutoPlayNext(slot.slotId) },
                onReplay = { controller.replayCurrent(slot.slotId) },
                onToggleLoop = { controller.toggleLoop(slot.slotId) },
                onToggleShuffle = { controller.toggleShuffle(slot.slotId) }
            )
        }
    }
}

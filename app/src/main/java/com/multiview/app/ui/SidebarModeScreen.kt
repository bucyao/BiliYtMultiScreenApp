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
import com.multiview.app.data.Platform
import com.multiview.app.player.WebViewSlotConfig

/**
 * Mode B: Main Video (full logged-in desktop Bilibili or YouTube) + Right Collapsible Multi-Live Sidebar.
 * - Right sidebar lives in an independent container; left page navigation/episode switching NEVER interrupts right live streams.
 * - Collapsed state displays a translucent vertical tab (`直播同屏` or `直播(N)`) while audio keeps playing in background.
 * - Includes one-click main video mute (`🔇静音视频` / `🔊已静音`), width 35/42/50/60%, 1/2 columns,
 *   auto-restore (`ACTIVE_ROOMS` vs `LAST_ROOMS` + `恢复上次`), `防遮挡` CSS reflow (zero horizontal scroll),
 *   and `收起栏/展开栏` remembered state.
 */
@Composable
fun SidebarModeScreen(
    controller: MultiScreenController,
    state: MultiScreenUiState,
    onOpenAccountDialog: () -> Unit
) {
    val sb = state.sidebarState
    var mainUrlInput by remember(sb.mainUrl) { mutableStateOf(sb.mainUrl) }
    var roomInput by remember { mutableStateOf("") }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0B0E14))
    ) {
        Row(modifier = Modifier.fillMaxSize()) {
            // Left Main Video Area
            val leftWeight = if (sb.isExpanded) {
                (100 - sb.widthPercent).coerceIn(35, 70) / 100f
            } else {
                1f
            }

            Column(
                modifier = Modifier
                    .weight(leftWeight)
                    .fillMaxHeight()
            ) {
                // Main Page Navigation Bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF141821))
                        .padding(horizontal = 8.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    CompactChipButton(
                        text = "切到多屏网格",
                        active = true,
                        activeColor = Color(0xFF0284C7),
                        onClick = { controller.setAppMode(AppMode.GRID) }
                    )
                    CompactChipButton(
                        text = "切到 B站",
                        active = sb.mainUrl.contains("bilibili.com", ignoreCase = true),
                        activeColor = Color(0xFFFB7299),
                        onClick = { controller.switchSidebarPlatform(Platform.BILIBILI) }
                    )
                    CompactChipButton(
                        text = "切到 YouTube",
                        active = sb.mainUrl.contains("youtube.com", ignoreCase = true),
                        activeColor = Color(0xFFE53935),
                        onClick = { controller.switchSidebarPlatform(Platform.YOUTUBE) }
                    )

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(30.dp)
                            .background(Color(0xFF1E2433), RoundedCornerShape(6.dp))
                            .border(1.dp, Color(0xFF334155), RoundedCornerShape(6.dp))
                            .padding(horizontal = 8.dp),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        BasicTextField(
                            value = mainUrlInput,
                            onValueChange = { mainUrlInput = it },
                            singleLine = true,
                            textStyle = TextStyle(color = Color.White, fontSize = 11.sp),
                            cursorBrush = SolidColor(Color(0xFF38BDF8)),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    CompactChipButton(
                        text = "前往",
                        active = true,
                        onClick = {
                            if (mainUrlInput.isNotBlank()) {
                                controller.navigateSidebarMain(mainUrlInput)
                            }
                        }
                    )
                    CompactChipButton(text = "账号", onClick = onOpenAccountDialog)
                }

                // Main Desktop Video WebView
                val mainPlatform = if (sb.mainUrl.contains("youtube.com", ignoreCase = true)) {
                    Platform.YOUTUBE
                } else {
                    Platform.BILIBILI
                }
                val mainConfig = WebViewSlotConfig(
                    slotId = MultiScreenController.SIDEBAR_MAIN_SLOT_ID,
                    platform = mainPlatform,
                    isGridPurePlayer = false,
                    isBilibiliVideo = mainPlatform == Platform.BILIBILI,
                    lockedMuted = sb.mainVideoMuted,
                    antiOcclusion = sb.antiOcclusion && sb.isExpanded
                )

                AndroidView(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    factory = { ctx ->
                        FrameLayout(ctx).also { container ->
                            val wv = controller.webViewPool.getOrCreate(
                                config = mainConfig,
                                url = sb.mainUrl,
                                onUrlChanged = { current -> mainUrlInput = current }
                            )
                            controller.webViewPool.attachToContainer(wv, container)
                        }
                    },
                    update = { container ->
                        val wv = controller.webViewPool.getOrCreate(
                            config = mainConfig,
                            url = sb.mainUrl,
                            onUrlChanged = { current -> mainUrlInput = current }
                        )
                        controller.webViewPool.attachToContainer(wv, container)
                    }
                )
            }

            // Right Collapsible Multi-Live Sidebar
            // Note: Even when collapsed, we keep width = 0.dp (1px offscreen or zero-weight hidden box)
            // so active live WebViews stay attached and audio keeps playing uninterrupted in background!
            val sidebarModifier = if (sb.isExpanded) {
                Modifier
                    .weight((sb.widthPercent.coerceIn(30, 65)) / 100f)
                    .fillMaxHeight()
            } else {
                Modifier
                    .width(0.dp)
                    .fillMaxHeight()
            }

            Column(
                modifier = sidebarModifier
                    .background(Color(0xFF10141D))
                    .border(1.dp, Color(0xFF1E293B))
            ) {
                // Sidebar Permanent Control Header
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF181E2B))
                        .padding(horizontal = 6.dp, vertical = 5.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        CompactChipButton(
                            text = if (sb.mainVideoMuted) "🔊已静音" else "🔇静音视频",
                            active = sb.mainVideoMuted,
                            activeColor = Color(0xFFDC2626),
                            onClick = { controller.toggleMainVideoMuted() }
                        )
                        CompactChipButton(
                            text = if (sb.headerCollapsed) "展开栏" else "收起栏",
                            onClick = { controller.toggleSidebarHeaderCollapsed() }
                        )
                        CompactChipButton(
                            text = "折叠 ▶",
                            inactiveColor = Color(0xFF334155),
                            onClick = { controller.toggleSidebarExpanded() }
                        )
                    }

                    if (!sb.headerCollapsed) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            listOf(35, 42, 50, 60).forEach { w ->
                                CompactChipButton(
                                    text = "$w%",
                                    active = sb.widthPercent == w,
                                    onClick = { controller.setSidebarWidth(w) }
                                )
                            }
                            listOf(1, 2).forEach { cols ->
                                CompactChipButton(
                                    text = "${cols}列",
                                    active = sb.columns == cols,
                                    onClick = { controller.setSidebarColumns(cols) }
                                )
                            }
                            CompactChipButton(
                                text = if (sb.autoRestore) "自恢复:开" else "自恢复:关",
                                active = sb.autoRestore,
                                activeColor = Color(0xFF15803D),
                                onClick = { controller.toggleSidebarAutoRestore() }
                            )
                            CompactChipButton(
                                text = if (sb.antiOcclusion) "防遮挡:开" else "防遮挡:关",
                                active = sb.antiOcclusion,
                                activeColor = Color(0xFF0F766E),
                                onClick = { controller.toggleSidebarAntiOcclusion() }
                            )
                        }

                        // Room input bar (starts empty, supports Bilibili & YouTube live rooms)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(28.dp)
                                    .background(Color(0xFF1E2433), RoundedCornerShape(5.dp))
                                    .border(1.dp, Color(0xFF334155), RoundedCornerShape(5.dp))
                                    .padding(horizontal = 6.dp),
                                contentAlignment = Alignment.CenterStart
                            ) {
                                if (roomInput.isEmpty()) {
                                    Text(
                                        text = "输入 B站房号 或 YT 直播链接",
                                        color = Color(0xFF64748B),
                                        fontSize = 11.sp,
                                        maxLines = 1
                                    )
                                }
                                BasicTextField(
                                    value = roomInput,
                                    onValueChange = { roomInput = it },
                                    singleLine = true,
                                    textStyle = TextStyle(color = Color.White, fontSize = 11.sp),
                                    cursorBrush = SolidColor(Color(0xFF38BDF8)),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                            CompactChipButton(
                                text = "+加直播",
                                active = true,
                                activeColor = Color(0xFF16A34A),
                                onClick = {
                                    if (roomInput.isNotBlank()) {
                                        controller.submitSmartInput(roomInput, targetSidebar = true)
                                        roomInput = ""
                                    }
                                }
                            )
                            if (sb.activeRooms.isEmpty() && sb.lastRooms.isNotEmpty()) {
                                CompactChipButton(
                                    text = "恢复上次",
                                    active = true,
                                    activeColor = Color(0xFFD97706),
                                    onClick = { controller.restoreLastSidebarRooms() }
                                )
                            } else if (sb.activeRooms.isNotEmpty()) {
                                CompactChipButton(
                                    text = "清屏",
                                    inactiveColor = Color(0xFF7F1D1D),
                                    onClick = { controller.clearSidebarRooms() }
                                )
                            }
                        }
                    }
                }

                // Live Streams Grid inside Sidebar
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                ) {
                    if (sb.activeRooms.isEmpty()) {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "在上方添加 B站 或 YouTube 直播间\n左侧切集时右侧直播不中断",
                                color = Color(0xFF94A3B8),
                                fontSize = 12.sp
                            )
                        }
                    } else {
                        val rows = sb.activeRooms.chunked(sb.columns.coerceIn(1, 2))
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(2.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            rows.forEach { rowRooms ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .weight(1f),
                                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    rowRooms.forEach { room ->
                                        key(room.slotId) {
                                            Column(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .fillMaxHeight()
                                                    .background(Color.Black)
                                                    .border(1.dp, Color(0xFF1E293B))
                                            ) {
                                                Row(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .background(Color(0xFF141821))
                                                        .padding(horizontal = 5.dp, vertical = 2.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                                ) {
                                                    Text(
                                                        text = if (room.platform == Platform.YOUTUBE) "[YT]" else "[B站]",
                                                        color = if (room.platform == Platform.YOUTUBE) Color(0xFFEF4444) else Color(0xFFFB7299),
                                                        fontSize = 10.sp,
                                                        fontWeight = FontWeight.Bold
                                                    )
                                                    Text(
                                                        text = room.title,
                                                        color = Color.White,
                                                        fontSize = 10.sp,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        modifier = Modifier.weight(1f)
                                                    )
                                                    CompactChipButton(
                                                        text = if (room.isMuted) "🔇" else "🔊",
                                                        active = room.isMuted,
                                                        activeColor = Color(0xFFB91C1C),
                                                        onClick = { controller.toggleSidebarRoomMute(room.slotId) }
                                                    )
                                                    CompactChipButton(
                                                        text = "✕",
                                                        inactiveColor = Color(0xFF7F1D1D),
                                                        onClick = { controller.removeSidebarRoom(room.slotId) }
                                                    )
                                                }

                                                val roomConfig = WebViewSlotConfig(
                                                    slotId = room.slotId,
                                                    platform = room.platform,
                                                    isGridPurePlayer = room.platform == Platform.YOUTUBE,
                                                    isBilibiliVideo = false,
                                                    lockedMuted = room.isMuted
                                                )
                                                val roomUrl = room.buildLiveUrl()

                                                AndroidView(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .weight(1f),
                                                    factory = { ctx ->
                                                        FrameLayout(ctx).also { container ->
                                                            val wv = controller.webViewPool.getOrCreate(
                                                                config = roomConfig,
                                                                url = roomUrl
                                                            )
                                                            controller.webViewPool.attachToContainer(wv, container)
                                                        }
                                                    },
                                                    update = { container ->
                                                        val wv = controller.webViewPool.getOrCreate(
                                                            config = roomConfig,
                                                            url = roomUrl
                                                        )
                                                        controller.webViewPool.attachToContainer(wv, container)
                                                    }
                                                )
                                            }
                                        }
                                    }
                                    repeat(sb.columns.coerceIn(1, 2) - rowRooms.size) {
                                        Spacer(Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Translucent vertical floating tab on right edge when collapsed
        if (!sb.isExpanded) {
            val badge = if (sb.activeRooms.isNotEmpty()) {
                "直\n播\n(${sb.activeRooms.size})"
            } else {
                "直\n播\n同\n屏"
            }
            Surface(
                color = Color(0xB31E293B),
                shape = RoundedCornerShape(topStart = 8.dp, bottomStart = 8.dp),
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .clickable { controller.toggleSidebarExpanded() }
            ) {
                Text(
                    text = badge,
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    lineHeight = 14.sp,
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 12.dp)
                )
            }
        }

        // Status banner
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
    }
}

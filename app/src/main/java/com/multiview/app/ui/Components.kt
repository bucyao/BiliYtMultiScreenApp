@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.multiview.app.ui

import android.annotation.SuppressLint
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.multiview.app.data.BiliApiRepository
import com.multiview.app.data.MediaType
import com.multiview.app.data.Platform
import com.multiview.app.data.SearchResultEntry
import com.multiview.app.data.UndoDeleteSnapshot
import com.multiview.app.data.WindowSlot
import com.multiview.app.data.formatSeconds
import java.net.URLEncoder

@Composable
fun CompactChipButton(
    text: String,
    active: Boolean = false,
    activeColor: Color = Color(0xFF2563EB),
    inactiveColor: Color = Color(0xFF262D3D),
    textColor: Color = Color.White,
    onClick: () -> Unit
) {
    Surface(
        color = if (active) activeColor else inactiveColor,
        shape = RoundedCornerShape(6.dp),
        modifier = Modifier.clickable(onClick = onClick)
    ) {
        Text(
            text = text,
            color = textColor,
            fontSize = 11.sp,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp)
        )
    }
}

/**
 * Full playback control bar shared by Bilibili and YouTube video windows:
 * - Episode selector (◀, dropdown, ▶, 删本集, 查更新, +追加页)
 * - Seek group (⏪, step 1/3/5/10/30s, ⏩, clickable time button, ⏸/▶, 📌记进度)
 * - Auto-play / Replay / Loop / Shuffle controls
 */
@Composable
fun VideoControlBar(
    slot: WindowSlot,
    seekStepSec: Int,
    onSeekStepChange: (Int) -> Unit,
    onPrevEpisode: () -> Unit,
    onNextEpisode: () -> Unit,
    onSelectEpisode: (Int) -> Unit,
    onDeleteEpisode: () -> Unit,
    onCheckUpdate: () -> Unit,
    onAppendPageClick: () -> Unit,
    onSeekDelta: (Int) -> Unit,
    onTimeJumpClick: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onBookmarkClick: () -> Unit,
    onToggleAutoPlay: () -> Unit,
    onReplay: () -> Unit,
    onToggleLoop: () -> Unit,
    onToggleShuffle: () -> Unit
) {
    val col = slot.collection
    val items = col?.items.orEmpty()
    val isCollection = items.size > 1
    var episodeMenuExpanded by remember { mutableStateOf(false) }
    var stepMenuExpanded by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xFF151923))
            .padding(horizontal = 6.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        // Row 1: Episode controls (for collections / playlists)
        if (isCollection) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                CompactChipButton(text = "◀", onClick = onPrevEpisode)

                Box {
                    val curItem = slot.currentItem
                    val curLabel = "${slot.currentIndex + 1}/${items.size} " +
                        (curItem?.displayTitle(slot.currentIndex)?.take(18) ?: "")
                    CompactChipButton(
                        text = "$curLabel ▾",
                        inactiveColor = Color(0xFF1E293B),
                        onClick = { episodeMenuExpanded = true }
                    )
                    DropdownMenu(
                        expanded = episodeMenuExpanded,
                        onDismissRequest = { episodeMenuExpanded = false },
                        modifier = Modifier
                            .background(Color(0xFF1C2230))
                            .width(340.dp)
                    ) {
                        items.forEachIndexed { idx, ep ->
                            val durStr = if (ep.duration > 0) " (${formatSeconds(ep.duration)})" else ""
                            val prefix = if (ep.platform == Platform.YOUTUBE) "[YT] " else ""
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = "${idx + 1}/${items.size} $prefix${ep.displayTitle(idx)}$durStr",
                                        color = if (idx == slot.currentIndex) Color(0xFF38BDF8) else Color.White,
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                onClick = {
                                    episodeMenuExpanded = false
                                    onSelectEpisode(idx)
                                }
                            )
                        }
                    }
                }

                CompactChipButton(text = "▶", onClick = onNextEpisode)
                CompactChipButton(
                    text = "删本集",
                    inactiveColor = Color(0xFF7F1D1D),
                    onClick = onDeleteEpisode
                )
                CompactChipButton(
                    text = "查更新",
                    inactiveColor = Color(0xFF0F766E),
                    onClick = onCheckUpdate
                )
                CompactChipButton(
                    text = "+追加页",
                    inactiveColor = Color(0xFF334155),
                    onClick = onAppendPageClick
                )
            }
        }

        // Row 2: Seek group + continuity controls
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            CompactChipButton(text = "⏪", onClick = { onSeekDelta(-seekStepSec) })

            Box {
                CompactChipButton(
                    text = "${seekStepSec}秒▾",
                    inactiveColor = Color(0xFF1E293B),
                    onClick = { stepMenuExpanded = true }
                )
                DropdownMenu(
                    expanded = stepMenuExpanded,
                    onDismissRequest = { stepMenuExpanded = false },
                    modifier = Modifier.background(Color(0xFF1C2230))
                ) {
                    listOf(1, 3, 5, 10, 30).forEach { sec ->
                        DropdownMenuItem(
                            text = { Text("${sec}秒", color = Color.White, fontSize = 12.sp) },
                            onClick = {
                                stepMenuExpanded = false
                                onSeekStepChange(sec)
                            }
                        )
                    }
                }
            }

            CompactChipButton(text = "⏩", onClick = { onSeekDelta(seekStepSec) })

            val dur = slot.durationSec.takeIf { it > 0 } ?: slot.currentItem?.duration ?: 0
            val timeText = if (dur > 0) {
                "${formatSeconds(slot.currentSec)} / ${formatSeconds(dur)}"
            } else {
                formatSeconds(slot.currentSec)
            }
            CompactChipButton(
                text = timeText,
                inactiveColor = Color(0xFF0F172A),
                onClick = onTimeJumpClick
            )

            CompactChipButton(
                text = if (slot.isPaused) "▶" else "⏸",
                onClick = onTogglePlayPause
            )
            CompactChipButton(
                text = "📌记进度",
                inactiveColor = Color(0xFF4C1D95),
                onClick = onBookmarkClick
            )

            if (isCollection) {
                CompactChipButton(
                    text = if (slot.autoPlayNext) "连播:开" else "连播:关",
                    active = slot.autoPlayNext,
                    activeColor = Color(0xFF15803D),
                    onClick = onToggleAutoPlay
                )
                CompactChipButton(text = "↻", onClick = onReplay)
                CompactChipButton(
                    text = if (slot.loopEnabled) "循环:开" else "循环:关",
                    active = slot.loopEnabled,
                    activeColor = Color(0xFF0369A1),
                    onClick = onToggleLoop
                )
                CompactChipButton(
                    text = if (slot.shuffleEnabled) "随机:开" else "随机:关",
                    active = slot.shuffleEnabled,
                    activeColor = Color(0xFF9333EA),
                    onClick = onToggleShuffle
                )
            }
        }
    }
}

@Composable
fun TimeJumpDialog(
    currentSec: Int,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var expr by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF1C2230),
        title = { Text("精确跳秒", color = Color.White, fontSize = 15.sp) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "当前位置：${formatSeconds(currentSec)}。支持 90、1:30、+15、-10",
                    color = Color(0xFFCBD5E1),
                    fontSize = 12.sp
                )
                OutlinedTextField(
                    value = expr,
                    onValueChange = { expr = it },
                    placeholder = { Text("例如 1:30 或 +15", fontSize = 12.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(onClick = {
                onConfirm(expr)
                onDismiss()
            }) { Text("跳转") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

@Composable
fun BookmarkDialog(
    currentIndex: Int,
    currentSec: Int,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var expr by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF1C2230),
        title = { Text("📌 记进度 / 校准 / 重置", color = Color.White, fontSize = 15.sp) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "当前：第 ${currentIndex + 1} 集 ${formatSeconds(currentSec)}\n留空直接保存；输入 分:秒 校准并保存；输入 r / reset / 重置 清除记忆点回到第 1 集 00:00。",
                    color = Color(0xFFCBD5E1),
                    fontSize = 12.sp
                )
                OutlinedTextField(
                    value = expr,
                    onValueChange = { expr = it },
                    placeholder = { Text("留空 / 03:20 / reset", fontSize = 12.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(onClick = {
                onConfirm(expr)
                onDismiss()
            }) { Text("确定") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

@Composable
fun OfflineImportDialog(
    title: String = "导入合集（离线 JSON / 混合链接 / 多文件）",
    isAppendMode: Boolean = false,
    onImportText: (rawText: String, titleHint: String) -> Unit,
    onPickFilesClick: (titleHint: String) -> Unit,
    onDismiss: () -> Unit
) {
    var titleInput by remember { mutableStateOf("") }
    var bodyInput by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF1C2230),
        title = { Text(title, color = Color.White, fontSize = 15.sp) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!isAppendMode) {
                    OutlinedTextField(
                        value = titleInput,
                        onValueChange = { titleInput = it },
                        placeholder = { Text("合集名称（可选）", fontSize = 12.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                OutlinedTextField(
                    value = bodyInput,
                    onValueChange = { bodyInput = it },
                    placeholder = {
                        Text(
                            "粘贴 B站接口 JSON（支持截断容错）或多条 B站 + YouTube 混合链接",
                            fontSize = 12.sp
                        )
                    },
                    minLines = 5,
                    maxLines = 8,
                    modifier = Modifier.fillMaxWidth()
                )
                if (!isAppendMode) {
                    OutlinedButton(
                        onClick = {
                            onPickFilesClick(titleInput)
                            onDismiss()
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("多选本地 .json / .txt 文件排序合并", fontSize = 12.sp)
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                onImportText(bodyInput, titleInput)
                onDismiss()
            }) { Text(if (isAppendMode) "追加合并" else "解析并打开") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun SearchModalDialog(
    results: List<SearchResultEntry>,
    isSearching: Boolean,
    onSearchBili: (String) -> Unit,
    onOpenEntry: (SearchResultEntry, Boolean) -> Unit,
    onOpenYouTubeUrl: (String, Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    var tab by remember { mutableStateOf(Platform.BILIBILI) }
    var query by remember { mutableStateOf("") }
    var ytSearchUrl by remember { mutableStateOf("") }
    var detectedYtUrl by remember { mutableStateOf("") }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.86f)
                .fillMaxHeight(0.84f),
            color = Color(0xFF141821),
            shape = RoundedCornerShape(10.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CompactChipButton(
                            text = "B站查房直搜",
                            active = tab == Platform.BILIBILI,
                            activeColor = Color(0xFFFB7299),
                            onClick = { tab = Platform.BILIBILI }
                        )
                        CompactChipButton(
                            text = "YouTube 站内搜索",
                            active = tab == Platform.YOUTUBE,
                            activeColor = Color(0xFFE53935),
                            onClick = { tab = Platform.YOUTUBE }
                        )
                    }
                    TextButton(onClick = onDismiss) { Text("关闭") }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = {
                            Text(
                                if (tab == Platform.BILIBILI) "输入主播名或直播关键词" else "输入 YouTube 搜索关键词",
                                fontSize = 12.sp
                            )
                        },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = {
                            if (tab == Platform.BILIBILI) {
                                onSearchBili(query)
                            } else if (query.isNotBlank()) {
                                val enc = URLEncoder.encode(query.trim(), "UTF-8")
                                ytSearchUrl = "https://www.youtube.com/results?search_query=$enc"
                            }
                        }
                    ) { Text("搜索") }
                }

                if (tab == Platform.BILIBILI) {
                    if (isSearching) {
                        Text("正在搜索 B站直播间...", color = Color(0xFF94A3B8), fontSize = 13.sp)
                    }
                    LazyColumn(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(results) { item ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(Color(0xFF1E2433), RoundedCornerShape(6.dp))
                                    .padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(item.title, color = Color.White, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(item.subtitle, color = Color(0xFF94A3B8), fontSize = 11.sp, maxLines = 1)
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    CompactChipButton(
                                        text = "追加到多屏",
                                        active = true,
                                        onClick = { onOpenEntry(item, false) }
                                    )
                                    CompactChipButton(
                                        text = "加入收藏",
                                        inactiveColor = Color(0xFF334155),
                                        onClick = { onOpenEntry(item, true) }
                                    )
                                }
                            }
                        }
                    }
                } else {
                    if (detectedYtUrl.isNotBlank()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(Color(0xFF1E293B), RoundedCornerShape(6.dp))
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "已选中：$detectedYtUrl",
                                color = Color(0xFF38BDF8),
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(Modifier.width(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                CompactChipButton(
                                    text = "追加到多屏",
                                    active = true,
                                    onClick = {
                                        onOpenYouTubeUrl(detectedYtUrl, false)
                                        onDismiss()
                                    }
                                )
                                CompactChipButton(
                                    text = "加入收藏",
                                    inactiveColor = Color(0xFF334155),
                                    onClick = { onOpenYouTubeUrl(detectedYtUrl, true) }
                                )
                            }
                        }
                    }

                    if (ytSearchUrl.isNotBlank()) {
                        AndroidView(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                            factory = { ctx ->
                                WebView(ctx).apply {
                                    settings.javaScriptEnabled = true
                                    settings.domStorageEnabled = true
                                    settings.userAgentString = BiliApiRepository.DESKTOP_UA
                                    webViewClient = object : WebViewClient() {
                                        override fun doUpdateVisitedHistory(
                                            view: WebView?,
                                            url: String?,
                                            isReload: Boolean
                                        ) {
                                            super.doUpdateVisitedHistory(view, url, isReload)
                                            if (!url.isNullOrBlank() &&
                                                (url.contains("/watch?v=") || url.contains("/live/") || url.contains("/playlist?list="))
                                            ) {
                                                detectedYtUrl = url
                                            }
                                        }
                                    }
                                    loadUrl(ytSearchUrl)
                                }
                            },
                            update = { wv ->
                                if (wv.url != ytSearchUrl && ytSearchUrl.contains("search_query=")) {
                                    wv.loadUrl(ytSearchUrl)
                                }
                            }
                        )
                    } else {
                        Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            Text("输入关键词点击搜索，点开视频后可一键「追加到多屏」或「加入收藏」", color = Color(0xFF94A3B8), fontSize = 12.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun UndoDeleteBanner(
    snapshot: UndoDeleteSnapshot,
    onUndo: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        color = Color(0xEE1E293B),
        shape = RoundedCornerShape(8.dp),
        modifier = modifier.padding(12.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "已删除：${snapshot.deletedItem.displayTitle(snapshot.deletedIndex)}（4.5秒内可撤销）",
                color = Color.White,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Button(
                onClick = onUndo,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEF4444)),
                modifier = Modifier.height(28.dp)
            ) {
                Text("撤销", fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

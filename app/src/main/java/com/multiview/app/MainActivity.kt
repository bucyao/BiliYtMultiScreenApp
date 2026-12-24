package com.multiview.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.multiview.app.data.AppMode
import com.multiview.app.data.FavoriteItem
import com.multiview.app.data.MediaType
import com.multiview.app.data.Platform
import com.multiview.app.data.YouTubeRepository
import com.multiview.app.ui.AccountDialog
import com.multiview.app.ui.GridWorkspaceScreen
import com.multiview.app.ui.SearchModalDialog
import com.multiview.app.ui.SidebarModeScreen

class MainActivity : ComponentActivity() {

    private lateinit var controller: MultiScreenController
    private var pendingMultiImportTitle: String = ""

    private val exportBackupLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
            if (uri != null) {
                controller.exportBackup(uri)
            }
        }

    private val importBackupLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                controller.importBackup(uri)
            }
        }

    private val importMultiFilesLauncher =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNotEmpty()) {
                controller.importMultipleFiles(uris, pendingMultiImportTitle)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        controller = MultiScreenController(applicationContext)

        val darkScheme = darkColorScheme(
            primary = Color(0xFF38BDF8),
            secondary = Color(0xFFFB7299),
            background = Color(0xFF0B0E14),
            surface = Color(0xFF141821),
            onPrimary = Color.Black,
            onBackground = Color.White,
            onSurface = Color.White
        )

        setContent {
            MaterialTheme(colorScheme = darkScheme) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    val state by controller.uiState.collectAsState()
                    var showAccountDialog by remember { mutableStateOf(false) }
                    var showSearchDialog by remember { mutableStateOf(false) }

                    when (state.prefs.mode) {
                        AppMode.GRID -> {
                            GridWorkspaceScreen(
                                controller = controller,
                                state = state,
                                onExportBackupClick = {
                                    exportBackupLauncher.launch("bili-yt-multi-backup-v3.json")
                                },
                                onImportBackupClick = {
                                    importBackupLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                                },
                                onPickMultiImportFiles = { titleHint ->
                                    pendingMultiImportTitle = titleHint
                                    importMultiFilesLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                                },
                                onOpenAccountDialog = { showAccountDialog = true },
                                onOpenSearchDialog = { showSearchDialog = true }
                            )
                        }

                        AppMode.SIDEBAR -> {
                            SidebarModeScreen(
                                controller = controller,
                                state = state,
                                onOpenAccountDialog = { showAccountDialog = true }
                            )
                        }
                    }

                    if (showAccountDialog) {
                        AccountDialog(
                            biliLoggedIn = state.biliLoggedIn,
                            ytLoggedIn = state.ytLoggedIn,
                            onLoginStateUpdated = { controller.refreshLoginStatus() },
                            onDismiss = { showAccountDialog = false }
                        )
                    }

                    if (showSearchDialog) {
                        SearchModalDialog(
                            results = state.searchResults,
                            isSearching = state.isSearching,
                            onSearchBili = { kw -> controller.searchBiliRooms(kw) },
                            onOpenEntry = { entry, favOnly ->
                                controller.openSearchResult(entry, addToFavOnly = favOnly)
                            },
                            onOpenYouTubeUrl = { url, favOnly ->
                                if (favOnly) {
                                    val parsed = YouTubeRepository.parseYouTubeUrl(url)
                                    val vid = parsed?.videoId ?: parsed?.playlistId
                                    if (!vid.isNullOrBlank()) {
                                        controller.upsertFavorite(
                                            FavoriteItem(
                                                type = if (parsed?.isLiveHint == true) MediaType.LIVE else MediaType.VIDEO,
                                                platform = Platform.YOUTUBE,
                                                name = "YouTube $vid",
                                                id = vid,
                                                collectionKey = parsed?.playlistId?.let { "yt_playlist:$it" }
                                            )
                                        )
                                        controller.showStatus("已加入收藏：YouTube $vid")
                                    }
                                } else {
                                    controller.submitSmartInput(url, targetSidebar = false)
                                }
                            },
                            onDismiss = { showSearchDialog = false }
                        )
                    }
                }
            }
        }
    }

    override fun onPause() {
        super.onPause()
        controller.flushAllProgress()
    }

    override fun onStop() {
        super.onStop()
        controller.flushAllProgress()
    }

    override fun onDestroy() {
        controller.onDestroy()
        super.onDestroy()
    }
}

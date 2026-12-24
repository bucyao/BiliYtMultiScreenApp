package com.multiview.app.data

import android.content.Context
import android.net.Uri
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.time.Instant
import java.time.format.DateTimeFormatter

class LocalStore(private val context: Context) {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
        isLenient = true
    }

    private val favsFile: File get() = File(context.filesDir, "favorites_v3.json")
    private val progressFile: File get() = File(context.filesDir, "progress_map_v3.json")
    private val sidebarFile: File get() = File(context.filesDir, "sidebar_state_v3.json")
    private val prefsFile: File get() = File(context.filesDir, "app_prefs_v3.json")

    @Synchronized
    fun loadFavorites(): List<FavoriteItem> {
        if (!favsFile.exists()) return emptyList()
        return runCatching {
            json.decodeFromString<List<FavoriteItem>>(favsFile.readText())
        }.getOrDefault(emptyList())
    }

    @Synchronized
    fun saveFavorites(favs: List<FavoriteItem>) {
        runCatching {
            favsFile.writeText(json.encodeToString(favs))
        }
    }

    @Synchronized
    fun loadProgressMap(): Map<String, ProgressRecord> {
        if (!progressFile.exists()) return emptyMap()
        return runCatching {
            json.decodeFromString<Map<String, ProgressRecord>>(progressFile.readText())
        }.getOrDefault(emptyMap())
    }

    @Synchronized
    fun saveProgressMap(map: Map<String, ProgressRecord>) {
        runCatching {
            progressFile.writeText(json.encodeToString(map))
        }
    }

    @Synchronized
    fun loadSidebarState(): SidebarState {
        if (!sidebarFile.exists()) return SidebarState()
        return runCatching {
            json.decodeFromString<SidebarState>(sidebarFile.readText())
        }.getOrDefault(SidebarState())
    }

    @Synchronized
    fun saveSidebarState(state: SidebarState) {
        runCatching {
            sidebarFile.writeText(json.encodeToString(state))
        }
    }

    @Synchronized
    fun loadPrefs(): AppPreferences {
        if (!prefsFile.exists()) return AppPreferences()
        return runCatching {
            json.decodeFromString<AppPreferences>(prefsFile.readText())
        }.getOrDefault(AppPreferences())
    }

    @Synchronized
    fun savePrefs(prefs: AppPreferences) {
        runCatching {
            prefsFile.writeText(json.encodeToString(prefs))
        }
    }

    fun buildBackupJson(
        favs: List<FavoriteItem>,
        progressMap: Map<String, ProgressRecord>
    ): String {
        val payload = BackupPayload(
            format = "bili-multi-live-backup",
            version = 3,
            exportedAt = DateTimeFormatter.ISO_INSTANT.format(Instant.now()),
            favs = favs,
            progressMap = progressMap
        )
        return json.encodeToString(payload)
    }

    /**
     * Losslessly parses both v3 (with YouTube platform) and legacy web v2 backups
     * (where `platform` is omitted and defaults to Platform.BILIBILI).
     */
    fun parseBackupJson(rawText: String): Result<BackupPayload> {
        return runCatching {
            val payload = json.decodeFromString<BackupPayload>(rawText.trim())
            if (payload.format != "bili-multi-live-backup") {
                throw IllegalArgumentException("备份格式不匹配：${payload.format}")
            }
            if (payload.version !in 1..3) {
                throw IllegalArgumentException("不支持的备份版本：v${payload.version}")
            }
            payload
        }
    }

    fun exportBackupToUri(
        uri: Uri,
        favs: List<FavoriteItem>,
        progressMap: Map<String, ProgressRecord>
    ): Result<Unit> {
        return runCatching {
            val content = buildBackupJson(favs, progressMap)
            context.contentResolver.openOutputStream(uri)?.use { out ->
                out.write(content.toByteArray(Charsets.UTF_8))
                out.flush()
            } ?: throw IllegalStateException("无法打开写入流")
        }
    }

    fun importBackupFromUri(uri: Uri): Result<BackupPayload> {
        return runCatching {
            val text = context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)
                ?.use { it.readText() }
                ?: throw IllegalStateException("无法读取所选文件")
            parseBackupJson(text).getOrThrow()
        }
    }

    fun readTextFromUri(uri: Uri): String? {
        return runCatching {
            context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)
                ?.use { it.readText() }
        }.getOrNull()
    }
}

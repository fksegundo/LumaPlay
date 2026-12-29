package com.lumaplay.app.data

import android.app.DownloadManager
import android.content.Context
import android.database.Cursor
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Environment
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class DownloadedMedia(
    val key: String,          // "vod_<id>" or "ep_<epId>"
    val type: String,         // "vod" | "series"
    val itemId: String,
    val title: String,
    val subtitle: String = "",
    val poster: String = "",
    val ext: String = "mp4",
    val season: String = "1",
    val epNum: Int = 1,
    val absNum: Int = 0,
    val epId: String = "",
    val epTitle: String = "",
    val filePath: String = "",
    val downloadId: Long = -1L,
    val addedAt: Long = System.currentTimeMillis()
)

data class DownloadProgress(
    val state: String,        // "pending" | "running" | "completed" | "failed"
    val progressPct: Int,
    val downloadedBytes: Long,
    val totalBytes: Long
)

class OfflineDownloadManager(private val context: Context, private val enabled: Boolean = true) {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val metaFile = File(context.filesDir, "lumaplay_downloads.json")
    private val dm: DownloadManager? =
        context.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager

    @Synchronized
    fun getAll(): List<DownloadedMedia> {
        if (!enabled) return emptyList()
        if (!metaFile.exists()) return emptyList()
        return runCatching {
            json.decodeFromString<List<DownloadedMedia>>(metaFile.readText())
        }.getOrDefault(emptyList())
    }

    @Synchronized
    private fun saveAll(list: List<DownloadedMedia>) {
        runCatching { metaFile.writeText(json.encodeToString(list)) }
    }

    fun findByKey(key: String): DownloadedMedia? = getAll().find { it.key == key }

    fun getLocalFileUriIfReady(key: String): String? {
        val item = findByKey(key) ?: return null
        val status = getProgress(item)
        if (status.state != "completed") return null
        val file = File(item.filePath)
        return if (file.exists() && file.length() > 0L) Uri.fromFile(file).toString() else null
    }

    fun startDownload(
        key: String,
        type: String,
        url: String,
        itemId: String,
        title: String,
        subtitle: String = "",
        poster: String = "",
        ext: String = "mp4",
        season: String = "1",
        epNum: Int = 1,
        absNum: Int = 0,
        epId: String = "",
        epTitle: String = ""
    ): DownloadedMedia? {
        if (!enabled) return null
        val manager = dm ?: return null
        // Remove previous broken attempt with same key if any
        removeDownload(key)

        val cleanExt = ext.trim().removePrefix(".").ifBlank { "mp4" }
        val safeKey = key.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        val subPath = "lumaplay_downloads/$safeKey.$cleanExt"
        val baseDir = context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: return null
        val targetFile = File(baseDir, subPath)
        targetFile.parentFile?.mkdirs()
        if (targetFile.exists()) targetFile.delete()

        val displayTitle = if (subtitle.isNotBlank()) "$title — $subtitle" else title
        val request = DownloadManager.Request(Uri.parse(url))
            .setTitle(displayTitle)
            .setDescription("LumaPlay • Salvando para assistir offline")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalFilesDir(context, Environment.DIRECTORY_MOVIES, subPath)
            .setAllowedOverMetered(true)
            .setAllowedOverRoaming(true)

        val downloadId = runCatching { manager.enqueue(request) }.getOrNull() ?: return null

        val entry = DownloadedMedia(
            key = key,
            type = type,
            itemId = itemId,
            title = title,
            subtitle = subtitle,
            poster = poster,
            ext = cleanExt,
            season = season,
            epNum = epNum,
            absNum = absNum,
            epId = epId,
            epTitle = epTitle,
            filePath = targetFile.absolutePath,
            downloadId = downloadId,
            addedAt = System.currentTimeMillis()
        )
        val updated = listOf(entry) + getAll().filterNot { it.key == key }
        saveAll(updated)
        return entry
    }

    fun removeDownload(key: String) {
        val list = getAll()
        val target = list.find { it.key == key } ?: return
        if (target.downloadId > 0L) {
            runCatching { dm?.remove(target.downloadId) }
        }
        runCatching {
            val f = File(target.filePath)
            if (f.exists()) f.delete()
        }
        saveAll(list.filterNot { it.key == key })
    }

    fun getProgress(item: DownloadedMedia): DownloadProgress {
        val file = File(item.filePath)
        val manager = dm
        if (manager != null && item.downloadId > 0L) {
            val query = DownloadManager.Query().setFilterById(item.downloadId)
            var cursor: Cursor? = null
            try {
                cursor = manager.query(query)
                if (cursor != null && cursor.moveToFirst()) {
                    val statusIdx = cursor.getColumnIndex(DownloadManager.COLUMN_STATUS)
                    val dlIdx = cursor.getColumnIndex(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
                    val totalIdx = cursor.getColumnIndex(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
                    val status = if (statusIdx >= 0) cursor.getInt(statusIdx) else -1
                    val dlBytes = if (dlIdx >= 0) cursor.getLong(dlIdx).coerceAtLeast(0L) else 0L
                    val totalBytes = if (totalIdx >= 0) cursor.getLong(totalIdx).coerceAtLeast(0L) else 0L
                    val pct = if (totalBytes > 0L) ((dlBytes * 100L) / totalBytes).toInt().coerceIn(0, 100) else 0
                    return when (status) {
                        DownloadManager.STATUS_SUCCESSFUL -> DownloadProgress(
                            "completed", 100,
                            if (file.exists()) file.length() else dlBytes,
                            if (file.exists()) file.length() else totalBytes
                        )
                        DownloadManager.STATUS_RUNNING -> DownloadProgress("running", pct, dlBytes, totalBytes)
                        DownloadManager.STATUS_PENDING, DownloadManager.STATUS_PAUSED -> DownloadProgress("pending", pct, dlBytes, totalBytes)
                        else -> DownloadProgress("failed", pct, dlBytes, totalBytes)
                    }
                }
            } catch (_: Throwable) {
            } finally {
                cursor?.close()
            }
        }
        // Fallback if DownloadManager entry was pruned after completion
        return if (file.exists() && file.length() > 0L) {
            DownloadProgress("completed", 100, file.length(), file.length())
        } else {
            DownloadProgress("failed", 0, 0L, 0L)
        }
    }

    companion object {
        fun isOnline(context: Context): Boolean {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
            val net = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }

        fun formatBytes(bytes: Long): String {
            if (bytes <= 0L) return "0 MB"
            val mb = bytes / (1024.0 * 1024.0)
            return if (mb >= 1024.0) String.format("%.2f GB", mb / 1024.0)
            else String.format("%.0f MB", mb.coerceAtLeast(1.0))
        }
    }
}

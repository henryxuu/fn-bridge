package com.yingqiao.bridge.data.download

import android.content.Context
import android.os.Environment
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes

internal enum class OfflineFileIssue(val message: String) {
    MISSING("本地文件缺失，请重新缓存"),
    INCOMPLETE("本地文件不完整，请在「我的下载」中删除后重新缓存"),
}

internal const val OFFLINE_UNAVAILABLE = "该视频暂时无法播放"

/** Lifecycle of one downloaded title. */
enum class DownloadStatus { QUEUED, DOWNLOADING, PAUSED, DONE, FAILED }

/**
 * One offline copy of a media file.
 *
 * A title can have several [DownloadEntry] instances only if the user picks different
 * source versions. Scope IDs to server, user, media and stable source.
 */
data class DownloadEntry(
    val id: String,
    val mediaGuid: String,
    val sourceIndex: Int,
    val title: String,
    val fileName: String,
    val bytesTotal: Long,
    val bytesDone: Long,
    val status: DownloadStatus,
    val updatedAt: Long,
    val sourceId: String = "",
    val metadata: String = "",
    val validator: String = "",
    val message: String = "",
    val positionSec: Int = 0,
    val storageVersion: Int = 2,
    val resumePending: Boolean = false,
    val positionUpdated: Long = 0,
    val episode: CachedEpisode? = null,
    val sidecarIds: List<String> = emptyList(),
    // Draft only. Blocked selections must never become persisted queue entries.
    val downloadBlocked: Boolean = false,
) {
    fun belongsTo(server: String, account: String): Boolean =
        storageVersion == 2 && sourceId.isNotBlank() && server.isNotBlank() && account.isNotBlank() &&
            id == idOf(server, account, mediaGuid, sourceId)

    val fraction: Float
        get() = if (bytesTotal <= 0L) 0f else (bytesDone.toFloat() / bytesTotal).coerceIn(0f, 1f)

    companion object {
        fun idOf(server: String, account: String, mediaGuid: String, sourceId: String): String =
            listOf(server.trimEnd('/'), account, mediaGuid, sourceId).joinToString("") { "${it.length}:$it" }
                .let(::digest)

        internal fun digest(value: String): String = java.security.MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
}

/**
 * Offline storage under the app's external files dir.
 *
 * Why app-specific external storage rather than a shared folder:
 *  - no runtime permission and no SAF flow;
 *  - large capacity (a 70 GB remux is fine);
 *  - cleaned up with the app, which matches "offline cache" semantics.
 * Keeping files after uninstall would require MediaStore/SAF, which is a v2 decision.
 */
class DownloadStore(private val root: File) {

    constructor(context: Context) : this(
        File(
            context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: context.filesDir,
            "downloads",
        ),
    )

    init {
        root.mkdirs()
    }

    /** Where payloads live. Exposed for diagnostics and for the download UI. */
    val rootDir: File get() = root

    private val indexFile = File(root, "index.json")
    internal val sidecars = OfflineSubtitles(root)

    // Keep pre-upgrade paths read-only. Do not move or guess ownership of legacy files.
    fun fileFor(entry: DownloadEntry): File = if (entry.storageVersion == 1) {
        File(root, safeName(entry.fileName))
    } else File(root, "media-" + DownloadEntry.digest(entry.id))

    fun partFor(entry: DownloadEntry): File = File(root, fileFor(entry).name + ".part")

    @Synchronized
    fun list(): List<DownloadEntry> {
        if (!indexFile.exists()) return emptyList()
        return runCatching {
            val array = JSONArray(indexFile.readText())
            buildList {
                for (i in 0 until array.length()) {
                    array.optJSONObject(i)?.let { add(it.toEntry()) }
                }
            }
        }.getOrDefault(emptyList())
    }

    fun find(id: String): DownloadEntry? = list().firstOrNull { it.id == id }

    @Synchronized
    fun savePosition(id: String, seconds: Int) {
        val old = find(id) ?: return
        if (old.status == DownloadStatus.DONE && old.storageVersion == 2)
            upsert(old.copy(positionSec = seconds.coerceAtLeast(0), positionUpdated = System.currentTimeMillis()))
    }

    @Synchronized
    fun recover(): List<DownloadEntry> {
        val old = list()
        val entries = old.map { entry ->
            if (entry.storageVersion != 2 || entry.sourceId.isBlank()) return@map entry
            when {
                complete(entry) -> entry.copy(status = DownloadStatus.DONE, bytesDone = entry.bytesTotal, message = "", resumePending = false)
                entry.status == DownloadStatus.DONE -> entry.copy(status = DownloadStatus.FAILED,
                    bytesDone = resumeOffset(entry), message = playbackFileIssue(entry)?.message ?: OFFLINE_UNAVAILABLE)
                else -> entry.copy(bytesDone = resumeOffset(entry),
                    resumePending = entry.resumePending || entry.status == DownloadStatus.DOWNLOADING || entry.status == DownloadStatus.QUEUED,
                    status = if (entry.status == DownloadStatus.FAILED) entry.status else DownloadStatus.PAUSED)
            }
        }
        if (entries != old) write(entries)
        return entries
    }

    fun complete(entry: DownloadEntry): Boolean = entry.bytesTotal > 0 && fileFor(entry).let { it.isFile && it.length() == entry.bytesTotal }

    /** A failed stat or an unreadable volume is not evidence of a damaged download. */
    internal fun playbackFileIssue(entry: DownloadEntry): OfflineFileIssue? {
        if (entry.status != DownloadStatus.DONE || entry.storageVersion != 2 || entry.bytesTotal <= 0) return null
        return try {
            val info = Files.readAttributes(fileFor(entry).toPath(), BasicFileAttributes::class.java)
            if (info.isRegularFile && info.size() != entry.bytesTotal) OfflineFileIssue.INCOMPLETE else null
        } catch (_: NoSuchFileException) {
            if (root.isDirectory) OfflineFileIssue.MISSING else null
        } catch (_: java.io.IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    @Synchronized
    internal fun addBatch(entries: List<DownloadEntry>) {
        val existing = list()
        val ids = existing.mapTo(mutableSetOf()) { it.id }
        check(entries.all { ids.add(it.id) }) { "队列已变化，请重新选择" }
        write(existing + entries)
    }

    @Synchronized
    fun upsert(entry: DownloadEntry) {
        val all = list().filterNot { it.id == entry.id } + entry
        write(all)
    }

    @Synchronized
    fun remove(id: String) {
        find(id)?.let { entry ->
            require(entry.storageVersion == 2) { "请先核对旧版缓存归属" }
            sidecars.remove(entry)
            for (file in listOf(fileFor(entry), partFor(entry))) {
                check(!file.exists() || file.delete()) { "未能删除缓存文件" }
            }
        }
        write(list().filterNot { it.id == id })
    }

    /** Bytes already on disk for this entry, used to resume rather than restart. */
    fun resumeOffset(entry: DownloadEntry): Long {
        val part = partFor(entry)
        return if (part.exists()) part.length() else 0L
    }

    private fun write(entries: List<DownloadEntry>) {
        val array = JSONArray()
        entries.sortedByDescending { it.updatedAt }.forEach { array.put(it.toJson()) }
        val tmp = File(root, "index.json.tmp")
        tmp.writeText(array.toString())
        check(tmp.renameTo(indexFile)) { "缓存索引写入失败" }
    }

    private fun safeName(name: String): String =
        name.replace(Regex("""[\\/:*?"<>|]"""), "_").ifBlank { "download.bin" }

    private fun DownloadEntry.toJson() = JSONObject()
        .put("sourceId", sourceId)
        .put("metadata", metadata)
        .put("validator", validator)
        .put("message", message)
        .put("positionSec", positionSec)
        .put("resumePending", resumePending)
        .put("positionUpdated", positionUpdated)
        .put("episode", episode?.json())
        .put("sidecars", JSONArray(sidecarIds))
        .put("storageVersion", storageVersion)
        .put("id", id)
        .put("mediaGuid", mediaGuid)
        .put("sourceIndex", sourceIndex)
        .put("title", title)
        .put("fileName", fileName)
        .put("bytesTotal", bytesTotal)
        .put("bytesDone", bytesDone)
        .put("status", status.name)
        .put("updatedAt", updatedAt)

    private fun JSONObject.toEntry() = DownloadEntry(
        sourceId = optString("sourceId"),
        metadata = optString("metadata"),
        validator = optString("validator"),
        message = optString("message"),
        positionSec = optInt("positionSec"),
        resumePending = optBoolean("resumePending"),
        positionUpdated = optLong("positionUpdated"),
        episode = optJSONObject("episode")?.let(CachedEpisode::fromJson),
        sidecarIds = optJSONArray("sidecars")?.let { a ->
            (0 until a.length()).map { a.optString(it) }.filter(::validSubtitleId).distinct().take(MAX_SIDECARS)
        }.orEmpty(),
        storageVersion = optInt("storageVersion", 1),
        id = optString("id"),
        mediaGuid = optString("mediaGuid"),
        sourceIndex = optInt("sourceIndex"),
        title = optString("title"),
        fileName = optString("fileName"),
        bytesTotal = optLong("bytesTotal"),
        bytesDone = optLong("bytesDone"),
        status = runCatching { DownloadStatus.valueOf(optString("status")) }
            .getOrDefault(DownloadStatus.QUEUED),
        updatedAt = optLong("updatedAt"),
    )
}

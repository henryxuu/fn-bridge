package com.yingqiao.bridge.data.download

import com.yingqiao.bridge.data.remote.FntvApi
import com.yingqiao.bridge.domain.model.AccountConfig
import com.yingqiao.bridge.domain.model.SubtitleTrack
import com.yingqiao.bridge.domain.usecase.SubtitleParser
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

internal const val MAX_SIDECARS = 6
internal const val MAX_SUBTITLE_BYTES = 4L * 1024 * 1024
private val idPattern = Regex("[A-Za-z0-9_-]{1,160}")
internal fun validSubtitleId(id: String): Boolean = idPattern.matches(id)

internal fun List<SubtitleTrack>.downloadableText(): List<SubtitleTrack> =
    filter { it.isExternal && !it.isBitmap && validSubtitleId(it.guid) &&
        it.format.trim().lowercase() in setOf("srt","subrip","ass","ssa","vtt","webvtt") }
        .distinctBy { it.guid }

internal fun suggestedSubtitles(tracks: List<SubtitleTrack>): List<String> {
    val options = tracks.downloadableText()
    val chinese = options.filter {
        it.language.lowercase().substringBefore("-") in listOf("chi","zh","zho","chs","cht") || "中" in it.title
    }
    return chinese.ifEmpty { options.take(1) }.take(MAX_SIDECARS).map { it.guid }
}

internal enum class SubtitleRepair(val message: String) {
    COMPLETE(""),
    OFFLINE("连接飞牛后可补下字幕"),
    UNAVAILABLE("无法确认原片或所选字幕已移除"),
    FAILED("部分字幕未能保存，请稍后重试"),
    BUSY("正在补下字幕…"),
}

/** A locally restored profile alone does not authenticate a server or an account. */
internal fun DownloadEntry.canRepairFrom(owner: AccountConfig, token: String): Boolean =
    owner.serverGuid.isNotBlank() && owner.profileGuid.isNotBlank() &&
        token.isNotBlank() && owner.token == token && belongsTo(owner.cacheServer, owner.cacheUser)

private fun DownloadEntry.indexedSubtitles(external: Boolean): Set<String>? {
    val rows = runCatching { JSONObject(metadata).getJSONArray("subs") }.getOrNull() ?: return null
    return (0 until rows.length()).mapNotNull {
        rows.optJSONObject(it)?.takeIf { row -> row.optBoolean("external") == external }?.optString("id")
    }.toSet()
}

/** The subtitle endpoint takes only a track ID. Check uniqueness across all cuts before filtering by file. */
internal fun FntvApi.StreamList.selectedSidecars(
    entry: DownloadEntry, requested: List<String> = entry.sidecarIds,
): List<SubtitleTrack> {
    val embedded = if (entry.status == DownloadStatus.DONE) entry.indexedSubtitles(external = false) ?: return emptyList()
        else emptySet()
    return subtitleStreams.filter { it.guid in requested && it.guid in entry.sidecarIds && it.guid !in embedded }
        .groupBy { it.guid }.values.mapNotNull { it.singleOrNull() }
        .filter { it.mediaGuid == entry.sourceId || (it.mediaGuid.isBlank() && singleFile) }
        .downloadableText()
}

/** Only append the repaired external track. Keep the original audio, video and embedded tracks. */
internal fun DownloadEntry.withSidecar(track: SubtitleTrack): DownloadEntry {
    val info = JSONObject(metadata)
    val subs = info.getJSONArray("subs")
    if ((0 until subs.length()).none { subs.getJSONObject(it).optString("id") == track.guid }) {
        subs.put(JSONObject().put("id", track.guid).put("name", track.title).put("lang", track.language)
            .put("format", track.format).put("external", true))
    }
    return copy(metadata = info.toString())
}

/** Store normalized text independently of the download index, keyed by owner, version and track. */
internal class OfflineSubtitles(private val root: File) {
    private fun path(e: DownloadEntry, id: String): File {
        require(validSubtitleId(id) && id in e.sidecarIds)
        return File(root, "text-" + DownloadEntry.digest(e.id + ":" + id))
    }
    fun exists(e: DownloadEntry, id: String) = path(e, id).let { it.isFile && it.length() in 1..MAX_SUBTITLE_BYTES }

    fun missing(e: DownloadEntry): List<String> {
        if (e.status != DownloadStatus.DONE || e.sidecarIds.isEmpty()) return emptyList()
        val indexed = e.indexedSubtitles(external = true) ?: return emptyList()
        return e.sidecarIds.filter { it !in indexed || !exists(e, it) }
    }

    fun read(e: DownloadEntry, id: String): String? =
        if (id !in e.sidecarIds || !exists(e, id)) null else path(e, id).readText()

    fun write(e: DownloadEntry, id: String, bytes: ByteArray): Boolean {
        if (exists(e, id)) return true
        val file = path(e, id)
        val temp = File(root, file.name + ".tmp")
        return try {
            temp.writeBytes(bytes)
            temp.renameTo(file)
        } catch (_: java.io.IOException) {
            false
        } finally {
            temp.delete()
        }
    }

    suspend fun fetchText(id: String, fetch: suspend (String) -> String?): ByteArray? {
        val bytes = fetch(id)?.toByteArray(Charsets.UTF_8) ?: return null
        currentCoroutineContext().ensureActive()
        return bytes.takeIf { it.size <= MAX_SUBTITLE_BYTES && SubtitleParser.parse(it).isNotEmpty() }
    }

    suspend fun save(e: DownloadEntry, candidates: List<SubtitleTrack>, fetch: suspend (String) -> String?): List<SubtitleTrack> {
        val choices = candidates.downloadableText().filter { it.guid in e.sidecarIds }.take(MAX_SIDECARS)
        return choices.filter { track ->
            currentCoroutineContext().ensureActive()
            try {
                if (exists(e, track.guid)) return@filter true
                val bytes = fetchText(track.guid, fetch) ?: return@filter false
                write(e, track.guid, bytes)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                false
            }
        }
    }

    fun remove(e: DownloadEntry) {
        for (id in e.sidecarIds) {
            val file = path(e, id)
            for (part in listOf(file, File(root, file.name + ".tmp"))) {
                check(!part.exists() || part.delete()) { "无法删除本机字幕" }
            }
        }
    }
}

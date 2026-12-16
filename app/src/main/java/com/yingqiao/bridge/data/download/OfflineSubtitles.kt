package com.yingqiao.bridge.data.download

import com.yingqiao.bridge.domain.model.SubtitleTrack
import com.yingqiao.bridge.domain.usecase.SubtitleParser
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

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

/** Store normalized text independently of the download index, keyed by owner, version and track. */
internal class OfflineSubtitles(private val root: File) {
    private fun path(e: DownloadEntry, id: String): File {
        require(validSubtitleId(id) && id in e.sidecarIds)
        return File(root, "text-" + DownloadEntry.digest(e.id + ":" + id))
    }
    fun exists(e: DownloadEntry, id: String) = path(e, id).let { it.isFile && it.length() in 1..MAX_SUBTITLE_BYTES }

    fun read(e: DownloadEntry, id: String): String? =
        if (id !in e.sidecarIds || !exists(e, id)) null else path(e, id).readText()

    suspend fun save(e: DownloadEntry, candidates: List<SubtitleTrack>, fetch: suspend (String) -> String?): List<SubtitleTrack> {
        val choices = candidates.downloadableText().filter { it.guid in e.sidecarIds }.take(MAX_SIDECARS)
        return choices.filter { track ->
            currentCoroutineContext().ensureActive()
            val file = path(e, track.guid)
            val temp = File(root, file.name + ".tmp")
            try {
                if (exists(e, track.guid)) return@filter true
                val bytes = fetch(track.guid)?.toByteArray(Charsets.UTF_8) ?: return@filter false
                currentCoroutineContext().ensureActive()
                if (bytes.size > MAX_SUBTITLE_BYTES || SubtitleParser.parse(bytes).isEmpty()) return@filter false
                temp.writeBytes(bytes)
                temp.renameTo(file)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                false
            } finally {
                temp.delete()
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

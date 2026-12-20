package com.yingqiao.bridge.data.progress

import com.yingqiao.bridge.data.download.DownloadEntry
import com.yingqiao.bridge.domain.model.AccountConfig
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

/** Same scope as a download, even after the last byte of that download has been deleted. */
internal data class ProgressKey(val id: String, val item: String, val file: String) {
    fun belongsTo(account: AccountConfig) = item.isNotBlank() && file.isNotBlank() &&
        account.cacheServer.isNotBlank() && account.cacheUser.isNotBlank() &&
        id == DownloadEntry.idOf(account.cacheServer, account.cacheUser, item, file)

    companion object {
        fun from(entry: DownloadEntry) = ProgressKey(entry.id, entry.mediaGuid, entry.sourceId)
    }
}

/** Seconds on the media timeline. Completion is kept distinct from a seek to zero. */
internal data class Bookmark(
    val key: ProgressKey,
    val seconds: Int,
    val duration: Int,
    val base: Int? = null,
    val pending: Boolean = false,
    val completed: Boolean = false,
    // Journal the attempted position before POST. Older journals only stored acknowledged writes.
    val awaitingReadback: Int? = null,
    val writeUncertain: Boolean = false,
    // A previously seen conflict remains unresolved even if one side returns to the baseline.
    val needsChoice: Boolean = false,
) {
    val local get() = if (completed) 0 else seconds

    fun decide(remote: Int?): Merge = when {
        remote == null -> Merge.KEEP
        local == remote -> Merge.AGREE
        pending && needsChoice -> Merge.ASK
        !pending || local == base -> Merge.PULL
        base == null -> Merge.KEEP
        base == remote -> Merge.PUSH
        else -> Merge.ASK
    }
}

internal enum class Merge { KEEP, AGREE, PULL, PUSH, ASK }

/**
 * A separate, app-private journal. A slow network acknowledgement may only advance
 * the baseline of a newer local edit, never replace the newer playback position.
 * Each file contains IDs and progress only. No URLs, account names, titles or tokens.
 */
internal class ProgressBook(private val directory: File) {
    private val entries = mutableMapOf<String, Bookmark>()
    private val _pending = MutableStateFlow(emptySet<String>())
    val pending = _pending.asStateFlow()

    init {
        directory.listFiles()?.filter { it.extension == "json" }?.forEach { file ->
            runCatching {
                val data = JSONObject(file.readText())
                val key = ProgressKey(file.nameWithoutExtension, data.getString("item"), data.getString("file"))
                val mark = Bookmark(key, data.getInt("position"), data.getInt("duration"),
                    if (data.isNull("base")) null else data.getInt("base"),
                    data.getBoolean("pending"), data.getBoolean("completed"),
                    data.optInt("awaitingReadback", -1).takeIf { it >= 0 },
                    data.optBoolean("writeUncertain"), data.optBoolean("needsChoice"))
                if (mark.seconds >= 0 && mark.duration >= 0 && (mark.base ?: 0) >= 0) entries[key.id] = mark
            }
        }
        publish()
    }

    @Synchronized fun get(key: ProgressKey) = entries[key.id]?.takeIf { it.key == key }
    @Synchronized fun list() = entries.values.toList()

    @Synchronized fun save(mark: Bookmark) {
        val key = mark.key
        if (get(key) == mark) return
        require(key.id.matches(Regex("[0-9a-f]{64}")))
        directory.mkdirs()
        val tmp = File(directory, key.id + ".tmp")
        tmp.writeText(JSONObject().put("item", key.item).put("file", key.file)
            .put("position", mark.seconds).put("duration", mark.duration).put("base", mark.base)
            .put("pending", mark.pending).put("completed", mark.completed)
            .put("awaitingReadback", mark.awaitingReadback).put("writeUncertain", mark.writeUncertain)
            .put("needsChoice", mark.needsChoice).toString())
        if (!tmp.renameTo(File(directory, key.id + ".json"))) throw java.io.IOException("无法保存观看进度")
        entries[key.id] = mark
        publish()
    }

    @Synchronized fun removeIfSynced(key: ProgressKey) {
        if (get(key)?.pending != false) return
        val file = File(directory, key.id + ".json")
        if (!file.exists() || file.delete()) entries.remove(key.id)
    }

    private fun publish() {
        _pending.value = entries.filterValues { it.pending }.keys.toSet()
    }
}

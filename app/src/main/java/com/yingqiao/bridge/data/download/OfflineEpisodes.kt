package com.yingqiao.bridge.data.download

import com.yingqiao.bridge.domain.model.Episode
import com.yingqiao.bridge.domain.model.MediaItem
import com.yingqiao.bridge.domain.model.MediaType
import org.json.JSONObject

/** Keep the season identity with the file even if the poster catalogue is pruned. */
data class CachedEpisode(
    val parent: String, val season: Int, val number: Int, val series: String, val title: String,
) {
    internal fun json() = JSONObject().put("parent", parent).put("season", season)
        .put("number", number).put("series", series).put("name", title)

    companion object {
        internal fun fromJson(o: JSONObject) = CachedEpisode(
            o.optString("parent"), o.optInt("season"), o.optInt("number"),
            o.optString("series"), o.optString("name"),
        ).takeIf { it.parent.isNotBlank() }

        internal fun from(item: MediaItem?) = item?.takeIf { it.seasonKey != null }?.let {
            CachedEpisode(it.parentGuid, it.seasonNumber, it.episodeNumber, it.tvTitle, it.title)
        }
    }
}

internal fun DownloadEntry.episodeItem(): MediaItem? = episode?.let {
    MediaItem(mediaGuid, it.title, tvTitle = it.series, type = MediaType.EPISODE,
        parentGuid = it.parent, seasonNumber = it.season, episodeNumber = it.number)
}

/** Require a single unambiguous file for each other episode. Never guess an unplayed version. */
internal fun localSeason(
    current: DownloadEntry,
    copies: List<DownloadEntry>,
    eligible: (DownloadEntry) -> Boolean,
    legacy: (String) -> MediaItem?,
): List<Episode> {
    val active = current.episode ?: CachedEpisode.from(legacy(current.mediaGuid)) ?: return emptyList()
    if (active.parent.isBlank()) return emptyList()
    return copies.asSequence().filter { it.status == DownloadStatus.DONE && eligible(it) }
        .mapNotNull { copy ->
            val info = copy.episode ?: CachedEpisode.from(legacy(copy.mediaGuid)) ?: return@mapNotNull null
            if (info.parent == active.parent && info.season == active.season) copy to info else null
        }
        .groupBy { it.first.mediaGuid }.values.mapNotNull { versions ->
            val picked = versions.firstOrNull { it.first.id == current.id } ?: versions.singleOrNull()
                ?: versions.filter { it.first.positionUpdated > 0 }.maxByOrNull { it.first.positionUpdated }
                ?: return@mapNotNull null
            val (entry, info) = picked
            Episode(guid = OfflineMedia.PREFIX + entry.id, title = info.title, tvTitle = info.series,
                parentGuid = info.parent, seasonNumber = info.season, episodeNumber = info.number,
                watchedTs = entry.positionSec)
        }.sortedWith(compareBy<Episode> { it.episodeNumber }.thenBy { it.guid })
        .takeIf { rows -> rows.any { it.guid == OfflineMedia.PREFIX + current.id } }.orEmpty()
}

internal const val STORAGE_MARGIN = 256L * 1024 * 1024

/** Keep unavailable choices visible, and only submit the exact files and subtitles reviewed. */
internal class EpisodeBatch(
    selected: List<MediaItem>,
    picks: Map<String, DownloadEntry>,
    saved: Map<String, List<DownloadEntry>>,
) {
    private val reviewed = selected.mapNotNull { item ->
        picks[item.guid]?.takeIf { draft ->
            draft.mediaGuid == item.guid && saved[item.guid].orEmpty().none { it.id == draft.id }
        }?.let { item to it }
    }
    val pending = reviewed.filterNot { it.second.downloadBlocked }
    val blocked = reviewed.filter { it.second.downloadBlocked }
    val ready = reviewed.size == selected.size && pending.isNotEmpty()

    fun stillSelected(ids: Set<String>, current: Map<String, DownloadEntry>) =
        ready && ids.size == reviewed.size && reviewed.all { (item, draft) ->
            item.guid in ids && current[item.guid] == draft
        }
}

internal fun batchBytes(items: List<DownloadEntry>): Long =
    items.fold(0L) { total, e ->
        require(e.bytesTotal > 0)
        Math.addExact(total, e.bytesTotal)
    }

internal fun fitsBatch(items: List<DownloadEntry>, free: Long): Boolean {
    if (items.isEmpty() || free < STORAGE_MARGIN) return false
    var space = free - STORAGE_MARGIN
    for (entry in items) {
        if (entry.bytesTotal <= 0 || entry.bytesTotal > space) return false
        space -= entry.bytesTotal
        space -= entry.sidecarIds.size.toLong() * MAX_SUBTITLE_BYTES
        if (space < 0) return false
    }
    return true
}

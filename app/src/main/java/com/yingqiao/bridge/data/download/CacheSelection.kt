package com.yingqiao.bridge.data.download

import com.yingqiao.bridge.domain.model.Episode
import com.yingqiao.bridge.domain.model.MediaItem
import com.yingqiao.bridge.domain.model.MediaSourceOption
import com.yingqiao.bridge.domain.model.MediaType
import com.yingqiao.bridge.domain.model.Season
import com.yingqiao.bridge.domain.model.StreamFileInfo
import com.yingqiao.bridge.data.remote.FntvApi

/** Custom library names (e.g. anime or documentaries) do not specify the download unit. */
internal enum class CacheKind { EPISODES, FILE, CONTAINER }

internal val MediaType.cacheKind: CacheKind get() = when (this) {
    MediaType.TV, MediaType.SEASON -> CacheKind.EPISODES
    MediaType.MOVIE, MediaType.EPISODE, MediaType.VIDEO, MediaType.UNKNOWN -> CacheKind.FILE
    MediaType.DIRECTORY, MediaType.MEDIA_DB -> CacheKind.CONTAINER
}

private val cacheId = Regex("[a-zA-Z0-9_-]+")
private val nonDownloadable = setOf("strm", "m3u8", "iso", "url")
private fun String.originalFile() = substringAfterLast('.', "").lowercase() !in nonDownloadable

internal fun MediaSourceOption.cacheable() = canPlay && mediaGuid.matches(cacheId) &&
    fileSize > 0 && fileName.ifBlank { filePath }.originalFile()

/** Both compatibility checks and retrieval must agree on which file owns the tracks. */
internal fun FntvApi.StreamList.originalFor(fileId: String): StreamFileInfo? {
    if (!fileId.matches(cacheId)) return null
    return files.singleOrNull { it.guid == fileId }
        ?: files.singleOrNull()?.takeIf { it.guid.isBlank() && fileVideos.singleOrNull()?.mediaGuid == fileId }
}

/** Revalidate the selected original before fetching sidecars or media, even after a queue restart. */
internal fun FntvApi.StreamList.downloadFile(entry: DownloadEntry): StreamFileInfo? {
    val file = originalFor(entry.sourceId) ?: return null
    val path = file.fileName.ifBlank { file.path }
    if (entry.bytesTotal <= 0 || file.size != entry.bytesTotal || !file.canPlay || !path.originalFile()) return null
    if (file.guid.isNotBlank()) return file
    val name = path.substringAfterLast('/').substringAfterLast('\\')
    if (name.isBlank() || name != entry.fileName.substringAfterLast('\\')) return null
    return file.copy(guid = entry.sourceId)
}

internal fun MediaItem.episodeItem(season: Season?, episode: Episode): MediaItem? {
    if (type.cacheKind != CacheKind.EPISODES || episode.guid.isBlank() || episode.guid == guid) return null
    val parent = season?.guid ?: guid
    if (episode.guid == parent || (season != null && episode.parentGuid.isNotBlank() && episode.parentGuid != parent &&
            episode.parentGuid != guid)) return null
    val series = episode.tvTitle.ifBlank { tvTitle }.ifBlank { if (type == MediaType.TV) title else parentTitle }
    return MediaItem(
        guid = episode.guid,
        title = episode.title.ifBlank { if (episode.episodeNumber > 0) "第 ${episode.episodeNumber} 集" else series },
        type = MediaType.EPISODE, tvTitle = series, parentGuid = parent,
        parentTitle = episode.parentTitle.ifBlank { season?.title ?: title },
        seasonNumber = episode.seasonNumber.takeIf { it > 0 } ?: season?.seasonNumber ?: seasonNumber,
        episodeNumber = episode.episodeNumber, durationSec = episode.durationSec, overview = episode.overview,
        poster = season?.poster.orEmpty().ifBlank { poster }.ifBlank { episode.poster },
        stillPath = episode.poster.ifBlank { stillPath },
        ancestorGuid = ancestorGuid, ancestorName = ancestorName, ancestorCategory = ancestorCategory,
    )
}

internal val MediaItem.episodeLabel: String get() = listOfNotNull(
    seasonNumber.takeIf { it > 0 }?.let { "第 $it 季" },
    episodeNumber.takeIf { it > 0 }?.let { "第 $it 集" } ?: title,
).joinToString(" · ")

internal val MediaItem.cacheTitle: String get() =
    if (type != MediaType.EPISODE) title
    else listOf(tvTitle.ifBlank { parentTitle }.ifBlank { title }, episodeLabel)
        .filter { it.isNotBlank() }.distinct().joinToString(" · ")

internal fun List<DownloadEntry>.cacheBadge(): String = when {
    any { it.status == DownloadStatus.DONE } -> "已离线"
    any { it.status == DownloadStatus.DOWNLOADING } -> "下载中"
    any { it.status == DownloadStatus.QUEUED } -> "排队中"
    any { it.status == DownloadStatus.PAUSED } -> "已暂停"
    isNotEmpty() -> "已中断"
    else -> ""
}

internal val MediaItem.offlineCategory: String get() = ancestorName.trim().ifEmpty {
    when (type) {
        MediaType.MOVIE -> "电影"
        MediaType.TV, MediaType.SEASON, MediaType.EPISODE -> "电视剧"
        else -> "视频"
    }
}

/** Only a stable parent id can merge episodes. Identical titles are not identity. */
internal val MediaItem.seasonKey: String? get() =
    if (type == MediaType.EPISODE && parentGuid.isNotBlank()) "$parentGuid/$seasonNumber" else null

internal fun offlineSeasons(
    list: List<DownloadEntry>, metadata: Map<String, MediaItem?>,
): Map<String, List<DownloadEntry>> =
    list.filter { metadata[it.mediaGuid]?.seasonKey != null }
        .groupBy { metadata.getValue(it.mediaGuid)!!.seasonKey!! }
        .filterValues { group -> group.distinctBy { it.mediaGuid }.size > 1 }
        .mapValues { (_, group) -> group.sortedBy { metadata[it.mediaGuid]?.episodeNumber } }

/** Call only on owned copies which passed OfflineMedia.ready. Missing metadata still has a title. */
internal fun searchOfflineCopies(
    playable: List<DownloadEntry>,
    metadata: Map<String, MediaItem?>,
    query: String,
): List<DownloadEntry> {
    val terms = query.trim().split(Regex("""\s+""")).filter(String::isNotEmpty)
    return playable.filter { entry ->
        if (entry.status != DownloadStatus.DONE) return@filter false
        val movie = metadata[entry.mediaGuid]
        val fields = listOfNotNull(entry.title, entry.fileName, movie?.title, movie?.tvTitle,
            movie?.parentTitle, movie?.releaseDate, movie?.episodeLabel)
        terms.all { term -> fields.any { it.contains(term, ignoreCase = true) } }
    }
}

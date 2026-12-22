package com.yingqiao.bridge.data.repository

import com.yingqiao.bridge.domain.model.Credit
import com.yingqiao.bridge.domain.model.Episode
import com.yingqiao.bridge.domain.model.ItemListPage
import com.yingqiao.bridge.domain.model.MediaItem
import com.yingqiao.bridge.domain.model.MediaLibrary
import com.yingqiao.bridge.domain.model.MediaSourceOption
import com.yingqiao.bridge.domain.model.PlayInfo
import com.yingqiao.bridge.domain.model.PlayListItem
import com.yingqiao.bridge.domain.model.PlaybackQualityOption
import com.yingqiao.bridge.domain.model.Season
import com.yingqiao.bridge.domain.model.VideoFormat
import com.yingqiao.bridge.domain.model.VrProjectionType

interface MediaRepository {
    companion object {
        /** Resolve against the fresh play/info response. An explicit zero means restart. */
        const val RESUME_FROM_HISTORY = -1
    }

    suspend fun continueWatching(): List<PlayListItem>
    suspend fun libraries(): List<MediaLibrary>
    suspend fun additions(libraryGuid: String, limit: Int): List<MediaItem>
    suspend fun library(
        guid: String,
        page: Int,
        pageSize: Int = 60,
        sortColumn: String = "create_time",
        sortType: String = "DESC",
        excludeGroupedVideo: Boolean = true,
        parentGuid: String = "",
    ): ItemListPage

    suspend fun detail(guid: String): MediaItem?
    suspend fun streamSources(itemGuid: String): List<MediaSourceOption>
    suspend fun seasons(tvGuid: String): List<Season>
    suspend fun seasonCredits(seasonGuid: String): List<Credit>
    suspend fun episodes(seasonGuid: String): List<Episode>
    suspend fun loadEpisodesForPlayback(playInfo: PlayInfo): List<Episode>
    suspend fun search(query: String): List<MediaItem>
    suspend fun resolvePlayback(
        itemGuid: String,
        sourceIndex: Int = -1,
        preferredFormat: VideoFormat,
        subtitleGuid: String = "",
        audioGuid: String = "",
        autoSubtitle: Boolean = true,
        forceCompatibleTranscode: Boolean = false,
        startTimestampSec: Int = RESUME_FROM_HISTORY,
        preferredQuality: PlaybackQualityOption? = null,
        sourceMediaGuid: String = "",
        recentPositions: Map<String, Int> = emptyMap(),
        fromHistoryCard: Boolean = false,
    ): PlaybackResolution

    suspend fun recordProgress(
        owner: String?,
        itemGuid: String,
        mediaGuid: String,
        videoGuid: String,
        audioGuid: String,
        subtitleGuid: String,
        positionSec: Int,
        durationSec: Int,
        speed: Float,
        playLink: String? = null,
        resolution: String = "",
        bitrate: Long = 0L,
    ): Boolean

    suspend fun setSkip(itemGuid: String, skipStart: Int, skipEnd: Int): Boolean
    suspend fun setFavorite(guid: String, favorite: Boolean): Boolean
    suspend fun setWatched(guid: String, watched: Boolean): Boolean
    suspend fun downloadSubtitle(guid: String): String?
    suspend fun fetchText(url: String, headers: Map<String, String>): String?
    suspend fun releasePlayback(playLink: String)
    fun imageUrl(path: String): String
    fun imageHeaders(path: String): Map<String, String>
}

sealed interface PlaybackResolution

/** A stale home card was resolved before opening a stream. Recheck the cache under this file ID. */
internal data class UpdatedHistoryFile(val mediaGuid: String) : PlaybackResolution

data class PlaybackPlan(
    val itemGuid: String,
    val playInfo: com.yingqiao.bridge.domain.model.PlayInfo,
    val videoTracks: List<com.yingqiao.bridge.domain.model.VideoTrack>,
    val audioTracks: List<com.yingqiao.bridge.domain.model.AudioTrack>,
    val subtitleTracks: List<com.yingqiao.bridge.domain.model.SubtitleTrack>,
    val streamInfo: com.yingqiao.bridge.domain.model.StreamInfo,
    val target: com.yingqiao.bridge.data.remote.StreamTarget,
    val fallbackTarget: com.yingqiao.bridge.data.remote.StreamTarget? = null,
    val episodes: List<Episode>,
    val currentIndex: Int,
    val format: VideoFormat,
    val sourceIndex: Int,
    val title: String,
    val subtitle: String,
    val startPositionSec: Int,
    val durationSec: Int,
    val skipStartSec: Int?,
    val skipEndSec: Int?,
    val playLink: String? = null,
    val selectedSubtitleGuid: String = "",
    val selectedAudioGuid: String = "",
    val isTranscoding: Boolean = false,
    val transcodeResolution: String = "",
    val transcodeBitrate: Long = 0L,
    val vrProjection: VrProjectionType = VrProjectionType.ERP,
    val sourceOptions: List<MediaSourceOption> = emptyList(),
    val qualityOptions: List<PlaybackQualityOption> = listOf(PlaybackQualityOption.ORIGINAL),
    val selectedQualityId: String = PlaybackQualityOption.ORIGINAL_ID,
    val originalFile: com.yingqiao.bridge.domain.model.StreamFileInfo? = null,
    val demo: LocalDemo? = null,
    // Only the owned, published file checked by OfflineMedia.plan carries this evidence.
    val completeCacheSourceId: String = "",
) : PlaybackResolution {
    val isOffline: Boolean get() = demo != null || target.url.startsWith("file:")

    /** A missing or ambiguous local episode must never cause an implicit skip. */
    fun canStep(delta: Int): Boolean {
        if (delta != 1 && delta != -1) return false
        val current = episodes.getOrNull(currentIndex) ?: return false
        val other = episodes.getOrNull(currentIndex + delta) ?: return false
        if (!isOffline) return true
        return current.episodeNumber > 0 && other.episodeNumber > 0 &&
            other.episodeNumber == current.episodeNumber + delta &&
            episodes.count { it.episodeNumber == other.episodeNumber } == 1
    }

    val localEpisodeHint: String get() {
        val current = episodes.getOrNull(currentIndex) ?: return ""
        val number = current.episodeNumber
        val nextMissing = currentIndex < episodes.lastIndex && number > 0 && !canStep(1)
        val previousMissing = currentIndex > 0 && number > 1 && !canStep(-1)
        return when {
            nextMissing -> "第 ${number + 1} 集缺失或有多个版本，请手动选集"
            previousMissing -> "第 ${number - 1} 集缺失或有多个版本，请手动选集"
            else -> "本季可选 ${episodes.size} 集  ·  仅播放本机文件"
        }
    }
}

package com.yingqiao.bridge.data.repository

import android.util.Log
import com.yingqiao.bridge.data.download.OfflineCompatibility
import com.yingqiao.bridge.data.download.cacheable
import com.yingqiao.bridge.data.progress.ProgressKey
import com.yingqiao.bridge.data.progress.RemotePoint
import com.yingqiao.bridge.data.remote.FntvApi
import com.yingqiao.bridge.data.remote.FntvHttp
import com.yingqiao.bridge.domain.model.AudioTrack
import com.yingqiao.bridge.domain.model.Episode
import com.yingqiao.bridge.domain.model.ItemListPage
import com.yingqiao.bridge.domain.model.Credit
import com.yingqiao.bridge.domain.model.MediaItem
import com.yingqiao.bridge.domain.model.MediaLibrary
import com.yingqiao.bridge.domain.model.MediaSourceOption
import com.yingqiao.bridge.domain.model.MediaType
import com.yingqiao.bridge.domain.model.PlayInfo
import com.yingqiao.bridge.domain.model.PlayListItem
import com.yingqiao.bridge.domain.model.PlaybackQualityOption
import com.yingqiao.bridge.domain.model.ProjectionMode
import com.yingqiao.bridge.domain.model.Season
import com.yingqiao.bridge.domain.model.StereoMode
import com.yingqiao.bridge.domain.model.StreamFileInfo
import com.yingqiao.bridge.domain.model.StreamInfo
import com.yingqiao.bridge.domain.model.SubtitleTrack
import com.yingqiao.bridge.domain.model.VideoFormat
import com.yingqiao.bridge.domain.model.VideoTrack
import com.yingqiao.bridge.domain.model.VrProjectionType
import com.yingqiao.bridge.domain.usecase.playbackStartMs
import com.yingqiao.bridge.platform.DeviceCodecCapabilities
import com.yingqiao.bridge.ui.common.formatBitrate
import com.yingqiao.bridge.ui.common.formatFileSize
import org.json.JSONObject

class MediaRepositoryImpl(
    private val authRepository: AuthRepositoryImpl,
    private val debugBuild: Boolean,
) : MediaRepository {
    private companion object {
        const val TAG = "MediaRepository"
        val UNSUPPORTED_DIRECT_CONTAINERS = setOf("rmvb", "rm", "wmv", "asf", "vob", "iso")
    }


    private fun api(): FntvApi {
        return authRepository.currentApi() ?: throw IllegalStateException("尚未登录飞牛影视服务器")
    }

    override suspend fun continueWatching(): List<PlayListItem> {
        Log.d(TAG, "continueWatching begin")
        return api().getPlayList().also { list ->
            Log.d(TAG, "continueWatching size=${list.size}")
        }
    }

    override suspend fun libraries(): List<MediaLibrary> {
        Log.d(TAG, "libraries begin")
        return api().getMediaDbList().also {
            Log.d(TAG, "libraries size=${it.size}")
        }
    }

    override suspend fun additions(libraryGuid: String, limit: Int): List<MediaItem> {
        val session = api()
        val page = session.getItemList(
            ancestorGuid = libraryGuid,
            pageSize = limit,
            sortColumn = "create_time",
            sortType = "DESC",
            includeFolders = false,
            excludeGroupedVideo = true,
        )
        if (session !== authRepository.currentApi()) return emptyList()
        authRepository.posters?.remember(page.list)
        return page.list
    }

    override suspend fun library(
        guid: String,
        page: Int,
        pageSize: Int,
        sortColumn: String,
        sortType: String,
        excludeGroupedVideo: Boolean,
        parentGuid: String,
    ): ItemListPage {
        val session = api()
        val result = session.getItemList(
            ancestorGuid = guid,
            page = page,
            pageSize = pageSize,
            sortColumn = sortColumn,
            sortType = sortType,
            excludeGroupedVideo = excludeGroupedVideo,
            parentGuid = parentGuid,
        )
        if (debugBuild) {
            Log.d(
                "FntvDebug",
                "library page=$page count=${result.list.size}",
            )
        }
        val loader = authRepository.posters
        if (session === authRepository.currentApi()) loader?.remember(result.list)
        return result
    }

    override suspend fun detail(guid: String): MediaItem? {
        val session = api()
        val item = session.getItemDetail(guid) ?: return null
        val loader = authRepository.posters
        if (session === authRepository.currentApi()) loader?.remember(listOf(item), detailed = true)
        return item
    }

    override suspend fun streamSources(itemGuid: String): List<MediaSourceOption> {
        val streamList = runCatching { api().getStreamList(itemGuid) }.getOrNull() ?: return emptyList()
        return MediaSourceCatalog.buildSourceOptions(streamList.fileVideos, streamList.files).map { option ->
            fun matches(id: String) = if (id.isBlank()) streamList.singleFile else id == option.mediaGuid
            val file = streamList.files.forSource(option.mediaGuid, streamList.singleFile)
            val source = option.copy(
                created = file?.created ?: 0, added = file?.added ?: 0,
                audio = streamList.audioStreams.filter { matches(it.mediaGuid) },
                subtitles = streamList.subtitleStreams.filter { matches(it.mediaGuid) },
            )
            // Both detail and episode pickers load here on IO, before enabling confirmation.
            if (source.cacheable()) source.copy(offlineNotice = OfflineCompatibility.assess(source, streamList)) else source
        }
    }

    override suspend fun seasons(tvGuid: String): List<Season> =
        api().getSeasonList(tvGuid)

    override suspend fun seasonCredits(seasonGuid: String): List<Credit> =
        api().getCredits(seasonGuid)

    override suspend fun episodes(seasonGuid: String): List<Episode> =
        api().getEpisodeList(seasonGuid)

    override suspend fun search(query: String): List<MediaItem> = api().search(query)

    override suspend fun resolvePlayback(
        itemGuid: String,
        sourceIndex: Int,
        preferredFormat: VideoFormat,
        subtitleGuid: String,
        audioGuid: String,
        autoSubtitle: Boolean,
        forceCompatibleTranscode: Boolean,
        startTimestampSec: Int,
        preferredQuality: PlaybackQualityOption?,
        sourceMediaGuid: String,
        recentPositions: Map<String, Int>,
        fromHistoryCard: Boolean,
    ): PlaybackResolution {
        authRepository.routes.prepareForMedia()
        val base = api()
        var api = authRepository.routes.preferred(base)
        val account = authRepository.currentAccount() ?: throw IllegalStateException("尚未登录")
        val canRepairCard = fromHistoryCard && sourceIndex < 0 && sourceMediaGuid.isNotBlank() &&
            startTimestampSec == MediaRepository.RESUME_FROM_HISTORY
        var info = api.getPlayInfo(itemGuid, sourceMediaGuid)
        if (info == null && api !== base && base === authRepository.currentApi()) {
            authRepository.routes.failed(api)
            api = base
            info = base.getPlayInfo(itemGuid, sourceMediaGuid)
        }
        check(info != null || canRepairCard) { "无法获取播放信息" }
        val listItem = info?.guid.orEmpty().ifBlank { itemGuid }
        check(!canRepairCard || listItem == itemGuid) { "观看记录已变更，请返回详情页重新选择" }
        val streamList = api.getStreamList(listItem)
        val rawVideoTracks = streamList.fileVideos
        val catalogOptions = MediaSourceCatalog.buildSourceOptions(rawVideoTracks, streamList.files)
        // A requested file may simply be echoed by play/info. Only ask for unscoped
        // history if a home card is missing and the catalog offers one replacement.
        if (canRepairCard && catalogOptions.size == 1 && catalogOptions.first().mediaGuid != sourceMediaGuid) {
            val file = MediaSourceCatalog.confirmedHistoryFile(itemGuid, sourceMediaGuid, streamList, api.resumeInfo(itemGuid))
            check(base === authRepository.currentApi() && account === authRepository.currentAccount()) {
                "登录已变化，请重新打开影片"
            }
            if (file != sourceMediaGuid) return UpdatedHistoryFile(file)
        }
        val playInfo = checkNotNull(info) { "无法获取播放信息" }
        // History is only a last resort for an empty server response. It must not
        // reintroduce a removed file or an unrelated attachment from a nonempty list.
        check(catalogOptions.isNotEmpty() || (streamList.files.isEmpty() && streamList.videoStreams.isEmpty())) {
            "该媒体没有可播放的视频流"
        }
        val choice = MediaSourceCatalog.playbackSource(
            catalogOptions, sourceIndex, sourceMediaGuid, rawVideoTracks.isEmpty(), playInfo.mediaGuid,
        )
        val selectedIndex = choice.index
        val streamInfo = api.getStream(choice.mediaGuid, account.account)
            ?: throw IllegalStateException("无法获取媒体流地址")
        check(!streamList.identifiesOtherFile(choice.mediaGuid, streamInfo)) {
            "返回的片源与所选文件不一致，请返回详情页重新选择"
        }
        val videoTracks = MediaSourceCatalog.playbackTracks(
            catalogOptions, rawVideoTracks, choice, streamInfo.videoStream, playInfo,
        )
        val selected = videoTracks[selectedIndex]
        val history = playInfo.forPlaybackFile(selected.mediaGuid, streamList.singleFile)
        val resumeSec = history.resumeSeconds(recentPositions)
        val resolvedSourceOptions = if (catalogOptions.isNotEmpty()) {
            catalogOptions
        } else {
            // A per-file response must not introduce a second choice absent from the catalog.
            val file = streamInfo.fileStream?.takeIf { it.guid.isBlank() || it.guid == choice.mediaGuid }
            MediaSourceCatalog.buildSourceOptions(videoTracks, listOfNotNull(file))
        }
        val selectedSourceFile = streamList.files.forSource(selected.mediaGuid, streamList.singleFile)
        val qualityOptions = MediaSourceCatalog.buildQualityOptions(selected, streamInfo)
        val requestedQuality = preferredQuality
            ?.takeUnless { it.isOriginal }
            ?.let { chosen ->
                qualityOptions.firstOrNull { it.id == chosen.id } ?: chosen
            }
        val singleSource = streamList.singleFile
        val resolvedSubtitleTracks = resolveSubtitleTracksForVersion(
            streamList.subtitleStreams, streamInfo.subtitleStreams, selected.mediaGuid, singleSource,
        )
        // Reuse the NAS-remembered subtitle when autoSubtitle is active, but prefer
        // text subtitles so we never silently force NAS transcoding for a bitmap track.
        val explicitSelectedSubtitle = resolvedSubtitleTracks.firstOrNull { it.guid == subtitleGuid && subtitleGuid.isNotBlank() }
        val preferredSubtitleGuid = explicitSelectedSubtitle?.guid ?: run {
            if (!autoSubtitle) {
                ""
            } else {
                val remembered = playInfo.subtitleGuid
                    .takeUnless { it.isBlank() || it == "no_display" }
                    ?.let { guid -> resolvedSubtitleTracks.firstOrNull { it.guid == guid } }
                when {
                    remembered != null && !remembered.isBitmap -> remembered.guid
                    else -> resolvedSubtitleTracks.firstOrNull { !it.isBitmap }?.guid.orEmpty()
                }
            }
        }
        val (baseDirectTarget, directFallback) = api.makeStreamTargets(
            mediaGuid = selected.mediaGuid,
            stream = streamInfo,
            files = listOfNotNull(selectedSourceFile),
            useNasLocal = false,
        )
        val directTarget = if (requestedQuality?.directLinkUrl != null) {
            baseDirectTarget.copy(
                url = api.absoluteUrl(requestedQuality.directLinkUrl),
                isCloudDirect = true,
                isHls = requestedQuality.isM3u8 || requestedQuality.directLinkUrl.contains(".m3u8", ignoreCase = true),
            )
        } else {
            baseDirectTarget
        }
        val firstDirect = streamInfo.directLinks.firstOrNull()
        Log.i(
            "FntvPlayer",
            "stream route cloudDirect=${directTarget.isCloudDirect} cloudType=${directTarget.cloudType} " +
                "hls=${directTarget.isHlsStream} " +
                "source=$selectedIndex/${videoTracks.size} quality=${requestedQuality?.id ?: PlaybackQualityOption.ORIGINAL_ID} " +
                "directLinks=${streamInfo.directLinks.size} " +
                "firstDirect=${firstDirect?.url?.takeIf { it.isNotBlank() }?.let { FntvApi.redactUrlForLog(it) } ?: "empty"} " +
                "firstExp=${firstDirect?.expiredAt ?: 0L} " +
                "target=${FntvApi.redactUrlForLog(directTarget.url)} " +
                "fallback=${directFallback?.let { FntvApi.redactUrlForLog(it.url) } ?: "none"}",
        )

        val fileNameHint = directTarget.fileName.ifBlank { playInfo.item?.fileName.orEmpty() }
        // A stream URL may use a name from a different version. Only infer layout from this file.
        val effectiveFileName = VideoFormatResolver.sourceName(
            mediaGuid = selected.mediaGuid,
            stream = streamInfo.fileStream,
            listed = selectedSourceFile,
            fallback = if (singleSource) playInfo.item?.fileName.orEmpty() else "",
        )
        val resolvedFormatPreview = VideoFormatResolver.resolve(
            preferred = preferredFormat,
            fileName = effectiveFileName,
            width = selected.width,
            height = selected.height,
            codecName = selected.codecName,
        )
        // Only MV-HEVC multi-view requires CypressMediaPlayer; flat 2D/3D and
        // VR180/VR360 run on Media3 ExoPlayer (zero-copy direct surface for VR
        // 8K, GPU cinema renderer for flat 2D/3D) with instant keyframe seek,
        // direct OkHttp NAS streaming, and FFmpeg audio decoding.
        val usesCypressBackend = resolvedFormatPreview == VideoFormat.MV_HEVC_3D
        // True HDR transfer (PQ/HLG/DV/explicit non-SDR range). Plain 10-bit
        // SDR (e.g. HEVC Main10 BT.709 VR180 or anime) is NOT HDR and must
        // never trigger HDR tone-mapping or forced NAS transcoding.
        val hdrSource = selected.dvProfile > 0 ||
            (selected.colorRangeType.isNotBlank() && !selected.colorRangeType.equals("SDR", true)) ||
            selected.colorTransfer.equals("smpte2084", true) ||
            selected.colorTransfer.equals("arib-std-b67", true)
        val exceedsHardwareDecoder = !DeviceCodecCapabilities.supportsHardwareDecode(
            codecName = selected.codecName,
            width = selected.width,
            height = selected.height,
        )
        val codec = selected.codecName.lowercase()
        val isH264 = codec.contains("h264") ||
            codec.contains("h.264") ||
            codec.contains("avc")
        // 10-bit H.264 (Hi10P, e.g. avc1.6E0032 common in classic BD anime) is NOT
        // supported by Qualcomm c2.qti.avc.decoder or Android MediaCodec; must transcode
        // to standard 8-bit H.264 instead of direct play or `-c:v copy` remuxing!
        val isH264Hi10P = isH264 && (
            selected.bitDepth > 8 ||
                selected.profile.contains("10", ignoreCase = true)
        )
        // DV Profile 5 has no HDR10 base layer (proprietary IPTPQc2); Profile 8.1/8.4/7
        // contain a standard 10-bit HEVC HDR10 base layer and play directly at 4K lossless.
        val isDolbyVisionProfile5 = selected.dvProfile == 5
        // ExoPlayer decodes and renders PGS bitmap subtitles natively; only
        // CypressMediaPlayer needs server-side bitmap burn-in.
        val needsBitmapBurnIn = usesCypressBackend && explicitSelectedSubtitle?.isBitmap == true

        val resolvedAudioTracks = resolveAudioTracksForVersion(
            streamListAudio = streamList.audioStreams,
            streamInfoAudio = streamInfo.audioStreams,
            selectedMediaGuid = selected.mediaGuid,
            singleSource = singleSource,
        )
        val selectedAudio = audioGuid.takeIf { it.isNotBlank() }
            ?.let { guid -> resolvedAudioTracks.firstOrNull { it.guid == guid } }
            // Prefer a stereo track for the direct 3D path. Picking a 5.1 track
            // first lets the system downmix clip on hot action soundtracks.
            ?: resolvedAudioTracks.firstOrNull { it.isDefault && it.channels in 1..2 }
            ?: resolvedAudioTracks.firstOrNull { it.channels in 1..2 }
            ?: resolvedAudioTracks.firstOrNull { it.isDefault }
            ?: resolvedAudioTracks.firstOrNull()
        // All hardware-supported streams (including 8K 8192x4096 10-bit HEVC/AV1
        // VR180/VR360, 4K/8K HDR10/HLG/DV8.1, MV-HEVC 3D, and PGS subtitles)
        // stream 100% lossless Direct Play; transcoding is only used when hardware
        // cannot decode the format or as an automatic runtime error fallback.
        val explicitTranscodeQuality = requestedQuality?.takeIf { it.directLinkUrl == null }
        val needsCompatibleStream = explicitTranscodeQuality != null ||
            forceCompatibleTranscode ||
            isH264Hi10P ||
            exceedsHardwareDecoder ||
            isDolbyVisionProfile5 ||
            needsBitmapBurnIn

        Log.i(
            "FntvPlayer",
            "stream policy direct=${!needsCompatibleStream} video=${selected.width}x${selected.height} " +
                "codec=${selected.codecName} profile=${selected.profile} bit=${selected.bitDepth} " +
                "bps=${selected.bitrate} range=${selected.colorRangeType} " +
                "transfer=${selected.colorTransfer} dv=${selected.dvProfile} hdr=$hdrSource hi10p=$isH264Hi10P " +
                "forced=$forceCompatibleTranscode exceedsHw=$exceedsHardwareDecoder " +
                "bitmapSub=$needsBitmapBurnIn cypress=$usesCypressBackend",
        )

        var target = directTarget
        var fallbackTarget = directTarget.compatibleFallback(directFallback)
        var compatiblePlayLink: String? = null
        var isTranscoding = false
        var transcodeResolution = ""
        var transcodeBitrate = 0L
        if (needsCompatibleStream) {
            val want4k = selected.width >= 2560 || selected.height >= 1440 ||
                resolvedFormatPreview.projection != ProjectionMode.FLAT
            val mustForceReencode = isH264Hi10P ||
                forceCompatibleTranscode ||
                isDolbyVisionProfile5 ||
                needsBitmapBurnIn
            val validQualities = streamInfo.qualities
                .filter { it.resolution.isNotBlank() && it.bitrate > 0 }
            Log.i(
                "FntvPlayer",
                "available qualities=" + validQualities.joinToString("|") {
                    "${it.resolution}:${it.bitrate}:m3u8=${it.isM3u8}:prog=${it.progressive}"
                },
            )
            // When source is already H.264 (e.g. Hi10P 10-bit AVC), requesting the exact
            // original bitrate + video_encoder="h264" causes fnOS NAS to remux (`-c:v copy`)
            // the undecodable Hi10P track untouched! Prefer a non-original bitrate tier so
            // fnOS invokes its encoder and outputs clean 8-bit H.264 High Profile.
            val candidateQualities = if (mustForceReencode && isH264 && selected.bitrate > 0L) {
                validQualities
                    .filter { it.bitrate < selected.bitrate }
                    .ifEmpty { validQualities }
            } else {
                validQualities
            }
            val quality = candidateQualities.let { list ->
                if (want4k) {
                    list.filter {
                        it.resolution.equals("4k", true) ||
                            it.resolution.contains("2160", true)
                    }.maxByOrNull { it.bitrate }
                        ?: list.maxByOrNull { it.bitrate }
                } else {
                    list.filter {
                        it.resolution.equals("1080", true) ||
                            it.resolution.contains("1080", true)
                    }.maxByOrNull { it.bitrate }
                        ?: list.maxByOrNull { it.bitrate }
                }
            }
            val requestedResolution = explicitTranscodeQuality?.resolution?.takeIf { it.isNotBlank() }
                ?: quality?.resolution.orEmpty().ifBlank { if (want4k) "4k" else "1080" }
            val requestedBitrate = when {
                explicitTranscodeQuality != null && explicitTranscodeQuality.bitrate > 0L ->
                    explicitTranscodeQuality.bitrate
                mustForceReencode && isH264 && selected.bitrate > 0L &&
                    (quality == null || quality.bitrate >= selected.bitrate) ->
                    (selected.bitrate * 75L / 100L).coerceIn(2_500_000L, 6_000_000L)
                quality != null && quality.bitrate > 0L -> quality.bitrate
                selected.bitrate > 0L -> selected.bitrate
                else -> if (want4k) 12_000_000L else 4_000_000L
            }
            val audio = selectedAudio
            val playLinkOutcome = runCatching {
                api.requestPlayLinkOutcome(
                    itemGuid = playInfo.guid.ifBlank { itemGuid },
                    mediaGuid = selected.mediaGuid,
                    videoGuid = selected.guid,
                    videoEncoder = "h264",
                    resolution = requestedResolution,
                    bitrate = requestedBitrate,
                    startTimestamp = if (startTimestampSec == MediaRepository.RESUME_FROM_HISTORY) {
                        (playbackStartMs(resumeSec * 1000L, history.durationSec, replacing = false) / 1000L).toInt()
                    } else startTimestampSec.coerceAtLeast(0),
                    audioEncoder = "aac",
                    audioGuid = audio?.guid.orEmpty(),
                    subtitleGuid = preferredSubtitleGuid,
                    channels = 2,
                    forcedSdr = true,
                )
            }.onFailure { Log.w("FntvPlayer", "transcode request failed", it) }.getOrNull()
            val playLink = playLinkOutcome?.playLink
            if (!playLink.isNullOrBlank()) {
                compatiblePlayLink = playLink
                isTranscoding = true
                transcodeResolution = requestedResolution
                transcodeBitrate = requestedBitrate
                // Always authenticate NAS transcode playlists with NAS credentials even when
                // the original directTarget was an external cloud/STRM direct link.
                val freshHeaders = linkedMapOf<String, String>()
                freshHeaders["User-Agent"] = FntvHttp.USER_AGENT
                if (api.currentToken.isNotBlank()) freshHeaders["Authorization"] = api.currentToken
                val cookie = api.buildCookieHeader()
                if (cookie.isNotBlank()) freshHeaders["Cookie"] = cookie
                freshHeaders["Referer"] = "${api.normalizedBaseUrl}/v/"
                target = directTarget.copy(
                    url = api.absoluteUrl(playLink),
                    headers = freshHeaders,
                    isCloudDirect = false,
                    isHls = true,
                )
                // A play_link belongs to this transcode session. Let HTTP 410 reach
                // Media3 so the controller can renew it at the current position.
                fallbackTarget = null
                Log.i(
                    "FntvPlayer",
                    "compatible transcode resolution=$requestedResolution bitrate=$requestedBitrate (hi10p=$isH264Hi10P)",
                )
            } else if (forceCompatibleTranscode) {
                if (directTarget.isCloudDirect && directFallback != null) {
                    Log.w("FntvPlayer", "transcode unavailable for cloud/STRM; falling back to NAS proxy stream")
                    target = directFallback
                    fallbackTarget = null
                } else {
                    val fileExt = fileNameHint.substringAfterLast('.', "").lowercase()
                    val codeDetail = playLinkOutcome?.let { outcome ->
                        listOfNotNull(
                            outcome.code.takeIf { it != 0 }?.let { "错误码 $it" },
                            outcome.message.takeIf { it.isNotBlank() },
                        ).joinToString(" ")
                    }.orEmpty().let { if (it.isNotBlank()) "（$it）" else "" }
                    val reason = when {
                        fileExt in UNSUPPORTED_DIRECT_CONTAINERS ->
                            "当前文件 ${fileNameHint.ifBlank { fileExt.uppercase() }} 为 ${fileExt.uppercase()} 封装格式，播放器不支持直出，且飞牛服务端转码失败$codeDetail"
                        directTarget.isCloudDirect ->
                            "直连和飞牛转码均未成功$codeDetail，请检查原文件是否可访问，或换一个片源"
                        else ->
                            "无法直接播放该媒体，且飞牛服务端转码失败$codeDetail"
                    }
                    throw IllegalStateException(reason)
                }
            }
        }

        val currentMedia = playInfo.item
        val title = currentMedia?.tvTitle?.ifBlank { currentMedia.title }
            ?: currentMedia?.title
            ?: playInfo.guid
        val subtitle = when {
            currentMedia == null -> ""
            playInfo.type == MediaType.EPISODE -> {
                val season = currentMedia.seasonNumber.takeIf { it > 0 }?.let { "第 $it 季" }.orEmpty()
                val episode = currentMedia.episodeNumber.takeIf { it > 0 }?.let { "第 $it 集" }.orEmpty()
                listOf(currentMedia.title, season, episode).filter { it.isNotBlank() }.joinToString(" · ")
            }
            playInfo.type == MediaType.MOVIE -> "电影"
            else -> currentMedia.title
        }

        // PlayerController resolves the season or nearby videos after playback begins.
        val resolvedEpisodes = listOf(
            Episode(
                guid = playInfo.guid.ifBlank { itemGuid },
                title = currentMedia?.title ?: playInfo.guid,
                tvTitle = title,
                parentGuid = playInfo.parentGuid,
                seasonNumber = currentMedia?.seasonNumber ?: 0,
                episodeNumber = currentMedia?.episodeNumber ?: 0,
                poster = currentMedia?.poster.orEmpty(),
                durationSec = playInfo.durationSec,
                watchedTs = history.tsSec,
            ),
        )
        val currentIndex = 0
        // Always retain the detected layout so selecting Auto can undo a manual override.
        val format = VideoFormatResolver.resolve(
            preferred = VideoFormat.AUTO,
            fileName = effectiveFileName,
            width = selected.width,
            height = selected.height,
            codecName = selected.codecName,
        )
        val vrProjection = VideoFormatResolver.resolveVrProjection(effectiveFileName)
        Log.i(
            "FntvPlayer",
            "resolved format=$format vrProj=$vrProjection file=${target.fileName} video=${selected.width}x${selected.height}",
        )
        val resolvedSubtitles = resolvedSubtitleTracks
        Log.i(
            "FntvPlayer",
            "tracks video=${videoTracks.size} audio=${resolvedAudioTracks.size} " +
                "subtitle=${resolvedSubtitles.size} requested=$subtitleGuid effective=$preferredSubtitleGuid " +
                "playInfoSub=${playInfo.subtitleGuid} " +
                "subs=" + resolvedSubtitles.joinToString("|") {
                    "${it.guid.take(8)}:${it.title}:${it.format}:${if (it.isExternal) "ext" else "embedded"}:${if (it.isBitmap) "bitmap" else "text"}"
                },
        )
        val effectiveQualityId = when {
            requestedQuality != null && (isTranscoding || requestedQuality.directLinkUrl != null) -> requestedQuality.id
            else -> PlaybackQualityOption.ORIGINAL_ID
        }
        return PlaybackPlan(
            itemGuid = playInfo.guid.ifBlank { itemGuid },
            playInfo = history,
            videoTracks = videoTracks,
            audioTracks = resolvedAudioTracks,
            selectedAudioGuid = selectedAudio?.guid.orEmpty(),
            subtitleTracks = resolvedSubtitles,
            streamInfo = streamInfo,
            target = target,
            fallbackTarget = fallbackTarget,
            originalFile = (selectedSourceFile ?: streamInfo.fileStream)?.takeIf { file ->
                file.guid == selected.mediaGuid && file.guid.matches(Regex("[a-zA-Z0-9_-]+")) &&
                    file.size > 0 && file.canPlay && !target.isCloudDirect && !isTranscoding &&
                    !target.isHlsStream && target.url == "${api.normalizedBaseUrl}/v/api/v1/media/range/${file.guid}" &&
                    file.fileName.substringAfterLast('.').lowercase() !in setOf("strm", "url", "m3u8", "iso")
            },
            episodes = resolvedEpisodes,
            currentIndex = currentIndex,
            format = format,
            sourceIndex = selectedIndex,
            title = title.ifBlank { "飞牛影视" },
            subtitle = subtitle,
            startPositionSec = resumeSec,
            durationSec = playInfo.durationSec.takeIf { it > 0 }
                ?: currentMedia?.durationSec
                ?: 0,
            skipStartSec = playInfo.skipOpening,
            skipEndSec = playInfo.skipEnding,
            playLink = compatiblePlayLink,
            selectedSubtitleGuid = preferredSubtitleGuid,
            isTranscoding = isTranscoding,
            transcodeResolution = transcodeResolution,
            transcodeBitrate = transcodeBitrate,
            vrProjection = vrProjection,
            sourceOptions = resolvedSourceOptions,
            qualityOptions = qualityOptions,
            selectedQualityId = effectiveQualityId,
        )
    }

    override suspend fun loadEpisodesForPlayback(playInfo: PlayInfo): List<Episode> {
        val api = runCatching { api() }.getOrNull() ?: return emptyList()
        return try {
            loadEpisodes(api, playInfo).takeIf { api === authRepository.currentApi() }.orEmpty()
        } catch (cancel: kotlinx.coroutines.CancellationException) {
            throw cancel
        } catch (_: Exception) {
            emptyList()
        }
    }

    private suspend fun loadEpisodes(api: FntvApi, playInfo: PlayInfo): List<Episode> {
        return when {
            playInfo.type == MediaType.EPISODE && playInfo.parentGuid.isNotBlank() -> {
                api.getEpisodeList(playInfo.parentGuid)
            }
            playInfo.type == MediaType.VIDEO && playInfo.parentGuid.isNotBlank() -> {
                val root = playInfo.item?.ancestorGuid.orEmpty().ifBlank { playInfo.parentGuid }
                val folder = playInfo.parentGuid.takeUnless { it == root }.orEmpty()
                videoPlaybackItems(playInfo) { page ->
                    if (api !== authRepository.currentApi()) return@videoPlaybackItems ItemListPage()
                    api.getItemList(
                        ancestorGuid = root, parentGuid = folder, excludeGroupedVideo = folder.isEmpty(),
                        page = page, pageSize = VIDEO_DIRECTORY_PAGE_SIZE,
                        sortColumn = "sort_title", sortType = "ASC",
                        videoDirectory = true,
                    )
                }.map { item ->
                    Episode(
                        guid = item.guid,
                        title = item.title,
                        tvTitle = item.tvTitle,
                        parentGuid = item.parentGuid,
                        seasonNumber = item.seasonNumber,
                        episodeNumber = item.episodeNumber,
                        poster = item.poster,
                        durationSec = item.durationSec,
                        watchedTs = item.watchedTs,
                        watched = item.watched,
                        overview = item.overview,
                    )
                }
            }
            else -> emptyList()
        }
    }

    override suspend fun recordProgress(
        owner: String?,
        itemGuid: String,
        mediaGuid: String,
        videoGuid: String,
        audioGuid: String,
        subtitleGuid: String,
        positionSec: Int,
        durationSec: Int,
        speed: Float,
        playLink: String?,
        resolution: String,
        bitrate: Long,
    ): Boolean = api().also {
        check(owner != null && owner == authRepository.posters?.namespace &&
            it === authRepository.currentApi() && it.currentToken == authRepository.currentAccount()?.token)
    }.recordPlayStatus(
        itemGuid = itemGuid,
        mediaGuid = mediaGuid,
        videoGuid = videoGuid,
        audioGuid = audioGuid,
        subtitleGuid = subtitleGuid,
        tsSec = positionSec,
        durationSec = durationSec,
        playbackSpeed = speed,
        playLink = playLink,
        resolution = resolution,
        bitrate = bitrate,
    )

    override suspend fun setSkip(itemGuid: String, skipStart: Int, skipEnd: Int): Boolean =
        api().setSkipConfig(itemGuid, skipStart, skipEnd)

    override suspend fun setFavorite(guid: String, favorite: Boolean): Boolean =
        api().setFavorite(guid, favorite)

    override suspend fun setWatched(guid: String, watched: Boolean): Boolean =
        api().setWatched(guid, watched)

    override suspend fun downloadSubtitle(guid: String): String? {
        return api().downloadSubtitle(guid)
    }

    override suspend fun fetchText(url: String, headers: Map<String, String>): String? =
        api().fetchText(url, headers)

    override suspend fun releasePlayback(playLink: String) {
        runCatching { api().quitPlayLink(playLink) }
    }

    override fun imageUrl(path: String): String = api().imageUrl(path)

    override fun imageHeaders(path: String): Map<String, String> = api().imageHeaders(path)
}

object VideoFormatResolver {
    internal fun isMultiView(fileName: String, codecName: String): Boolean =
        listOf(baseName(fileName), codecName.lowercase()).any {
            it.contains("mvhevc") || it.contains("mv-hevc") || it.contains("multiview")
        }

    private const val LR = "lr|sbs|hsbs|fsbs"
    private const val TB = "ou|hou|fou|tb|htb|tab|htab"
    private const val PANORAMA = "pano|panorama|panoramic|equirect|equirectangular"
    private fun token(pattern: String) = Regex("(?:^|[^a-z0-9])(?:$pattern)(?=$|[^a-z0-9])")
    private val lrToken = token("(?:vr(?:180|360))?(?:$LR)")
    private val tbToken = token("(?:vr(?:180|360))?(?:$TB)")
    private val panorama = token(PANORAMA)
    private val fisheye200 = token("mkx200|fisheye200|fe200|200_f")
    private val fisheye190 = token("fisheye190|fe190|190_f")
    private val fisheye180 = token("fisheye(?:180)?|fe180|rf52|(?:vr)?180(?:x180)?_f")

    // Numbers on their own can be movie titles, episode numbers or resolutions.
    private fun angleToken(angle: Int) = token(
        "(?:vr|$PANORAMA|全景)[-_. ]*$angle(?:$LR|$TB)?|" +
            "$angle[-_. ]*(?:vr|$PANORAMA|全景|°|度|deg|degrees?)|" +
            "(?:$LR|$TB)[-_. ]+$angle|$angle[-_. ]+(?:$LR|$TB)",
    )
    private val vr180 = angleToken(180)
    private val vr360 = angleToken(360)

    internal fun sourceName(
        mediaGuid: String,
        stream: StreamFileInfo?,
        listed: StreamFileInfo?,
        fallback: String,
    ): String {
        val files = listOfNotNull(stream, listed).filter { it.guid.isBlank() || it.guid == mediaGuid }
        return files.firstOrNull { it.fileName.isNotBlank() }?.fileName
            ?: files.firstOrNull { it.path.isNotBlank() }?.path
            ?: fallback
    }

    private fun baseName(fileName: String) = fileName.substringBefore('?').substringBefore('#')
        .substringAfterLast('/').substringAfterLast('\\').lowercase()

    fun resolve(
        preferred: VideoFormat,
        fileName: String,
        width: Int,
        height: Int,
        codecName: String,
    ): VideoFormat {
        if (preferred != VideoFormat.AUTO) return preferred
        val name = baseName(fileName)
        val is180 = vr180.containsMatchIn(name)
        val is360 = vr360.containsMatchIn(name)
        val stereo = when {
            isMultiView(name, codecName) -> StereoMode.MULTIPLE_VIEW
            lrToken.containsMatchIn(name) || name.contains("side by side") ||
                name.contains("side-by-side") || name.contains("左右") -> StereoMode.SIDE_BY_SIDE
            tbToken.containsMatchIn(name) || name.contains("tb3d") ||
                name.contains("top and bottom") || name.contains("top-bottom") ||
                name.contains("上下") -> StereoMode.TOP_AND_DOWN
            name.contains("3d") -> StereoMode.SIDE_BY_SIDE
            else -> StereoMode.MONO
        }
        val effectiveStereo = if (stereo == StereoMode.MONO && width > 0 && height > 0) {
            val ratio = width.toFloat() / height.toFloat()
            when {
                ratio >= 3.2f -> StereoMode.SIDE_BY_SIDE
                // A full top-and-bottom 16:9 frame is 1920x2160 (0.889).
                // Do not classify ordinary 9:16 portrait video as 3D.
                ratio in 0.8f..0.92f -> StereoMode.TOP_AND_DOWN
                else -> StereoMode.MONO
            }
        } else {
            stereo
        }
        val projection = when {
            is180 && is360 -> ProjectionMode.FLAT
            is360 -> ProjectionMode.VR360
            is180 || lens(name) != VrProjectionType.ERP -> ProjectionMode.VR180
            panorama.containsMatchIn(name) -> ProjectionMode.VR360
            else -> ProjectionMode.FLAT
        }
        return when (projection) {
            ProjectionMode.VR360 -> when (effectiveStereo) {
                StereoMode.MONO -> VideoFormat.VR360_2D
                StereoMode.TOP_AND_DOWN -> VideoFormat.VR360_3D_TB
                else -> VideoFormat.VR360_3D
            }
            ProjectionMode.VR180 -> when (effectiveStereo) {
                StereoMode.MONO -> VideoFormat.VR180_2D
                StereoMode.TOP_AND_DOWN -> VideoFormat.VR180_3D_TB
                else -> VideoFormat.VR180_3D
            }
            ProjectionMode.FLAT -> when (effectiveStereo) {
                StereoMode.SIDE_BY_SIDE -> VideoFormat.SBS_3D
                StereoMode.TOP_AND_DOWN -> VideoFormat.TB_3D
                StereoMode.MULTIPLE_VIEW -> VideoFormat.MV_HEVC_3D
                StereoMode.MONO -> VideoFormat.MONO_2D
            }
        }
    }

    fun resolveVrProjection(fileName: String): VrProjectionType = lens(baseName(fileName))

    private fun lens(name: String) = when {
        fisheye200.containsMatchIn(name) -> VrProjectionType.FISHEYE_200
        fisheye190.containsMatchIn(name) -> VrProjectionType.FISHEYE_190
        fisheye180.containsMatchIn(name) -> VrProjectionType.FISHEYE_180
        else -> VrProjectionType.ERP
    }
}

/**
 * Builds user-facing version choices (combining fnOS `video_streams` + `files`)
 * and video quality tiers (always defaulting to highest-quality Original / 原画).
 */
object MediaSourceCatalog {
    private val UNSUPPORTED_CONTAINERS = setOf("rmvb", "rm", "wmv", "asf", "vob", "iso")
    private val fileId = Regex("[a-zA-Z0-9_-]+")
    private val videoExtensions = setOf(
        "mp4", "m4v", "mov", "mkv", "webm", "avi", "flv", "ts", "m2ts", "mts", "mpeg", "mpg",
        "m2v", "3gp", "ogv", "wmv", "rmvb", "rm", "asf", "vob", "strm", "m3u8",
    )

    fun buildSourceOptions(
        videoTracks: List<VideoTrack>,
        files: List<StreamFileInfo>,
    ): List<MediaSourceOption> {
        // fnOS may have probed only some versions. Keep all known tracks first,
        // then append distinct video files without borrowing another file's metadata.
        val known = videoTracks.filter { it.mediaGuid.matches(fileId) }.distinctBy { it.mediaGuid }
        val knownIds = known.mapTo(mutableSetOf()) { it.mediaGuid }
        val unprobed = files.distinctBy { it.guid }.mapNotNull { file ->
            val name = file.fileName.ifBlank { file.path }
            if (!file.canPlay || file.playError.isNotBlank() || !file.guid.matches(fileId) ||
                name.substringAfterLast('.', "").lowercase() !in videoExtensions || file.guid in knownIds
            ) return@mapNotNull null
            VideoTrack(guid = "", mediaGuid = file.guid)
        }
        val raw = (known + unprobed).mapIndexed { index, track ->
            val file = files.forSource(track.mediaGuid, known.size == 1)
            val fileName = file?.fileName?.takeIf { it.isNotBlank() }
                ?: file?.path?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
                ?: track.title
            val baseLabel = formatSourceBaseLabel(track, fileName)
            MediaSourceOption(
                index = index,
                mediaGuid = track.mediaGuid,
                videoGuid = track.guid,
                label = baseLabel,
                resolutionType = track.resolutionType,
                colorRangeType = track.colorRangeType,
                codecName = track.codecName,
                width = track.width,
                height = track.height,
                bitrate = track.bitrate,
                dvProfile = track.dvProfile,
                profile = track.profile,
                bitDepth = track.bitDepth,
                wrapper = track.wrapper,
                fileName = fileName,
                filePath = file?.path.orEmpty().ifBlank { fileName },
                fileSize = file?.size ?: 0L,
                canPlay = file?.canPlay ?: true,
                playError = file?.playError.orEmpty(),
            )
        }

        val labelCounts = raw.groupingBy { it.label }.eachCount()
        return raw.map { option ->
            if ((labelCounts[option.label] ?: 0) <= 1) {
                option
            } else {
                val suffix = formatFileSize(option.fileSize).ifBlank {
                    option.fileName.substringAfterLast('.', "").uppercase().takeIf { it.isNotBlank() }
                        ?: "#${option.index + 1}"
                }
                option.copy(label = "${option.label} · $suffix")
            }
        }
    }

    /**
     * Picks the best default version when the user has not chosen a specific index:
     * prefers playable, supported containers (MKV/MP4 over RMVB/WMV), highest resolution,
     * probed metadata, and largest file size.
     */
    fun pickDefaultSourceIndex(options: List<MediaSourceOption>): Int {
        if (options.size <= 1) return 0
        return options.indices.maxWithOrNull(
            compareBy<Int> { options[it].canPlay }
                .thenBy { !isUnsupportedContainer(options[it].fileName) }
                .thenBy { resolutionRank(options[it]) }
                .thenBy { options[it].width > 0 && options[it].height > 0 }
                .thenBy { options[it].fileSize }
                .thenBy { options[it].bitrate }
                .thenByDescending { it },
        ) ?: 0
    }

    /** Repair only a removed history hint. Never guess by title, position, or a preferred version. */
    internal fun confirmedHistoryFile(
        itemGuid: String,
        cardFile: String,
        listing: FntvApi.StreamList,
        history: JSONObject?,
    ): String {
        if (history == null || cardFile.isBlank() || !listing.singleFile) return cardFile
        val only = buildSourceOptions(listing.fileVideos, listing.files).singleOrNull() ?: return cardFile
        if (only.mediaGuid == cardFile || !only.canPlay || only.playError.isNotBlank()) return cardFile
        val key = ProgressKey("", itemGuid, only.mediaGuid)
        return if (RemotePoint.parse(history, key) != null) only.mediaGuid else cardFile
    }

    /** A file ID remains stable if the server reorders versions between detail and playback. */
    internal fun playbackSource(
        options: List<MediaSourceOption>,
        sourceIndex: Int,
        mediaGuid: String,
        unprobed: Boolean,
        rememberedGuid: String,
    ): MediaSourceOption {
        val indexed = options.getOrNull(sourceIndex)
        val selected = when {
            options.isEmpty() && rememberedGuid.isNotBlank() &&
                (mediaGuid.isBlank() || mediaGuid == rememberedGuid) ->
                MediaSourceOption(index = 0, mediaGuid = rememberedGuid, label = "")
            mediaGuid.isNotBlank() -> indexed?.takeIf { it.mediaGuid == mediaGuid }
                ?: options.firstOrNull { it.mediaGuid == mediaGuid }
                ?: error("所选片源已变更，请返回详情页重新选择")
            indexed != null -> indexed
            unprobed -> options.firstOrNull { it.mediaGuid.isNotBlank() && it.mediaGuid == rememberedGuid }
                ?: options.firstOrNull { it.mediaGuid.isNotBlank() }
            else -> options.getOrNull(pickDefaultSourceIndex(options))
        }
        return selected?.takeIf { it.mediaGuid.matches(fileId) } ?: error("该媒体没有可播放的视频流")
    }

    /** Unprobed STRM files have one option per file. Only the requested file has stream data. */
    internal fun playbackTracks(
        options: List<MediaSourceOption>,
        listed: List<VideoTrack>,
        choice: MediaSourceOption,
        probed: VideoTrack?,
        playInfo: PlayInfo,
    ): List<VideoTrack> = options.ifEmpty { listOf(choice) }.map { option ->
        val track = listed.firstOrNull { it.mediaGuid == option.mediaGuid }
            ?: probed?.takeIf { option.index == choice.index && (it.mediaGuid.isBlank() || it.mediaGuid == choice.mediaGuid) }
        when {
            track == null -> VideoTrack(
                guid = playInfo.videoGuid.takeIf { option.mediaGuid == playInfo.mediaGuid }.orEmpty(),
                mediaGuid = option.mediaGuid,
                title = option.fileName.ifBlank { playInfo.item?.title.orEmpty() },
                durationSec = playInfo.durationSec,
            )
            track.mediaGuid.isBlank() -> track.copy(mediaGuid = option.mediaGuid)
            else -> track
        }
    }

    fun buildQualityOptions(
        videoTrack: VideoTrack,
        streamInfo: StreamInfo,
    ): List<PlaybackQualityOption> {
        val originalDetail = listOfNotNull(
            formatResolutionLabel(videoTrack.resolutionType, videoTrack.width, videoTrack.height)
                .takeIf { it.isNotBlank() },
            formatBitrate(videoTrack.bitrate).takeIf { it.isNotBlank() },
            "无损直出",
        ).joinToString(" · ")
        val original = PlaybackQualityOption(
            id = PlaybackQualityOption.ORIGINAL_ID,
            label = "原画",
            detail = originalDetail.ifBlank { "最高画质无损直出" },
            isOriginal = true,
            resolution = videoTrack.resolutionType,
            bitrate = videoTrack.bitrate,
        )

        val extras = mutableListOf<PlaybackQualityOption>()
        val seenKeys = mutableSetOf<String>()

        // Secondary cloud direct-link tiers (if server offers multiple direct resolutions).
        streamInfo.directLinks.drop(1).forEachIndexed { idx, link ->
            if (link.url.isBlank()) return@forEachIndexed
            val resLabel = normalizeQualityLabel(link.resolution)
            if (resLabel.isBlank() && link.bitrate <= 0L) return@forEachIndexed
            val key = "direct:${resLabel.lowercase()}:${link.bitrate}"
            if (!seenKeys.add(key)) return@forEachIndexed
            val label = resLabel.ifBlank { "清晰度 ${idx + 2}" }
            val detail = listOfNotNull(
                formatBitrate(link.bitrate).takeIf { it.isNotBlank() },
                "直连",
            ).joinToString(" · ")
            extras += PlaybackQualityOption(
                id = "direct_${link.resolution.lowercase()}_${link.bitrate}_$idx",
                label = label,
                detail = detail,
                isOriginal = false,
                resolution = link.resolution,
                bitrate = link.bitrate,
                directLinkUrl = link.url,
                isM3u8 = link.isM3u8,
            )
        }

        // Server transcode quality tiers from `/v/api/v1/stream` `qualities`.
        streamInfo.qualities.forEach { q ->
            if (q.resolution.isBlank() && q.bitrate <= 0L) return@forEach
            val resLabel = normalizeQualityLabel(q.resolution)
            if (resLabel.isBlank()) return@forEach
            val key = "tx:${resLabel.lowercase()}:${q.bitrate}"
            if (!seenKeys.add(key)) return@forEach
            val detail = listOfNotNull(
                formatBitrate(q.bitrate).takeIf { it.isNotBlank() },
                "转码",
            ).joinToString(" · ")
            extras += PlaybackQualityOption(
                id = "tx_${q.resolution.lowercase()}_${q.bitrate}",
                label = resLabel,
                detail = detail,
                isOriginal = false,
                resolution = q.resolution,
                bitrate = q.bitrate,
            )
        }

        val sortedExtras = extras.sortedWith(
            compareByDescending<PlaybackQualityOption> { qualityResolutionRank(it.resolution, it.label) }
                .thenByDescending { it.bitrate },
        )
        return listOf(original) + sortedExtras
    }

    private fun isUnsupportedContainer(fileName: String): Boolean {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return ext.isNotBlank() && ext in UNSUPPORTED_CONTAINERS
    }

    private fun formatSourceBaseLabel(track: VideoTrack, fileName: String): String {
        val res = formatResolutionLabel(track.resolutionType, track.width, track.height)
            .ifBlank { inferResolutionFromFileName(fileName) }
        val range = when {
            track.dvProfile > 0 -> "DV"
            track.colorRangeType.isNotBlank() -> track.colorRangeType.uppercase()
            fileName.contains("dovi", ignoreCase = true) ||
                Regex("(^|[^a-z0-9])dv([^a-z0-9]|$)", RegexOption.IGNORE_CASE).containsMatchIn(fileName) -> "DV"
            fileName.contains("hdr", ignoreCase = true) -> "HDR"
            else -> ""
        }
        val combined = listOf(res, range).filter { it.isNotBlank() }.joinToString(" ")
        if (combined.isNotBlank()) return combined
        val ext = fileName.substringAfterLast('.', "").uppercase()
        return if (ext.isNotBlank() && ext.length <= 5) "$ext 版本" else "未知版本"
    }

    private fun formatResolutionLabel(resolutionType: String, width: Int, height: Int): String {
        val norm = normalizeQualityLabel(resolutionType)
        if (norm.isNotBlank()) return norm
        return when {
            width >= 7000 || height >= 3800 -> "8K"
            width >= 3600 || height >= 2000 -> "4K"
            width >= 2400 || height >= 1350 -> "2K"
            width >= 1800 || height >= 1000 -> "1080P"
            width >= 1200 || height >= 680 -> "720P"
            width >= 600 || height >= 420 -> "480P"
            width > 0 && height > 0 -> "${height}P"
            else -> ""
        }
    }

    private fun inferResolutionFromFileName(fileName: String): String {
        val lower = fileName.lowercase()
        return when {
            lower.contains("4320p") || lower.contains("8k") -> "8K"
            lower.contains("2160p") || Regex("(^|[^a-z0-9])4k([^a-z0-9]|$)").containsMatchIn(lower) -> "4K"
            lower.contains("1440p") || Regex("(^|[^a-z0-9])2k([^a-z0-9]|$)").containsMatchIn(lower) -> "2K"
            lower.contains("1080p") || lower.contains("1080i") -> "1080P"
            lower.contains("720p") -> "720P"
            lower.contains("480p") -> "480P"
            else -> ""
        }
    }

    internal fun normalizeQualityLabel(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return ""
        val lower = trimmed.lowercase()
        return when {
            lower == "original" || lower == "原画" -> "原画"
            lower == "other" || lower == "其他" -> "其他"
            lower.contains("8k") || lower.contains("4320") -> "8K"
            lower.contains("4k") || lower.contains("2160") -> "4K"
            lower.contains("2k") || lower.contains("1440") -> "2K"
            lower.contains("1080") -> "1080P"
            lower.contains("720") -> "720P"
            lower.contains("480") -> "480P"
            lower.contains("360") -> "360P"
            else -> trimmed.uppercase()
        }
    }

    private fun resolutionRank(option: MediaSourceOption): Int {
        val res = formatResolutionLabel(option.resolutionType, option.width, option.height)
            .ifBlank { inferResolutionFromFileName(option.fileName) }
        return qualityResolutionRank(res, option.label)
    }

    private fun qualityResolutionRank(resolution: String, label: String): Int {
        val text = "$resolution $label".lowercase()
        return when {
            text.contains("8k") || text.contains("4320") -> 8000
            text.contains("4k") || text.contains("2160") -> 4000
            text.contains("2k") || text.contains("1440") -> 2000
            text.contains("1080") -> 1080
            text.contains("720") -> 720
            text.contains("480") -> 480
            text.contains("360") -> 360
            text.contains("其他") || text.contains("other") -> 100
            else -> 0
        }
    }
}

// An intentional in-player source switch supplies its own timestamp. Fresh starts
// cannot borrow a different cut's history, even if both files belong to one movie.
internal fun PlayInfo.forPlaybackFile(id: String, singleFile: Boolean = false): PlayInfo =
    if (id == mediaGuid) this else copy(
        mediaGuid = id, videoGuid = "", audioGuid = "", subtitleGuid = "",
        tsSec = if (singleFile && mediaGuid.isBlank()) tsSec else 0,
    )

// A pending seek can determine the start position without becoming a server acknowledgement.
internal fun PlayInfo.resumeSeconds(recentPositions: Map<String, Int>): Int =
    if (mediaGuid.isBlank()) tsSec else recentPositions[mediaGuid] ?: tsSec

private fun List<StreamFileInfo>.forSource(mediaGuid: String, singleSource: Boolean): StreamFileInfo? =
    firstOrNull { mediaGuid.isNotBlank() && it.guid == mediaGuid }
        ?: singleOrNull()?.takeIf { singleSource && it.guid.isBlank() }

// The item-wide list may interleave versions. Only a file-specific /stream response
// or a single-file item can safely supply tracks without a media_guid.
internal fun resolveSubtitleTracksForVersion(
    listed: List<SubtitleTrack>,
    scoped: List<SubtitleTrack>,
    mediaGuid: String,
    singleSource: Boolean,
): List<SubtitleTrack> = listed.filter { it.mediaGuid == mediaGuid || (singleSource && it.mediaGuid.isBlank()) }
    .ifEmpty { scoped.filter { it.mediaGuid == mediaGuid || it.mediaGuid.isBlank() } }

internal fun resolveAudioTracksForVersion(
    streamListAudio: List<AudioTrack>,
    streamInfoAudio: List<AudioTrack>,
    selectedMediaGuid: String,
    singleSource: Boolean = false,
): List<AudioTrack> {
    val listed = streamListAudio.filter {
        it.mediaGuid == selectedMediaGuid || (singleSource && it.mediaGuid.isBlank())
    }
    val scoped = streamInfoAudio.filter { it.mediaGuid == selectedMediaGuid || it.mediaGuid.isBlank() }
    // Keep the fuller roster and its ordering. A file probe can omit metadata
    // already returned by stream/list, and the reverse is also possible.
    val (tracks, extra) = if (listed.size > scoped.size) listed to scoped else scoped to listed
    if (extra.isEmpty() || (selectedMediaGuid.isBlank() && !singleSource)) return tracks
    val counts = tracks.groupingBy { it.guid }.eachCount()
    val byGuid = extra.groupBy { it.guid }
    val canRestoreDefault = tracks.none { it.isDefault } && extra.count { it.isDefault } == 1
    return tracks.map { track ->
        if (track.guid.isBlank() || counts[track.guid] != 1) return@map track
        val match = byGuid[track.guid]?.singleOrNull() ?: return@map track
        track.withAudioDetails(match, canRestoreDefault)
    }
}

private fun AudioTrack.withAudioDetails(other: AudioTrack, canRestoreDefault: Boolean): AudioTrack {
    fun conflicts(a: String, b: String) = a.isNotBlank() && b.isNotBlank() && !a.trim().equals(b.trim(), true)
    if (conflicts(codecName, other.codecName) || conflicts(language, other.language) ||
        conflicts(layout, other.layout) ||
        (channels > 0 && other.channels > 0 && channels != other.channels) ||
        (sampleRate > 0 && other.sampleRate > 0 && sampleRate != other.sampleRate)
    ) return this
    return copy(
        // A missing title is parsed as the raw language code.
        title = if (title.isBlank() || title.equals(language, true)) other.title.ifBlank { title } else title,
        language = language.ifBlank { other.language },
        codecName = codecName.ifBlank { other.codecName },
        channels = if (channels > 0) channels else other.channels,
        sampleRate = if (sampleRate > 0) sampleRate else other.sampleRate,
        layout = layout.ifBlank { other.layout },
        mediaGuid = mediaGuid.ifBlank { other.mediaGuid },
        isDefault = isDefault || (canRestoreDefault && other.isDefault),
    )
}


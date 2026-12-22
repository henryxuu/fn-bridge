package com.yingqiao.bridge.ui.player

import com.yingqiao.bridge.data.download.OfflineMedia
import com.yingqiao.bridge.data.repository.PlaybackPlan
import com.yingqiao.bridge.data.repository.LocalDemo
import com.yingqiao.bridge.domain.model.AudioTrack
import com.yingqiao.bridge.domain.model.VideoFormat
import com.yingqiao.bridge.ui.player.stereo2d3d.trackLanguage

internal val PlaybackPlan.isOrbit: Boolean
    get() = demo != null && itemGuid == LocalDemo.ORBIT_ID && playInfo.guid == itemGuid &&
        playInfo.mediaGuid == itemGuid && playLink == null && completeCacheSourceId.isEmpty() &&
        format == VideoFormat.SBS_3D && sourceIndex == 0 && selectedAudioGuid == LocalDemo.ORBIT_AUDIO &&
        videoTracks.singleOrNull()?.let { it.mediaGuid == itemGuid && it.width == 1920 && it.height == 540 } == true &&
        target.url == LocalDemo.ORBIT_URL && target.headers.isEmpty() && !target.isCloudDirect &&
        !isTranscoding && !target.isHlsStream && fallbackTarget == null &&
        audioTracks.singleOrNull()?.let {
            it.guid == LocalDemo.ORBIT_AUDIO && it.mediaGuid == itemGuid && it.channels == 8 &&
                it.layout == "7.1" && it.sampleRate == 48000 && it.codecName == "RAW"
        } == true

// Cache metadata alone is never evidence of a successful download. During local
// playback the extractor must also verify each stream before it reaches a decoder.
internal fun PlaybackPlan.surroundPathVerified(): Boolean {
    if (demo != null || LocalDemo.owns(itemGuid) || target.url.startsWith("asset:")) return isOrbit
    if (isTranscoding || target.isHlsStream) return false
    if (!isOffline) return completeCacheSourceId.isEmpty()
    if (!verifiedCacheFile()) return false
    return audioTracks.any { track ->
        track.cachedCandidate(completeCacheSourceId) &&
            audioTracks.count { it.guid == track.guid } == 1 &&
            audioTracks.count { it.sameSignal(track) } == 1
    }
}

private fun PlaybackPlan.verifiedCacheFile(): Boolean =
    itemGuid.startsWith(OfflineMedia.PREFIX) && itemGuid.length > OfflineMedia.PREFIX.length &&
        completeCacheSourceId.isNotBlank() && completeCacheSourceId == playInfo.mediaGuid &&
        videoTracks.singleOrNull()?.mediaGuid == completeCacheSourceId &&
        target.url.startsWith("file:///") && target.headers.isEmpty() && !target.isCloudDirect &&
        fallbackTarget == null && demo == null

private fun AudioTrack.cachedCandidate(sourceId: String): Boolean =
    mediaGuid == sourceId && guid.isNotBlank() && trackLanguage(language).isNotBlank() &&
        sampleRate == 48_000 && when (layout.trim().lowercase()) {
            "7.1" -> channels == 8 && surroundCodec() in setOf("dts", "truehd")
            "5.1(side)" -> channels == 6 && surroundCodec() == "dts"
            else -> false
        }

private fun AudioTrack.sameSignal(other: AudioTrack): Boolean =
    channels == other.channels && trackLanguage(language) == trackLanguage(other.language) &&
        surroundCodec() == other.surroundCodec()

// At the first packet we only have file formats. Avoid the menu's fuzzy title and
// index ranking here. The UI additionally verifies the menu GUID after real selection.
internal fun PlaybackPlan.cacheTrackMatches(decoded: List<AudioTrack>, index: Int): Boolean {
    val actual = decoded.getOrNull(index) ?: return false
    val source = audioTracks.singleOrNull { it.sameSignal(actual) } ?: return false
    return confirmedSurroundLayout(decoded, index, source.guid) != null
}

internal val PlayerUiState.inSurroundCinema: Boolean
    get() = cinemaMode && plan != null && usesCinemaEngine && !effectiveFormat().isImmersive

internal fun PlayerUiState.surroundStatus(processorStatus: String): String = when {
    !virtualSurroundAuto -> "已关闭"
    !usesCinemaEngine || effectiveFormat().isImmersive -> "未启用 · 当前播放方式不支持"
    !cinemaMode -> "未启用 · 当前为窗口播放"
    plan == null || phase == PlayerPhase.ERROR -> "未启用 · 暂无播放信号"
    playbackAudio.receivedChannels == 1 -> "未启用 · 实收单声道"
    playbackAudio.receivedChannels == 2 -> "未启用 · 实收双声道"
    !plan.surroundPathVerified() -> "未启用 · 当前播放方式不支持"
    playbackAudio.receivedChannels > 0 && playbackAudio.receivedChannels !in setOf(6, 8) ->
        "未启用 · 布局未确认"
    plan.isOrbit -> when {
        audioDecoderName.isNotBlank() && audioDecoderName != "orbit-pcm16-guarded" -> "未启用 · 当前使用兼容解码"
        playbackAudio.receivedCodec.equals("RAW", true) && playbackAudio.receivedChannels == 8 &&
            playbackAudio.outputChannels == 2 && audioDecoderName == "orbit-pcm16-guarded" -> processorStatus
        else -> "未启用 · 布局未确认"
    }
    playbackAudio.receivedCodec.isNotBlank() && !playbackAudio.receivedCodec.startsWith("DTS", true) &&
        !(playbackAudio.receivedCodec.equals("TrueHD", true) && playbackAudio.receivedChannels == 8) ->
        "未启用 · 当前音轨暂不支持"
    audioDecoderName.isNotBlank() && !audioDecoderName.endsWith("-guarded") ->
        "未启用 · 当前使用兼容解码"
    else -> processorStatus
}

/**
 * Menu matching is deliberately permissive. For rendering, the selected Media3 track must
 * uniquely identify the same file track in both directions. A positional tie-breaker or a
 * default flag cannot prove a layout (e.g. a commentary may have the same language).
 */
internal fun PlaybackPlan.confirmedSurroundLayout(
    discovered: List<AudioTrack>,
    selectedIndex: Int,
    menuGuid: String,
): String? {
    if (isTranscoding || target.isHlsStream || menuGuid.isBlank()) return null
    val actual = discovered.getOrNull(selectedIndex) ?: return null
    val source = audioTracks.singleOrNull { it.guid == menuGuid } ?: return null
    if (demo != null) {
        // Only this built-in master fixes the channel order. The renderer checks actual PCM16.
        return "7.1".takeIf { isOrbit && discovered.size == 1 && actual.channels == 8 &&
            actual.sampleRate == 48000 && actual.codecName.equals("RAW", true) }
    }
    if (source.mediaGuid.isNotBlank() && source.mediaGuid != playInfo.mediaGuid) return null
    if (itemGuid.startsWith(OfflineMedia.PREFIX) &&
        (!verifiedCacheFile() || !source.cachedCandidate(completeCacheSourceId) || actual.sampleRate != 48_000)
    ) return null
    val layout = source.layout.trim().lowercase()
    val channels = when (layout) {
        "7.1" -> 8
        "5.1", "5.1(side)" -> 6
        else -> return null
    }
    val language = trackLanguage(actual.language).takeIf { it.isNotBlank() } ?: return null
    val codec = actual.surroundCodec() ?: return null
    fun matches(track: AudioTrack): Boolean =
        track.channels == channels && trackLanguage(track.language) == language && track.surroundCodec() == codec
    if (discovered.singleOrNull(::matches) != actual || audioTracks.singleOrNull(::matches) != source) return null
    if (source.sampleRate > 0 && actual.sampleRate > 0 && source.sampleRate != actual.sampleRate) return null
    return layout
}

// MKV A_DTS is reported as DTS even for a track with the HD extension. Do not infer
// the decoded channel map from this comparison; the renderer must check its own input.
private fun AudioTrack.surroundCodec(): String? =
    when (val codec = codecName.lowercase().filter(Char::isLetterOrDigit)) {
        "", "unknown", "xunknown", "na", "null" -> null
        "dts", "dtshd", "dtshdma", "dtshdhra" -> "dts"
        "truehd", "truehdatmos", "dolbytruehd", "dolbytruehdatmos" -> "truehd"
        "eac3", "eac3atmos", "eac3joc" -> "eac3"
        else -> codec
    }

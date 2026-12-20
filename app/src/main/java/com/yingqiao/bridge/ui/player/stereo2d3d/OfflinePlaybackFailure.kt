package com.yingqiao.bridge.ui.player.stereo2d3d

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.yingqiao.bridge.data.download.OFFLINE_UNAVAILABLE
import com.yingqiao.bridge.data.download.OfflineFileIssue

/** Separate the viewer's local diagnosis from the online player's retry policy. */
internal data class OfflinePlaybackFailure(val code: Int? = null, val reason: Reason = Reason.UNKNOWN) {
    enum class Reason { VIDEO, VIDEO_LIMIT, AUDIO, CONTAINER, UNKNOWN }

    fun message(fileIssue: OfflineFileIssue? = null, alternateAudio: Boolean = false): String {
        val text = fileIssue?.message ?: when (reason) {
            Reason.VIDEO -> "当前视频编码暂不支持，请尝试其他片源"
            Reason.VIDEO_LIMIT -> "视频规格超出头显解码能力，请尝试其他片源"
            Reason.AUDIO -> if (alternateAudio) "当前音轨无法播放，请切换音轨" else "当前音轨无法播放"
            Reason.CONTAINER -> "当前文件格式暂不支持"
            Reason.UNKNOWN -> OFFLINE_UNAVAILABLE
        }
        return if (code == null) text else "$text（错误码 $code）"
    }

    companion object {
        @OptIn(UnstableApi::class)
        fun media3(code: Int, mime: String?, support: Int? = null): OfflinePlaybackFailure {
            val unsupported = code == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ||
                (code == PlaybackException.ERROR_CODE_DECODING_FAILED || code == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED) &&
                    (support == C.FORMAT_UNSUPPORTED_TYPE || support == C.FORMAT_UNSUPPORTED_SUBTYPE)
            val exceeds = code == PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES
            val reason = when {
                code == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED -> Reason.CONTAINER
                !unsupported && !exceeds -> Reason.UNKNOWN
                mime?.startsWith("audio/") == true -> Reason.AUDIO
                mime?.startsWith("video/") != true -> Reason.UNKNOWN
                exceeds -> Reason.VIDEO_LIMIT
                else -> Reason.VIDEO
            }
            return OfflinePlaybackFailure(code, reason)
        }
    }
}

/** One instance per opened file. Never use server metadata to offer a track the player cannot select. */
@OptIn(UnstableApi::class)
internal class OfflineAudioRetry {
    private val failed = mutableSetOf<TrackSelectionOverride>()
    private var alternative: TrackSelectionOverride? = null
    val available get() = alternative != null

    fun onFailure(tracks: Tracks, format: Format?) {
        alternative = null
        val options = mutableListOf<TrackSelectionOverride>()
        var identified = false
        for (group in tracks.groups) {
            if (group.type != C.TRACK_TYPE_AUDIO) continue
            for (i in 0 until group.length) {
                val track = TrackSelectionOverride(group.mediaTrackGroup, i)
                if (group.isTrackSelected(i)) {
                    val selected = group.getTrackFormat(i)
                    if (format == null || selected.sampleMimeType != format.sampleMimeType ||
                        (format.id != null && selected.id != format.id)) return
                    identified = true
                    failed.add(track)
                } else if (group.getTrackSupport(i) == C.FORMAT_HANDLED) {
                    options.add(track)
                }
            }
        }
        if (identified) alternative = options.firstOrNull { it !in failed }
    }

    /** Media3 goes idle after an error. Apply the new selection before preparing the same file. */
    fun retry(player: ExoPlayer, positionMs: Long, playWhenReady: Boolean) {
        val next = checkNotNull(alternative)
        alternative = null
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
            .setOverrideForType(next)
            .build()
        player.seekTo(positionMs.coerceAtLeast(0L))
        player.playWhenReady = playWhenReady
        player.prepare()
    }
}

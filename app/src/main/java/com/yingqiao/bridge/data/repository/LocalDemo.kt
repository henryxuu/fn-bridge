package com.yingqiao.bridge.data.repository

import com.yingqiao.bridge.data.remote.StreamTarget
import com.yingqiao.bridge.domain.model.*

/** One window-scoped sample. No server identity, account token, file paths or saved downloads. */
class LocalDemo internal constructor(internal val fromLibrary: Boolean = false) {
    @Volatile var positionSec = 0
        private set

    internal fun rememberPosition(seconds: Int) {
        positionSec = seconds.takeIf { it in 1 until DURATION - 1 } ?: 0
    }

    internal fun plan(audioId: String?, subtitleId: String?, autoSubtitle: Boolean): PlaybackPlan {
        val video = VideoTrack(ID, ID, codecName = "h264", width = 1280, height = 720,
            resolutionType = "720p", durationSec = DURATION, bitDepth = 8)
        val audio = listOf(
            AudioTrack("halo-stereo", "原声 · 立体声", codecName = "aac", channels = 2,
                isDefault = true, mediaGuid = ID, sampleRate = 48000),
            AudioTrack("halo-mono", "轻声 · 单声道", codecName = "aac", channels = 1,
                mediaGuid = ID, sampleRate = 48000),
        )
        val caption = SubtitleTrack("halo-zh", "简体中文", "zh", isExternal = true, mediaGuid = ID)
        val captions = listOf(caption)
        return PlaybackPlan(
            itemGuid = ID, playInfo = PlayInfo(ID, mediaGuid = ID, durationSec = DURATION),
            videoTracks = listOf(video), audioTracks = audio, subtitleTracks = captions,
            streamInfo = StreamInfo(video, audio, captions),
            target = StreamTarget("asset:///$VIDEO", emptyMap(), false, 0, "halo.mp4"),
            episodes = emptyList(), currentIndex = 0, format = VideoFormat.MONO_2D, sourceIndex = 0,
            title = TITLE, subtitle = "本机演示", startPositionSec = positionSec, durationSec = DURATION,
            skipStartSec = null, skipEndSec = null, demo = this,
            selectedAudioGuid = audio.firstOrNull { it.guid == audioId }?.guid ?: audio.first().guid,
            selectedSubtitleGuid = if (autoSubtitle || subtitleId == caption.guid) caption.guid else "",
        )
    }

    companion object {
        const val ID = "showcase:halo"
        const val TITLE = "光环之外"
        const val VIDEO = "showcase/halo.mp4"
        const val SUBTITLES = "showcase/halo.zh.srt"
        const val DURATION = 180
    }
}

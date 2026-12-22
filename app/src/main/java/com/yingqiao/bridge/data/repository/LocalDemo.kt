package com.yingqiao.bridge.data.repository

import com.yingqiao.bridge.data.remote.StreamTarget
import com.yingqiao.bridge.domain.model.*

/** One visit to the demo detail page. Neither title has a server or download identity. */
class LocalDemo internal constructor(internal val fromLibrary: Boolean = false) {
    private data class HaloResume(val seconds: Int = 0, val audio: String? = null, val captions: Boolean = true)
    @Volatile private var halo = HaloResume()
    val positionSec get() = halo.seconds

    internal fun rememberPosition(seconds: Int, audioId: String? = null, captions: Boolean = true) {
        halo = if (seconds in 1 until DURATION - 1) HaloResume(seconds, audioId, captions) else HaloResume()
    }

    internal fun plan(audioId: String?, subtitleId: String?, autoSubtitle: Boolean): PlaybackPlan {
        val resume = halo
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
            title = TITLE, subtitle = "本机演示", startPositionSec = resume.seconds, durationSec = DURATION,
            skipStartSec = null, skipEndSec = null, demo = this,
            selectedAudioGuid = audio.firstOrNull { it.guid == (audioId ?: resume.audio) }?.guid ?: audio.first().guid,
            selectedSubtitleGuid = if ((autoSubtitle && resume.captions) || subtitleId == caption.guid) caption.guid else "",
        )
    }

    // The short film always starts at zero and never shares Halo's bookmark or sidecar.
    internal fun orbitPlan(): PlaybackPlan {
        val video = VideoTrack(ORBIT_ID, ORBIT_ID, codecName = "h264", width = 1920,
            height = 540, durationSec = 30, bitDepth = 8)
        val audio = listOf(AudioTrack(ORBIT_AUDIO, "原声 · 7.1", codecName = "RAW",
            channels = 8, isDefault = true, mediaGuid = ORBIT_ID, sampleRate = 48000, layout = "7.1"))
        return PlaybackPlan(
            itemGuid = ORBIT_ID, playInfo = PlayInfo(ORBIT_ID, mediaGuid = ORBIT_ID, durationSec = 30),
            videoTracks = listOf(video), audioTracks = audio, subtitleTracks = emptyList(),
            streamInfo = StreamInfo(video, audio, emptyList()),
            target = StreamTarget(ORBIT_URL, emptyMap(), false, 0, "orbit.mkv"),
            episodes = emptyList(), currentIndex = 0, format = VideoFormat.SBS_3D, sourceIndex = 0,
            title = "光环之外·近轨", subtitle = "空间影音体验", startPositionSec = 0,
            durationSec = 30, skipStartSec = null, skipEndSec = null, demo = this,
            selectedAudioGuid = ORBIT_AUDIO, selectedSubtitleGuid = "",
        )
    }

    companion object {
        internal const val ORBIT_ID = "showcase:orbit"
        internal const val ORBIT_AUDIO = "orbit-71"
        internal const val ORBIT_VIDEO = "showcase/orbit.mkv"
        internal const val ORBIT_URL = "asset:///$ORBIT_VIDEO"
        internal fun owns(itemGuid: String) = itemGuid == ID || itemGuid == ORBIT_ID
        const val ID = "showcase:halo"
        const val TITLE = "光环之外"
        const val VIDEO = "showcase/halo.mp4"
        const val SUBTITLES = "showcase/halo.zh.srt"
        const val DURATION = 180
    }
}

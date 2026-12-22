package com.yingqiao.bridge

import com.yingqiao.bridge.data.remote.StreamTarget
import com.yingqiao.bridge.data.repository.PlaybackPlan
import com.yingqiao.bridge.domain.model.AudioTrack
import com.yingqiao.bridge.domain.model.CinemaRoom
import com.yingqiao.bridge.domain.model.PlayInfo
import com.yingqiao.bridge.domain.model.StreamInfo
import com.yingqiao.bridge.domain.model.VideoFormat
import com.yingqiao.bridge.ui.player.PlayerUiState
import com.yingqiao.bridge.ui.player.confirmedSurroundLayout
import com.yingqiao.bridge.ui.player.inSurroundCinema
import com.yingqiao.bridge.ui.player.stereo2d3d.PlaybackAudioInfo
import com.yingqiao.bridge.ui.player.stereo2d3d.playableAudioTracks
import com.yingqiao.bridge.ui.player.surroundStatus
import org.junit.Assert.*
import org.junit.Test

class SurroundSourceTest {
    private val en = AudioTrack("en-dts", "", "eng", "dts", 8, true, "cut", 48000, "7.1")
    private val thd = en.copy(guid = "en-thd", codecName = "truehd")
    private val cn = en.copy(guid = "zh-dts", language = "chi", isDefault = false)
    private val side = en.copy(guid = "en-ac3", codecName = "ac3", channels = 6, isDefault = false, layout = "5.1(side)")
    private val plan = PlaybackPlan(
        itemGuid = "movie", playInfo = PlayInfo("movie", mediaGuid = "cut"), videoTracks = emptyList(),
        audioTracks = listOf(thd, en, thd.copy(guid = "zh-thd", language = "chi", isDefault = false),
            cn, side.copy(guid = "zh-ac3", language = "chi"), side),
        subtitleTracks = emptyList(), streamInfo = StreamInfo(),
        target = StreamTarget("file:///movie.mkv", emptyMap(), false, 0, "movie.mkv"),
        episodes = emptyList(), currentIndex = 0, format = VideoFormat.MONO_2D, sourceIndex = 0, title = "movie",
        subtitle = "", startPositionSec = 0, durationSec = 9300, skipStartSec = null, skipEndSec = null,
    )
    private val actual = listOf(0, 2, 1, 3, 5, 4).mapIndexed { i, j ->
        val stream = plan.audioTracks[j]
        AudioTrack("local-audio-$i", "", if (stream.language == "eng") "en" else "zh",
            stream.codecName.uppercase(), stream.channels, sampleRate = 48000)
    }

    @Test fun actualCallbackControlsLayoutAcrossReorderedTracksAndTwoDefaults() {
        val menu = playableAudioTracks(plan.audioTracks, actual)
        assertEquals(listOf("en-thd", "zh-thd", "en-dts", "zh-dts", "en-ac3", "zh-ac3"), menu.map { it.guid })
        for (i in menu.indices) {
            assertEquals(if (i < 4) "7.1" else "5.1(side)", plan.confirmedSurroundLayout(actual, i, menu[i].guid))
        }
        assertNull(plan.confirmedSurroundLayout(actual, 2, thd.guid))
        assertNull(plan.confirmedSurroundLayout(actual, -1, en.guid))
        val online = plan.copy(target = plan.target.copy(url = "https://example.invalid/movie.mkv"))
        assertEquals("7.1", online.confirmedSurroundLayout(actual, 2, en.guid))
        assertNull(online.copy(isTranscoding = true).confirmedSurroundLayout(actual, 2, en.guid))
        assertNull(online.copy(target = online.target.copy(isHls = true)).confirmedSurroundLayout(actual, 2, en.guid))
    }

    @Test fun trueHdBedRequiresMatchingCodecLanguageAndLayoutAfterSwitching() {
        val labeled = plan.copy(audioTracks = plan.audioTracks.map {
            if (it.guid == thd.guid) it.copy(codecName = "Dolby TrueHD / Atmos") else it
        })
        assertEquals("7.1", labeled.confirmedSurroundLayout(actual, 0, thd.guid))
        assertNull(labeled.confirmedSurroundLayout(actual, 1, thd.guid))
        assertNull(labeled.confirmedSurroundLayout(actual, 2, thd.guid))
        assertNull(labeled.confirmedSurroundLayout(actual, 0, en.guid))
        assertEquals("7.1", labeled.confirmedSurroundLayout(actual, 2, en.guid))
        assertNull(plan.copy(audioTracks = listOf(thd.copy(layout = "7.1(wide)")))
            .confirmedSurroundLayout(actual, 0, thd.guid))
    }

    @Test fun neverGuessFromOrderOrChannelCount() {
        fun resolve(vararg sources: AudioTrack) =
            plan.copy(audioTracks = sources.toList()).confirmedSurroundLayout(actual, 2, en.guid)
        assertEquals("7.1", resolve(en.copy(codecName = "DTS-HD MA")))
        assertNull(resolve(en, en.copy(guid = "commentary", title = "Director")))
        assertNull(resolve(en, en.copy(language = "de")))
        assertNull(plan.confirmedSurroundLayout(actual + actual[2].copy(guid = "local-audio-6"), 2, en.guid))
        for (track in listOf(
            en.copy(mediaGuid = "unrelated"), en.copy(layout = ""), en.copy(layout = "5.1.2"),
            en.copy(layout = "7.1(wide)"), en.copy(layout = "5.1(side)"), en.copy(channels = 6),
            en.copy(codecName = "truehd"), en.copy(language = "und"), en.copy(sampleRate = 44100),
        )) assertNull(resolve(track))
    }

    @Test fun bothHallsSharePreferenceAndWindowNeverRetainsAnActiveStatus() {
        val online = plan.copy(target = plan.target.copy(url = "https://example.invalid/movie.mkv"))
        val window = PlayerUiState(plan = online)
        assertTrue(window.virtualSurroundAuto)
        assertFalse(window.inSurroundCinema)
        for (room in CinemaRoom.entries) {
            val hall = window.copy(cinema = window.cinema.copy(room = room)).withCinemaMode(true)
            assertTrue(hall.inSurroundCinema)
            assertEquals("已启用 · 7.1", hall.surroundStatus("已启用 · 7.1"))
            for (source in listOf(plan, online.copy(isTranscoding = true), online.copy(target = online.target.copy(isHls = true)))) {
                assertEquals("未启用 · 当前播放方式不支持", hall.copy(plan = source).surroundStatus("已启用 · 7.1"))
            }
            assertEquals("未启用 · 当前为窗口播放", hall.withCinemaMode(false).surroundStatus("已启用 · 7.1"))
            val disabled = hall.copy(virtualSurroundAuto = false).withCinemaMode(false).withCinemaMode(true)
            assertEquals("已关闭", disabled.surroundStatus("已启用 · 7.1"))
            val legacy = hall.copy(playbackAudio = PlaybackAudioInfo("DTS", 8, 2), audioDecoderName = "ffmpeg-dca")
            assertEquals("未启用 · 当前使用兼容解码", legacy.surroundStatus("7.1 已生效"))
            assertEquals("7.1 已生效", legacy.copy(audioDecoderName = "ffmpeg-dca-guarded").surroundStatus("7.1 已生效"))
            val stereo = hall.copy(playbackAudio = PlaybackAudioInfo("AAC", 2, 2))
            assertEquals("未启用 · 实收双声道", stereo.surroundStatus("已启用 · 7.1"))
            for (format in listOf(VideoFormat.MV_HEVC_3D, VideoFormat.VR180_2D)) {
                val direct = hall.copy(formatSelection = format)
                assertFalse(direct.inSurroundCinema)
                assertEquals("未启用 · 当前播放方式不支持", direct.surroundStatus("已启用 · 7.1"))
            }
        }
    }
}

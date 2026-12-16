package com.yingqiao.bridge

import com.yingqiao.bridge.domain.model.AudioTrack
import com.yingqiao.bridge.domain.model.SubtitleTrack
import com.yingqiao.bridge.ui.player.stereo2d3d.EmbeddedSubtitleRequest
import com.yingqiao.bridge.ui.player.stereo2d3d.LOCAL_AUDIO_GUID_PREFIX
import com.yingqiao.bridge.ui.player.stereo2d3d.matchAudioTrack
import com.yingqiao.bridge.ui.player.stereo2d3d.playableAudioTracks
import com.yingqiao.bridge.ui.player.audioDescription
import com.yingqiao.bridge.ui.player.trackTitle
import org.junit.Assert.*
import org.junit.Test

class PlaybackTracksTest {
    private val embedded = listOf(
        SubtitleTrack("a", "", "ja", "application/pgs"),
        SubtitleTrack("b", "", "en", "application/x-subrip"),
        SubtitleTrack("c", "", "en", "application/pgs"),
        SubtitleTrack("d", "Simplified Chinese", "zh", "application/pgs"),
        SubtitleTrack("e", "Alternate", "en", "application/pgs"),
        SubtitleTrack("f", "Alternate", "en", "application/x-subrip"),
    )

    @Test fun reorderedEnglishChineseAndJapaneseUseLanguageThenNameAndOriginalFormat() {
        fun pick(i: Int, lang: String, title: String, kind: String) =
            EmbeddedSubtitleRequest(true, i, lang, title, kind).match(embedded)
        assertEquals(2, pick(0, "eng", "eng", "sup"))
        assertEquals(3, pick(1, "chi", "Simplified Chinese", "sup"))
        assertEquals(1, pick(2, "eng", "eng", "srt"))
        assertEquals(5, pick(3, "eng", "Alternate", "srt"))
        assertEquals(4, pick(4, "eng", "Alternate", "sup"))
        assertEquals(0, pick(5, "jpn", "jpn", "sup"))
        assertEquals("简体中文", trackTitle("Simplified Chinese", "chi", "字幕"))
    }

    @Test fun unsupportedOrMissingLanguageCannotSilentlySelectAnotherDub() {
        val request = EmbeddedSubtitleRequest(true, 0, "jpN", "", "sup", true)
        assertNull(request.match(embedded.mapIndexed { i, t -> if (i == 0) null else t }))
        assertNull(request.match(emptyList()))
        assertEquals(1, request.match(listOf(null, SubtitleTrack("en", "", "und", "sup"))))
    }

    private fun actual(i: Int, name: String, lang: String, codec: String, channels: Int) =
        AudioTrack("$LOCAL_AUDIO_GUID_PREFIX$i", name, lang, codec, channels)

    @Test fun directSwitchUsesSupportedStreamIdAndPreservesGaps() {
        val list = listOf(null, actual(1, "", "ja", "DTS", 6), actual(2, "Extra", "ja", "DTS", 6))
        val track = AudioTrack("nas-id", "Extra", "jpn", "dts", 6)
        assertEquals(2, matchAudioTrack(list, 0, track))
        assertEquals(1, matchAudioTrack(list, 0, list[1]!!))
        assertNull(matchAudioTrack(list, 0, track.copy(language = "en")))
        assertNull(matchAudioTrack(list, 0, actual(0, "", "ja", "DTS", 6)))
    }

    @Test fun isoAliasesDoNotRepeatInTrackNames() {
        assertEquals("日语", trackTitle("jpn", "ja", "音轨 1"))
        assertEquals("中文", trackTitle("chi", "zh-Hans", "音轨 2"))
        assertEquals("英语  ·  Voice-over", trackTitle("Voice-over", "en", "音轨 3"))
    }

    @Test fun differentMixesOfOneLanguageAreDistinct() {
        val streams = listOf(actual(0, "", "zh", "DTS-HD", 8), actual(1, "", "zh", "AAC", 2),
            actual(2, "", "zh", "EAC3", 6), actual(3, "", "zh", "AC3", 6))
        val track = AudioTrack("abc", "chi", "chi", "ac3", 6)
        assertEquals(3, matchAudioTrack(streams, 0, track))
        assertEquals(2, matchAudioTrack(streams, 0, track.copy(codecName = "eac3")))
        assertEquals(0, matchAudioTrack(streams, 3, track.copy(channels = 8, codecName = "dts-hd")))
    }

    @Test fun reorderedMenuKeepsServerIdsAndDefaultsWhenActiveTrackChanges() {
        val server = listOf(AudioTrack("main", "jpn", "jpn", "dts", 6, isDefault = true),
            AudioTrack("second", "Commentary", "jpn", "dts", 6))
        val live = listOf(actual(0, "Commentary", "ja", "DTS", 6), actual(1, "", "ja", "DTS", 6),
            actual(3, "", "zh", "AAC", 2))
        val menu = playableAudioTracks(server, live)
        assertEquals(listOf("second", "main", live.last().guid), menu.map { it.guid })
        assertFalse(menu.first().isDefault)
        assertTrue(menu[1].isDefault)
        assertEquals("AAC  ·  立体声", audioDescription(menu.last()))
        assertTrue(audioDescription(menu.first().copy(layout = "5.1(side)")).contains("5.1 声道"))
    }
}

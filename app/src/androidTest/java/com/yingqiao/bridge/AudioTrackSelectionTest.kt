package com.yingqiao.bridge

import com.yingqiao.bridge.domain.model.AudioTrack
import com.yingqiao.bridge.ui.player.stereo2d3d.matchAudioTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AudioTrackSelectionTest {
    private fun track(channels: Int, language: String = "en") =
        AudioTrack("decoded", "", language, channels = channels)

    private val stereo = AudioTrack("a", "", "eng", channels = 2)

    @Test fun sameLanguageTracksRespectChannelsAndManualIndex() {
        val formats = listOf(track(6), track(2), track(6))
        assertEquals(1, matchAudioTrack(formats, 0, stereo))
        assertEquals(2, matchAudioTrack(formats, 2, stereo.copy(channels = 6)))
    }

    @Test fun unsupportedEntriesDoNotShiftIndices() {
        assertEquals(2, matchAudioTrack(listOf(null, track(2), track(2)), 2, stereo))
        assertNull(matchAudioTrack(listOf(null), 0, stereo))
    }

    @Test fun normalizedLanguageIdentifiesReorderedTracks() {
        assertEquals(1, matchAudioTrack(listOf(track(2, "fr"), track(2)), 0, stereo))
    }
}

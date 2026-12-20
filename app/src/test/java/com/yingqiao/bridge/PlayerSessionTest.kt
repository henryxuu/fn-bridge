package com.yingqiao.bridge

import com.yingqiao.bridge.domain.model.AudioTrack
import com.yingqiao.bridge.domain.usecase.SubtitleParser
import com.yingqiao.bridge.ui.player.PlaybackIntent
import com.yingqiao.bridge.ui.player.PlaybackSeek
import com.yingqiao.bridge.ui.player.audioDescription
import com.yingqiao.bridge.domain.usecase.playbackStartMs
import com.yingqiao.bridge.ui.player.trackTitle
import com.yingqiao.bridge.ui.player.useSpatialCaptions
import org.junit.Assert.*
import org.junit.Test

class PlayerSessionTest {
    @Test fun temporaryInterruptionResumesOnlyOnce() {
        val session = PlaybackIntent()
        session.open(replacing = false)
        assertTrue(session.shouldPlay)
        session.background()
        session.background()
        assertFalse(session.shouldPlay)
        assertTrue(session.foreground())
        assertTrue(session.shouldPlay)
        assertFalse(session.foreground())
    }

    @Test fun pauseSurvivesTrackChangeAndHeadsetRemoval() {
        val session = PlaybackIntent()
        session.open(false)
        session.pause()
        session.background()
        session.open(true)
        assertFalse(session.foreground())
        assertFalse(session.shouldPlay)
        session.play()
        assertTrue(session.shouldPlay)
        session.open(true)
        assertTrue(session.shouldPlay)
    }

    @Test fun preparingWhileInBackgroundDoesNotStartAudio() {
        val session = PlaybackIntent()
        session.background()
        session.open(false)
        assertFalse(session.shouldPlay)
        session.pause()
        assertFalse(session.foreground())
        session.open(false)
        assertTrue(session.shouldPlay)
        session.background()
        session.reset()
        assertFalse(session.foreground())
        assertFalse(session.shouldPlay)
    }

    @Test fun reopenKeepsMillisecondPositionEvenDuringEndCredits() {
        assertEquals(7_198_123L, playbackStartMs(7_198_123L, 7200, true))
        assertEquals(7_198_123L, playbackStartMs(7_198_123L, 7200, false))
        assertEquals(6_960_000L, playbackStartMs(116 * 60_000L, 7200, false))
        assertEquals(0L, playbackStartMs(7_200_000L, 7200, false))
        assertEquals(7_199_500L, playbackStartMs(Long.MAX_VALUE, 7200, true))
        assertEquals(0L, playbackStartMs(-100L, 7200, true))
        assertEquals(52_015L, playbackStartMs(52_015L, 0, false))
        assertEquals(4_000L, playbackStartMs(4_000L, 12, false))
    }

    @Test fun fastForwardThenBackRejectsOutOfOrderCompletions() {
        val seek = PlaybackSeek()
        val first = seek.begin(300_000L, 10)
        val last = seek.begin(90_450L, 50)
        assertFalse(seek.complete(first))
        assertEquals(90_450L, seek.position(300_000L, 90))
        assertTrue(seek.pending)
        assertTrue(seek.complete(last))
        assertFalse(seek.pending)
        assertFalse(seek.complete(last))
        assertEquals(90_468L, seek.position(90_468L, 115))
    }

    @Test fun unfinishedSeekCannotMaskRealDecoderForever() {
        val seek = PlaybackSeek()
        val request = seek.begin(380_000, 55)
        assertEquals(380_000L, seek.position(374_000L, 5054))
        assertEquals(374_000L, seek.position(374_000L, 5055))
        assertFalse(seek.complete(request))
        val next = seek.begin(98_000, 5100)
        seek.reset()
        assertFalse(seek.complete(next))
    }

    @Test fun seekingToZeroIgnoresUnknownPositionUntilDecoderArrives() {
        val seek = PlaybackSeek()
        seek.begin(0, 100)
        assertEquals(0L, seek.position(-1, 120))
        assertTrue(seek.pending)
        assertEquals(0L, seek.position(71_000, 155))
        assertEquals(40L, seek.position(40, 160))
        assertFalse(seek.pending)
    }

    @Test fun captionsUseSingleSurfaceAcrossWindowAndCinema() {
        assertFalse(useSpatialCaptions(directVr = false, nativeStereo = false, hasGpu = true))
        assertTrue(useSpatialCaptions(directVr = true, nativeStereo = false, hasGpu = true))
        assertTrue(useSpatialCaptions(directVr = false, nativeStereo = true, hasGpu = true))
        assertTrue(useSpatialCaptions(directVr = false, nativeStereo = false, hasGpu = false))
    }

    @Test fun subtitleLookupIsIndependentOfSeekOrderAtTwoHours() {
        val srt = SubtitleParser.parse(("1\n00:00:01,000 --> 00:00:03,000\n开头\n\n" +
            "2\n02:00:00,030 --> 02:00:00,730\n第二小时\n\n").toByteArray())
        for (time in listOf(7_200_030L, 7_200_729L, 1000L, 7_200_130L, 7_200_030L)) {
            assertEquals(if (time == 1000L) "开头" else "第二小时", SubtitleParser.cueAt(srt, time))
        }
        assertEquals("", SubtitleParser.cueAt(srt, 7_200_029))
        assertEquals("", SubtitleParser.cueAt(srt, 7_200_730))
    }

    @Test fun adjacentWebVttSegmentsDoNotDuplicateBilingualText() {
        val a = SubtitleParser.parse("WEBVTT\n\n00:00:02.000 --> 00:00:05.000\n你好\n\n".toByteArray())
        val b = SubtitleParser.parse("WEBVTT\n\n00:00:02.001 --> 00:00:04.999\nHello\n\n".toByteArray())
        assertEquals("你好\nHello", SubtitleParser.cueAt(a, 3000L, a, b))
        assertEquals("", SubtitleParser.cueAt(a, 5000L, a, b))
    }

    @Test fun languageCodecAndFallbackLabelsDoNotDuplicate() {
        assertEquals("中文", trackTitle("", "zh-Hans", "字幕 1"))
        assertEquals("日语", trackTitle("JPN", "jpn", "音轨 2"))
        assertEquals("粤语配音", trackTitle(" 粤语配音 ", "yue", "音轨 3"))
        assertEquals("音轨 4", trackTitle("", "und", "音轨 4"))
        val track = AudioTrack("1", "", "zh", "eac3", 6, isDefault = true)
        assertEquals("EAC3  ·  6 声道  ·  默认", audioDescription(track))
        assertEquals("", audioDescription(AudioTrack("2", "")))
    }
}

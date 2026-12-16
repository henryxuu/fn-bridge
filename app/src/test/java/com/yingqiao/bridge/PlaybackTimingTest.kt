package com.yingqiao.bridge

import com.yingqiao.bridge.domain.model.SubtitleSettings
import com.yingqiao.bridge.domain.model.SubtitleTrack
import com.yingqiao.bridge.ui.player.WindowSeekGesture
import com.yingqiao.bridge.ui.player.findSubtitlePlaylistUrl
import com.yingqiao.bridge.ui.player.parseSubtitleSegments
import org.junit.Assert.*
import org.junit.Test

class PlaybackTimingTest {
    @Test fun twoHourPlaylistHasNoCumulativeRoundingError() {
        val playlist = buildString {
            repeat(3600) { append("#EXTINF:2.000750,\nsub-$it.vtt\n") }
        }
        val parts = parseSubtitleSegments(playlist, "https://example.invalid/film/sub.m3u8")
        assertEquals(3600, parts.size)
        assertEquals(7_202_700L, parts.sumOf { it.durationMs })
        assertEquals(3_601_350L, parts[1800].startMs)
        assertTrue(parts.zipWithNext().all { (a, b) -> a.startMs + a.durationMs == b.startMs })
        assertEquals("https://example.invalid/film/sub-1800.vtt", parts[1800].url)
    }

    @Test fun invalidHlsDurationDoesNotDuplicateOrPoisonTimestamps() {
        val playlist = "#EXTM3U\nno-duration.vtt\n#EXTINF:NaN,\ncorrupt.vtt\n" +
            "#EXTINF:-1,\njunk.vtt\n#EXTINF:1.250,\n# comment\nvalid.vtt\n"
        val parts = parseSubtitleSegments(playlist, "https://example.invalid/sub.m3u8")
        assertEquals(1250L, parts.single().durationMs)
        assertEquals(0L, parts.single().startMs)
    }

    @Test fun selectedHlsLanguageWinsOverFirstOrDefaultRendition() {
        val master = "#EXT-X-MEDIA:TYPE=SUBTITLES,DEFAULT=YES,LANGUAGE=\"en\",URI=\"en.m3u8\"\n" +
            "#EXT-X-MEDIA:TYPE=AUDIO,LANGUAGE=\"zh\",URI=\"audio.m3u8\"\n" +
            "#EXT-X-MEDIA:TYPE=SUBTITLES,LANGUAGE=\"zh-Hans\",NAME=\"简体,中文\",URI=\"zh.m3u8\""
        val base = "https://example.invalid/film/main.m3u8"
        assertEquals("https://example.invalid/film/zh.m3u8",
            findSubtitlePlaylistUrl(master, base, SubtitleTrack("sub", "", "chi")))
        assertEquals("https://example.invalid/film/en.m3u8", findSubtitlePlaylistUrl(master, base, null))
    }

    @Test fun subtitleOffsetIsAppliedOnceInBothClockUnits() {
        for (offset in listOf(-10_000, -100, 0, 100, 10_000)) {
            val settings = SubtitleSettings(delayMs = offset)
            for (time in listOf(0L, 7_000_452L, 1_050L, 7_200_000L)) {
                assertEquals(time - offset, settings.cueTimeMs(time))
                assertEquals((time - offset) * 1000, settings.cueTimeUs(time * 1000))
            }
        }
    }

    @Test fun nearHandlePinchIgnoresJitterThenMovesBySeconds() {
        val drag = WindowSeekGesture(3_600_000, 7_200_000, 720f, 370f)
        assertTrue(drag.handle)
        assertEquals(3_600_000L, drag.preview(367f))
        assertEquals(3_600_000L, drag.preview(372f))
        assertEquals(3_605_000L, drag.preview(383f))
        assertEquals(3_595_000L, drag.preview(357f))
        assertEquals(4_600_000L, drag.preview(470f))
        val series = (0..740).map { drag.preview(it.toFloat()) }
        assertTrue(series.zipWithNext().all { (a, b) -> a <= b })
        assertEquals(0L, series.first())
        assertEquals(7_200_000L, series.last())
    }

    @Test fun deliberateTapAwayFromHandleUsesFullTimeline() {
        val tap = WindowSeekGesture(12_000, 7_200_000, 800f, 400f)
        assertFalse(tap.handle)
        assertEquals(3_600_000L, tap.preview(402f))
        assertEquals(5_400_000L, tap.preview(600f))
        assertEquals(0L, tap.preview(-2f))
        assertEquals(7_200_000L, tap.preview(810f))
    }
}

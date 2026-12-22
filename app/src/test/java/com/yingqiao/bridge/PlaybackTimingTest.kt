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

    @Test fun handleMatchesHoverAreaAndNeverAccelerates() {
        for (offset in listOf(-32f, -25f, 0f, 25f, 32f)) {
            val start = 360f + offset
            val drag = WindowSeekGesture(3_600_000, 7_200_000, 720f, start, 100L)
            assertEquals(3_600_000L, drag.fineAnchorMs)
            assertNull(drag.remainingMs(101L))
            drag.move(start + 3, 150)
            assertNull(drag.commit(7_200_000))
            for (dp in listOf(-120, -10, 10, 30, 90, 240)) {
                drag.move(start + dp, 1000L + dp)
                assertEquals(3_600_000L + dp * 100, drag.targetMs)
            }
            drag.move(start, 2000L)
            assertNull(drag.commit(7_200_000))
        }
    }

    @Test fun deliberateTapAndQuickDragUseFullTimeline() {
        val tap = WindowSeekGesture(12_000, 7_200_000, 800f, 400f, 0)
        assertNull(tap.fineAnchorMs)
        tap.move(402f, 50)
        assertEquals(3_600_000L, tap.commit(7_200_000))
        tap.move(600f, 100)
        assertEquals(5_400_000L, tap.targetMs)
        tap.move(-2f, 150)
        assertEquals(0L, tap.targetMs)
        tap.move(799f, 160)
        tap.move(800f, 170)
        assertEquals(7_200_000L, tap.targetMs)
        assertEquals(7_190_000L, tap.commit(7_190_000))
    }

    @Test fun stationaryPinchLocksAt300msAndDoesNotJumpOrUnlock() {
        val drag = WindowSeekGesture(0, 9_326_000, 500f, 80f, 100)
        drag.move(250f, 350)
        drag.move(252f, 450)
        assertEquals(1L, drag.remainingMs(649))
        drag.lockIfReady(649)
        assertNull(drag.fineAnchorMs)
        drag.lockIfReady(650)
        assertEquals(4_663_000L, drag.fineAnchorMs)
        assertEquals(4_663_000L, drag.targetMs)
        drag.move(262f, 700)
        assertEquals(4_664_000L, drag.targetMs)
        drag.move(102f, 900)
        assertEquals(4_648_000L, drag.commit(9_326_000))
        assertNull(drag.remainingMs(1200))
    }

    @Test fun fastPassOverHandleAndSlowContinuousTravelDoNotLock() {
        val drag = WindowSeekGesture(3_600_000, 7_200_000, 720f, 100f, 0)
        drag.move(360f, 80L)
        for (i in 1..60) {
            drag.move(360f + i, 80L + i * 50L)
            assertNull(drag.fineAnchorMs)
        }
        assertEquals(4_200_000L, drag.commit(7_200_000))
    }

    @Test fun firstMotionAfterDwellWinsTimerRaceForAllDuneCuePoints() {
        for (sec in listOf(3534, 3814, 4750, 4860, 7088, 7327)) {
            val duration = 9_326_000L
            val drag = WindowSeekGesture(0L, duration, 500f, 50f, 0L)
            drag.move((sec - 3) * 500f / 9326, 90L)
            val target = sec * 1000L
            assertEquals(target - 3000, drag.targetMs)
            drag.move((sec - 3) * 500f / 9326 + 30, 390L)
            assertEquals(target, drag.commit(duration))
        }
    }

    @Test fun shortClipNeverSpeedsUpAndFineMovementClampsAtBothEnds() {
        val clip = WindowSeekGesture(10_000, 20_000, 500f, 250f, 0L)
        clip.move(260f, 40L)
        assertEquals(10_400L, clip.targetMs)
        clip.move(-10f, 100L)
        assertEquals(0L, clip.targetMs)
        clip.move(510f, 200L)
        assertEquals(20_000L, clip.targetMs)
    }
}

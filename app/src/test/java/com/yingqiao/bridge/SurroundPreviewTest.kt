package com.yingqiao.bridge

import com.yingqiao.bridge.ui.player.stereo2d3d.SurroundPreview
import com.yingqiao.bridge.ui.player.stereo2d3d.SurroundPreview.Route
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class SurroundPreviewTest {
    private val original = SurroundPreview.presentation
    private val output = SurroundPreview.Output()
    private lateinit var session: SurroundPreview.Session
    private val speaker = "7.1 已生效 · 自带扬声器"
    private val headphones = "7.1 已生效 · 蓝牙耳机"
    private val status get() = SurroundPreview.status.value

    @Before fun start() {
        SurroundPreview.setPresentation(true, true, "7.1")
        session = SurroundPreview.begin(output)
        output.playback(true)
        session.map = 1
        session.route = Route.SPEAKER
        SurroundPreview.publish(session, SurroundPreview.presentation, speaker)
        assertEquals(speaker, status)
    }

    @After fun finish() {
        SurroundPreview.end(session)
        SurroundPreview.setPresentation(original.cinema, original.enabled, original.layout)
    }

    @Test fun pauseAndResumeRequireFreshOutputEvenIfTheDecoderAndLayoutAreUnchanged() {
        val before = SurroundPreview.presentation
        output.playback(false)
        assertEquals("待确认 · 等待实际输出", status)
        val paused = SurroundPreview.presentation
        SurroundPreview.publish(session, before, speaker)
        SurroundPreview.publish(session, paused, speaker)
        assertFalse(status.contains("已生效"))
        output.playback(true)
        val resumed = SurroundPreview.presentation
        assertEquals(before, resumed)
        assertNotSame(before, resumed)
        assertNotSame(paused, resumed)
        SurroundPreview.publish(session, before, speaker)
        SurroundPreview.publish(session, paused, speaker)
        assertFalse(status.contains("已生效"))
        session.route = Route.HEADPHONES
        SurroundPreview.publish(session, resumed, headphones)
        assertEquals(headphones, status)
    }

    @Test fun flushWithdrawsOldResultImmediatelyWithoutWaitingForAnyNewInput() {
        val before = SurroundPreview.presentation
        output.flushed()
        assertEquals("未启用 · 等待核实解码布局", status)
        SurroundPreview.publish(session, before, speaker)
        assertFalse(status.contains("已生效"))
        assertTrue(SurroundPreview.isDecoding())
        SurroundPreview.publish(session, SurroundPreview.presentation, "未启用 · 输出未确认")
        assertEquals("未启用 · 输出未确认", status)
    }

    @Test fun waitingForTrueHdSyncClearsEvidenceOnlyOnceAndPreservesCounters() {
        session.frames = 4_800
        session.virtual = 3
        val before = SurroundPreview.presentation
        SurroundPreview.awaitingPcm(session)
        val waiting = SurroundPreview.presentation
        assertEquals(0, session.map)
        assertEquals(Route.UNKNOWN, session.route)
        assertEquals(4_800L, session.frames)
        assertEquals(3L, session.virtual)
        SurroundPreview.awaitingPcm(session)
        assertSame(waiting, SurroundPreview.presentation)
        SurroundPreview.publish(session, before, speaker)
        assertFalse(status.contains("已生效"))
        session.map = 1
        session.route = Route.SPEAKER
        SurroundPreview.publish(session, waiting, speaker)
        assertEquals(speaker, status)
    }

    @Test fun lateDecoderResetCannotClearNewDecoderOnTheSameOutput() {
        val old = session
        session = SurroundPreview.begin(output)
        val current = SurroundPreview.presentation
        SurroundPreview.publish(session, current, "未启用 · 仅保留 DTS 核心")
        SurroundPreview.awaitingPcm(old)
        SurroundPreview.publish(old, current, speaker)
        SurroundPreview.end(old)
        assertSame(current, SurroundPreview.presentation)
        assertEquals("未启用 · 仅保留 DTS 核心", status)
    }

    @Test fun staleRendererCannotInvalidateAnotherOutputStartedBeforeDecoderCreation() {
        val next = SurroundPreview.Output()
        next.playback(true)
        session = SurroundPreview.begin(next)
        val current = SurroundPreview.presentation
        session.map = 1
        session.route = Route.HEADPHONES
        SurroundPreview.publish(session, current, headphones)
        output.playback(false)
        output.flushed()
        assertSame(current, SurroundPreview.presentation)
        assertEquals(headphones, status)
    }

    @Test fun disabledChoiceWinsAcrossPausesFlushesAndResynchronization() {
        val enabled = SurroundPreview.presentation
        SurroundPreview.setPresentation(true, false, "7.1")
        output.playback(false)
        output.flushed()
        SurroundPreview.awaitingPcm(session)
        output.playback(true)
        SurroundPreview.publish(session, enabled, speaker)
        assertEquals("已关闭", status)
        SurroundPreview.setPresentation(true, true, "7.1")
        SurroundPreview.publish(session, enabled, speaker)
        assertFalse(status.contains("已生效"))
    }
}

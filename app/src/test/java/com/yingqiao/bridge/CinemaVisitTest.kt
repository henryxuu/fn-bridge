package com.yingqiao.bridge

import com.pico.spatial.ui.platform.SpatialContainerRecenterListener
import com.pico.spatial.ui.platform.SpatialContainerRecenterManager
import com.yingqiao.bridge.ui.player.CinemaDock
import com.yingqiao.bridge.ui.player.CinemaHintTrigger
import com.yingqiao.bridge.ui.player.CinemaPose
import com.yingqiao.bridge.ui.player.CinemaVisit
import com.yingqiao.bridge.ui.player.StableHead
import org.junit.Assert.*
import org.junit.Test

class CinemaVisitTest {
    private val seated = CinemaPose(0f, 1.2f, 0f, .15f)
    private val lying = seated.copy(y = .6f, pitch = 1.57f)

    private class Manager : SpatialContainerRecenterManager {
        private val listeners = mutableSetOf<SpatialContainerRecenterListener>()
        override fun register(listener: SpatialContainerRecenterListener) { assertTrue(listeners.add(listener)) }
        override fun unregister(listener: SpatialContainerRecenterListener) { assertTrue(listeners.remove(listener)) }
        fun recenter() = listeners.forEach { it.onRecenter() }
    }

    @Test fun initialPlacementStaysLevelAndOnlyTheLatestSystemCallbackCanRepositionIt() {
        val visit = CinemaVisit(4)
        val manager = Manager()
        val unsubscribe = visit.subscribe(manager)
        val open = visit.request(4)
        assertEquals(0L, visit.settleMs(open))
        assertEquals(lying.level, visit.finish(open, lying))
        manager.recenter()
        val first = visit.request(4)
        manager.recenter()
        val latest = visit.request(4)
        assertNull(visit.finish(first, seated))
        assertEquals(lying.level, visit.eye)
        assertTrue(visit.settleMs(latest) > 800)
        assertEquals(lying, visit.finish(latest, lying))
        unsubscribe()
        manager.recenter()
        assertEquals(latest, visit.request(4))
        assertFalse(visit.needsPlacement(latest))
    }

    @Test fun systemRecenterDuringOpeningSupersedesTheFirstLevelPlacement() {
        val visit = CinemaVisit(0)
        val manager = Manager()
        val unsubscribe = visit.subscribe(manager)
        val opening = visit.request(0)
        manager.recenter()
        assertNull(visit.finish(opening, seated))
        assertNull(visit.failed)
        assertNull(visit.eye)
        assertEquals(lying, visit.finish(visit.request(0), lying))
        unsubscribe()
    }

    @Test fun episodeAndSourceRebuildsIgnoreMenuGazeAndKeepTheChosenSideUntilExit() {
        val visit = CinemaVisit(0)
        visit.finish(visit.request(0), seated)
        val app = visit.request(1)
        assertTrue(visit.needsPlacement(app))
        assertEquals(lying, visit.finish(app, lying))
        visit.left = true
        repeat(3) {
            val rebuilt = visit.request(1)
            assertFalse(visit.needsPlacement(rebuilt))
            assertNull(visit.finish(rebuilt, seated))
            assertSame(lying, visit.eye)
            assertTrue(visit.left)
        }
        val sittingUp = seated.copy(pitch = .09f)
        assertEquals(seated, visit.finish(visit.request(2), sittingUp))
        val next = CinemaVisit(2)
        assertNull(next.eye)
        assertFalse(next.left)
        assertEquals(lying.level, next.finish(next.request(2), lying))
    }

    @Test fun calibrationDuringLoadingIsPendingAndFailureDoesNotResampleOnRebuild() {
        val visit = CinemaVisit(0)
        val manager = Manager()
        val unsubscribe = visit.subscribe(manager)
        visit.finish(visit.request(0), seated)
        manager.recenter()
        val pending = visit.request(0)
        assertTrue(visit.needsPlacement(pending))
        assertEquals(seated, visit.eye)
        assertNull(visit.finish(pending, null))
        assertFalse(visit.needsPlacement(visit.request(0)))
        assertEquals(seated, visit.eye)
        manager.recenter()
        assertEquals(lying, visit.finish(visit.request(0), lying))
        unsubscribe()
    }

    @Test fun stableTailRejectsOldReferenceMissingSamplesLongGapsAndSlowPitchSweeps() {
        val samples = StableHead(1000)
        for (ms in 0L..980L step 20) assertNull(samples.accept(ms, seated))
        for (ms in 1000L..1100L step 20) assertNull(samples.accept(ms, lying))
        assertNull(samples.accept(1120, null))
        assertNull(samples.accept(1140, lying))
        assertNull(samples.accept(1500, lying))
        for (ms in 1520L..1900L step 20) {
            assertNull(samples.accept(ms, lying.copy(pitch = 1.57f - (ms - 1500) * .001f)))
        }
        for (ms in 1920L..2020L step 20) assertNull(samples.accept(ms, lying))
        assertEquals(lying, samples.accept(2040, lying))
    }

    @Test fun readingCaptionsUsingEitherDockAndShortGlancesDoNotPrompt() {
        for (eye in listOf(seated, seated.copy(pitch = .87f), lying)) {
            for (look in listOf(eye.copy(pitch = eye.pitch - .32f), CinemaDock.place(eye, false),
                    CinemaDock.place(eye, true), eye.turnLocal(.63f))) {
                val trigger = CinemaHintTrigger()
                for (ms in 0L..5000L step 200) assertFalse(trigger.ready(ms, look, eye))
            }
        }
        val trigger = CinemaHintTrigger()
        for (ms in 0L..1300L step 100) assertFalse(trigger.ready(ms, lying, seated))
        assertFalse(trigger.ready(1400, seated, seated))
        assertFalse(trigger.ready(1500, lying, seated))
        assertFalse(trigger.ready(1600, null, seated))
        assertFalse(trigger.ready(1700, lying, seated))
        assertFalse(trigger.ready(5500, lying, seated))
        assertFalse(trigger.ready(5700, lying.copy(pitch = 1f), seated))
    }

    @Test fun sustainedOffScreenViewCanSuggestRecenterInBothDirectionsWithoutMovingTheEye() {
        for (head in listOf(lying, seated.copy(pitch = .78f), seated)) {
            val eye = if (head == seated) lying else seated
            val visit = CinemaVisit(0)
            visit.finish(visit.request(1), eye)
            val trigger = CinemaHintTrigger()
            for (ms in 0L..1300L step 100) assertFalse(trigger.ready(ms, head, eye))
            assertFalse(trigger.ready(1399, head, eye))
            assertTrue(trigger.ready(1400, head, eye))
            assertEquals(eye, visit.eye)
            assertFalse(trigger.offScreen(eye, eye))
        }
    }

    @Test fun lookingSidewaysOrDownDoesNotUseTheFirstUpwardHint() {
        val trigger = CinemaHintTrigger()
        for (head in listOf(seated.copy(yaw = 1.8f), seated.copy(pitch = -.88f), seated.copy(pitch = .4f))) {
            for (ms in 0L..3000L step 100) assertFalse(trigger.ready(ms, head, seated))
        }
        val raised = seated.copy(pitch = .26f)
        for (ms in 0L..1300L step 100) {
            assertFalse(trigger.ready(ms, lying.copy(pitch = 1.35f + ms * .00014f), raised))
        }
        assertTrue(trigger.ready(1400L, lying, raised))
    }

    @Test fun interruptedOrSweepingGazeMustSettleAgain() {
        val trigger = CinemaHintTrigger()
        for (ms in 0L..1400L step 100) {
            assertFalse(trigger.ready(ms, seated.copy(pitch = .6f + ms * .00065f), seated))
        }
        for (ms in 2000L..3200L step 100) assertFalse(trigger.ready(ms, lying, seated))
        assertFalse(trigger.ready(3300, null, seated))
        for (ms in 3400L..4700L step 100) assertFalse(trigger.ready(ms, lying, seated))
        assertTrue(trigger.ready(4800L, lying, seated))
    }

    @Test fun firstThreeDisplaysAreSharedAcrossVisitsAndNeverRepeatedOnRebuild() {
        repeat(3) { count ->
            val visit = CinemaVisit(0)
            assertTrue(visit.canSuggestRecenter(count))
            visit.hintShown = true
            visit.finish(visit.request(1), lying)
            assertFalse(visit.canSuggestRecenter(count))
        }
        assertFalse(CinemaVisit(0).canSuggestRecenter(3))
        assertFalse(CinemaVisit(0).canSuggestRecenter(4))
    }
}

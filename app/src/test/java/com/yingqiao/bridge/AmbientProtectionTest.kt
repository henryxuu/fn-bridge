package com.yingqiao.bridge

import com.yingqiao.bridge.ui.player.stereo2d3d.AmbientLoadGuard
import com.yingqiao.bridge.ui.player.stereo2d3d.AmbientLoadGuard.Level
import com.yingqiao.bridge.ui.player.stereo2d3d.AmbientSeekFence
import org.junit.Assert.*
import org.junit.Test

class AmbientProtectionTest {
    private val guard = AmbientLoadGuard()
    private var time = 0L
    private fun frame(playing: Boolean = true, warm: Boolean = false, hot: Boolean = false) {
        guard.frame(time, 40f, playing, warm, hot)
        time += 40
    }

    @Test fun isolatedPressureDoesNotOscillateAndTwoWindowsReduceOnlyLight() {
        repeat(51) { frame(warm = true) }
        assertEquals(Level.NORMAL, guard.level)
        repeat(50) { frame() }
        repeat(100) { frame(warm = true) }
        assertEquals(Level.REDUCED, guard.level)
        repeat(101) { frame(warm = true) }
        assertEquals(Level.STOPPED, guard.level)
        repeat(520) { frame(false) }
        assertEquals(Level.STOPPED, guard.level)
        repeat(501) { frame() }
        assertEquals(Level.REDUCED, guard.level)
        repeat(501) { frame() }
        assertEquals(Level.NORMAL, guard.level)
    }

    @Test fun repeatedStopsLatchAndPausesCannotClearProtection() {
        frame(hot = true)
        assertEquals(Level.STOPPED, guard.level)
        repeat(501) { frame() }
        guard.stop(time, "audio")
        assertTrue(guard.locked)
        repeat(1200) { frame() }
        assertEquals(Level.STOPPED, guard.level)
    }

    @Test fun underrunWhileStoppedRestartsTheWholeStableWindow() {
        guard.stop(time, "audio")
        repeat(475) { frame() }
        guard.stop(time, "audio")
        repeat(475) { frame() }
        assertEquals(Level.STOPPED, guard.level)
        assertFalse(guard.locked)
        repeat(26) { frame() }
        assertEquals(Level.REDUCED, guard.level)
    }

    @Test fun slowReadbacksReduceCadenceWithoutWaitingForAnotherOutput() {
        frame()
        repeat(100) {
            if (it % 3 == 0) {
                guard.opportunity(false)
                guard.readback(140, false)
            }
            frame()
        }
        assertEquals(Level.REDUCED, guard.level)
        assertEquals("readback", guard.reason)
        assertEquals(250L, guard.level.periodMs)
    }

    @Test fun queuePressureAndSeekDiscontinuity() {
        frame()
        repeat(50) { guard.opportunity(true); frame() }
        guard.discontinuity()
        time += 8000
        frame()
        repeat(50) { guard.opportunity(true); frame() }
        assertEquals(Level.NORMAL, guard.level)
        assertEquals(0, guard.totalLong)
        repeat(50) { guard.opportunity(true); frame() }
        assertEquals(Level.REDUCED, guard.level)
    }

    // Exactly fifty 40 ms frames make one steady 2 s policy window.
    private fun samples(n: Int, measure: (Int) -> Unit) {
        repeat(50) { i ->
            if ((i + 1) * n / 50 != i * n / 50) {
                guard.opportunity(false)
                guard.readback(42, false)
                measure(i * n / 50)
            }
            frame()
        }
    }

    @Test fun repeatedSchedulingDelayAloneDoesNotLockCinemaLighting() {
        frame()
        repeat(900) {
            samples(16) { i ->
                val delayed = i < 2
                guard.cost(370_000, 210_000, if (delayed) 4_791_000 else 420_000, 330_000)
            }
        }
        assertEquals(Level.NORMAL, guard.level)
        assertEquals(0, guard.changes)
        assertFalse(guard.locked)
        assertTrue(guard.counters().contains("window=900/16/16/0/0/0/"))
    }

    @Test fun separateCallbacksContributeToOneSampleAndRecoverInSteps() {
        frame()
        repeat(2) { samples(16) { guard.cost(700_000, 600_000, 710_000, 610_000) } }
        assertEquals(Level.REDUCED, guard.level)
        assertEquals("submit", guard.reason)
        frame()
        repeat(2) { samples(8) { guard.cost(700_000, 600_000, 710_000, 610_000) } }
        assertEquals(Level.STOPPED, guard.level)
        assertTrue(guard.counters().contains("pressure=submit/4/8/8/8/"))
        repeat(501) { frame() }
        assertEquals(Level.REDUCED, guard.level)
        frame()
        repeat(10) { samples(8) { guard.cost(300_000, 200_000, 820_000, 550_000) } }
        assertEquals(Level.NORMAL, guard.level)
    }

    @Test fun stalledDriverStillReducesAndRepeatedStopsStillLatch() {
        frame()
        repeat(2) { samples(16) { guard.cost(200_000, 220_000, 8_500_000, 300_000) } }
        assertEquals(Level.REDUCED, guard.level)
        assertEquals("stall", guard.reason)
        frame()
        repeat(2) { samples(8) { guard.cost(200_000, 220_000, 8_500_000, 300_000) } }
        assertEquals(Level.STOPPED, guard.level)
        repeat(501) { frame() }
        assertEquals(Level.REDUCED, guard.level)
        frame()
        repeat(2) { samples(8) { guard.cost(200_000, 220_000, 8_500_000, 300_000) } }
        assertTrue(guard.locked)
        assertEquals(Level.STOPPED, guard.level)
    }

    @Test fun exactlyOneMillisecondAndFivePercentAreWithinBudget() {
        frame()
        repeat(2) { samples(20) { i ->
            guard.cost(600_000, if (i == 0) 400_001 else 400_000, 700_000, 500_000)
        } }
        assertEquals(Level.NORMAL, guard.level)
        repeat(2) { samples(20) { i ->
            guard.cost(600_000, if (i < 2) 400_001 else 400_000, 700_000, 500_000)
        } }
        assertEquals(Level.REDUCED, guard.level)
    }

    @Test fun missingThreadClockUsesMeasuredWallTimeWithoutCountingFenceWait() {
        frame()
        repeat(2) { samples(16) { guard.cost(-1, 100_000, 700_000, 400_000) } }
        assertEquals(Level.REDUCED, guard.level)
        assertTrue(guard.counters().contains("/16/16/16/0/16/"))
    }

    @Test fun incompletePairWindowCannotTriggerByPercentageAlone() {
        frame()
        repeat(2) { samples(8) { i ->
            if (i > 0) guard.cost(700_000, 600_000, 720_000, 610_000)
        } }
        assertEquals(Level.NORMAL, guard.level)
        assertEquals(0, guard.changes)
    }

    @Test fun onlyAnImageReleasedAfterLatestResetCanRelightThePausedScene() {
        val gate = AmbientSeekFence()
        assertTrue(gate.accept(1))
        gate.request()
        gate.releasing(1_000_000L, 400_000_000L)
        assertFalse(gate.accept(400_000_000L))
        gate.codecReset()
        gate.releasing(2_000_000L, 500_000_000L)
        gate.request()
        assertFalse(gate.accept(500_000_000L))
        gate.codecReset()
        gate.releasing(3_000_000L, 600_000_000L)
        assertFalse(gate.accept(500_000_000L))
        assertTrue(gate.accept(600_000_000L))
        assertFalse(gate.pending)
        gate.request()
        gate.codecReset()
        gate.releasing(3_400_000L, 800_000_000L)
        assertTrue(gate.accept(3_400_000_000L))
    }
}

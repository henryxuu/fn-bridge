package com.yingqiao.bridge

import android.hardware.display.DisplayManager
import android.os.Binder
import android.os.SystemClock
import android.view.Display
import android.view.InputDevice
import android.view.MotionEvent
import android.view.SurfaceControlViewHost
import android.view.WindowManager
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yingqiao.bridge.ui.player.PrecisionSeekBar
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Exercise the real Compose pointer handler without opening the player or injecting global input. */
@RunWith(AndroidJUnit4::class)
class PrecisionSeekBarTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val duration = 9_326_000L
    private val origin = duration / 2
    private val commits = mutableListOf<Long>()
    private var preview: Long? = null
    private var downTime = 0L
    private lateinit var host: SurfaceControlViewHost
    private lateinit var view: ComposeView
    private lateinit var owner: TestOwner

    private class TestOwner : SavedStateRegistryOwner {
        override val lifecycle = LifecycleRegistry(this)
        private val controller = SavedStateRegistryController.create(this)
        override val savedStateRegistry get() = controller.savedStateRegistry

        init {
            controller.performRestore(null)
            lifecycle.currentState = Lifecycle.State.RESUMED
        }
    }

    private fun main(block: () -> Unit) {
        var error: Throwable? = null
        instrumentation.runOnMainSync { error = runCatching(block).exceptionOrNull() }
        error?.let { throw it }
    }

    @Before
    @Suppress("DEPRECATION") // A private surface has no parent window to transfer gestures to.
    fun attachOffscreen() {
        val ready = CountDownLatch(1)
        main {
            val app = instrumentation.targetContext
            val display = app.getSystemService(DisplayManager::class.java)!!.getDisplay(Display.DEFAULT_DISPLAY)
            val context = app.createWindowContext(display, WindowManager.LayoutParams.TYPE_APPLICATION, null)
            host = SurfaceControlViewHost(context, display, Binder())
            owner = TestOwner()
            view = ComposeView(context).apply {
                setViewTreeLifecycleOwner(owner)
                setViewTreeSavedStateRegistryOwner(owner)
                setContent {
                    CompositionLocalProvider(LocalDensity provides Density(1f)) {
                        PrecisionSeekBar(
                            positionMs = origin,
                            durationMs = duration,
                            enabled = true,
                            fineSeek = true,
                            onScrubPreview = { preview = it },
                            onSeekCommit = { commits.add(it) },
                            modifier = Modifier.fillMaxWidth().onGloballyPositioned { ready.countDown() },
                        )
                    }
                }
            }
            // 18 dp inset at either end leaves 500 dp of playable range.
            host.setView(view, 536, 78)
        }
        assertTrue("Seek bar was never laid out", ready.await(5, TimeUnit.SECONDS))
    }

    @After fun release() = main {
        try {
            if (::view.isInitialized) view.disposeComposition()
            if (::owner.isInitialized) owner.lifecycle.currentState = Lifecycle.State.DESTROYED
        } finally {
            if (::host.isInitialized) host.release()
        }
    }

    // x is relative to the beginning of the playable range.
    private fun touch(action: Int, x: Int, y: Int = 39) = main {
        val now = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) downTime = now
        val event = MotionEvent.obtain(downTime, now, action, x + 18f, y.toFloat(), 0)
        try {
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            view.dispatchTouchEvent(event)
        } finally {
            event.recycle()
        }
    }

    @Test fun thumbDragHasFixedSpeedAndUpCannotChangeThePreview() {
        // The press is inside the halo but 25 dp from the playhead. Include long
        // moves well beyond the previous acceleration threshold and vertical drift.
        for ((i, delta) in listOf(10, -10, 20, -30, 40, -50, 70, -90, 110, -120).withIndex()) {
            val start = 275
            val expected = origin + delta * 100L
            touch(MotionEvent.ACTION_DOWN, start)
            assertEquals("finger down", origin, preview)
            val direction = if (delta > 0) 1 else -1
            for (d in 5..kotlin.math.abs(delta) step 5) {
                touch(MotionEvent.ACTION_MOVE, start + direction * d, y = 57)
            }
            assertEquals("preview at dx=$delta", expected, preview)
            assertEquals("no seek while dragging", i, commits.size)
            touch(MotionEvent.ACTION_UP, start + delta + 40)
            assertNull(preview)
            assertEquals(i + 1, commits.size)
            assertEquals(expected, commits.last())
        }
    }

    @Test fun coarseDragLocksWhereItStoppedEvenWithoutMoreMoveEvents() {
        touch(MotionEvent.ACTION_DOWN, 80)
        touch(MotionEvent.ACTION_MOVE, 150)
        val anchor = duration * 3 / 10
        assertEquals(anchor, preview)
        // Let the Compose timeout run on the main thread with no pointer updates.
        SystemClock.sleep(450)
        touch(MotionEvent.ACTION_MOVE, 152)
        assertEquals("small jitter after lock", anchor, preview)
        touch(MotionEvent.ACTION_MOVE, 160)
        assertEquals(anchor + 1_000L, preview)
        assertTrue(commits.isEmpty())
        touch(MotionEvent.ACTION_UP, 161)
        assertEquals(listOf(anchor + 1_000L), commits)
        assertNull(preview)
    }

    @Test fun smallHandDriftDoesNotResetTheHoldOrMoveTheCoarseTarget() {
        touch(MotionEvent.ACTION_DOWN, 420)
        touch(MotionEvent.ACTION_MOVE, 350)
        val anchor = duration * 7 / 10
        assertEquals(anchor, preview)
        // Continuous hand jitter would move a full-scale preview by tens of seconds.
        for (x in listOf(351, 349, 352, 350, 351, 349)) {
            SystemClock.sleep(70)
            touch(MotionEvent.ACTION_MOVE, x)
            assertEquals("dwell jitter", anchor, preview)
        }
        touch(MotionEvent.ACTION_MOVE, 360)
        val target = checkNotNull(preview)
        // The pointer at the lock instant can be anywhere inside the 3 dp dead zone.
        assertEquals((anchor + 1_000L).toDouble(), target.toDouble(), 300.0)
        assertTrue(commits.isEmpty())
        touch(MotionEvent.ACTION_UP, 339)
        assertEquals(listOf(target), commits)
    }

    @Test fun cancelledDragAndThumbJitterDoNotSeekAndNextTapStillWorks() {
        touch(MotionEvent.ACTION_DOWN, 250)
        touch(MotionEvent.ACTION_MOVE, 252)
        touch(MotionEvent.ACTION_UP, 258)
        assertTrue("tiny thumb gesture must not seek", commits.isEmpty())
        touch(MotionEvent.ACTION_DOWN, 100)
        touch(MotionEvent.ACTION_MOVE, 185)
        assertNotNull(preview)
        touch(MotionEvent.ACTION_CANCEL, 185)
        assertTrue("cancel must not commit", commits.isEmpty())
        assertNull(preview)
        touch(MotionEvent.ACTION_DOWN, 375)
        touch(MotionEvent.ACTION_UP, 377)
        assertEquals(listOf(duration * 3 / 4), commits)
        assertNull(preview)
    }
}

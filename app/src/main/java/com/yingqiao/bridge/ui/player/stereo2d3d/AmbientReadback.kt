package com.yingqiao.bridge.ui.player.stereo2d3d

import android.opengl.GLES30 as GL
import android.os.Debug
import android.os.Handler
import android.os.SystemClock
import android.util.Log
import com.yingqiao.bridge.domain.model.StereoMode
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

/**
 * A best-effort side pass. GL calls and publication stay on the renderer looper.
 * No decoded frame, mapped GPU memory or EGL object crosses to the colour worker.
 */
internal class AmbientReadback(
    private val handler: Handler,
    private val publish: (AmbientLightSample) -> Unit,
    private val draw: (Int, Int) -> Unit,
) {
    private class Slot {
        var measure = false
        var submitCpu = 0L
        var submitWall = 0L
        var fence = 0L
        var epoch = 0L
        var sampledAt = 0L
        var order = 0L
        var layout = StereoMode.MONO
    }

    private class Pixels {
        val rgba = ByteArray(BYTES)
        var epoch = 0L
        var sampledAt = 0L
        var order = 0L
        var layout = StereoMode.MONO
        var reduced = false
    }

    private val slots = arrayOf(Slot(), Slot())
    private val buffers = IntArray(2)
    private val texture = IntArray(1)
    private val target = IntArray(1)
    private val lastBinding = IntArray(1)
    private val viewport = IntArray(4)
    private val guard = AmbientLoadGuard()
    private val pool = ArrayBlockingQueue<Pixels>(3).apply { repeat(3) { add(Pixels()) } }
    private val pending = AtomicReference<Pixels?>()
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "yq-light-colour") }
    private val sampler = AmbientLightSampler(W, H)
    private var workerEpoch = -1L
    @Volatile private var epoch = 0L
    private var active = false
    private var failed = false
    private var disposed = false
    private var nextDue = 0L
    private var submitted = 0L
    private var applied = 0L
    private var lastOrder = 0L
    private var worstDelayMs = 0L
    private var maxCostUs = 0L
    private var stale = 0
    private var changes = 0
    private var pollUntil = 0L
    private var delayMs = 8L
    private var lastLog = 0L
    private var playing = false
    @Volatile var running = false
        private set
    @Volatile var diagnostics = "inactive"
        private set

    private val compute = Runnable {
        val input = pending.getAndSet(null) ?: return@Runnable
        val token = input.epoch
        val order = input.order
        val at = input.sampledAt
        try {
            if (token != epoch) return@Runnable
            if (workerEpoch != token) {
                sampler.reset()
                workerEpoch = token
            }
            val colours = sampler.sample(input.rgba, input.layout, at, input.reduced)
            handler.post {
                if (token == epoch && order > lastOrder && active && !disposed && !failed) {
                    if (SystemClock.elapsedRealtime() - at > 250) {
                        stale++
                        return@post
                    }
                    lastOrder = order
                    applied++
                    publish(colours)
                    if (applied == 1L || applied % 8L == 0L || !playing) snapshot()
                }
            }
        } catch (error: Exception) {
            handler.post { if (token == epoch) fault(error) }
        } finally {
            pool.offer(input)
        }
    }

    private val poll = object : Runnable {
        override fun run() {
            if (!active || disposed || failed) return
            guarded {
                val now = SystemClock.elapsedRealtime()
                if (now > pollUntil) {
                    stale++
                    invalidate()
                    return@guarded
                }
                collect(now)
                if (slots.any { it.fence != 0L && it.epoch == epoch }) {
                    delayMs = (delayMs * 2).coerceAtMost(32)
                    handler.postDelayed(this, delayMs)
                }
            }
        }
    }

    private fun armPoll(now: Long) {
        handler.removeCallbacks(poll)
        pollUntil = now + 200
        delayMs = 8
        handler.postDelayed(poll, delayMs)
    }

    fun enabled(value: Boolean) {
        if (disposed || active == value) return
        active = value
        failed = false
        invalidate()
        if (!value) destroyGl()
        snapshot()
    }

    fun invalidate() {
        epoch++
        pending.getAndSet(null)?.let(pool::offer)
        handler.removeCallbacks(poll)
        nextDue = 0
        guard.discontinuity()
        if (!disposed) publish(AmbientLightSample())
    }

    fun playback(value: Boolean) {
        if (value == playing) return
        slots.forEach { it.measure = false }
        playing = value
        guard.discontinuity()
        if (value) handler.removeCallbacks(poll)
    }

    fun underrun() {
        if (!active || !playing || disposed || failed) return
        guard.stop(SystemClock.elapsedRealtime(), "audio")
        applyProtection()
    }

    private fun applyProtection() {
        if (guard.changes == changes) return
        changes = guard.changes
        // Pending samples still update colour but belong to the previous cadence.
        slots.forEach { it.measure = false }
        if (guard.level == AmbientLoadGuard.Level.STOPPED) {
            invalidate()
            destroyGl()
        } else {
            nextDue = 0L
        }
        snapshot()
        Log.i(TAG, diagnostics)
    }

    fun frame(
        layout: StereoMode, now: Long, framePeriodMs: Float, warm: Boolean, hot: Boolean,
        force: Boolean = false,
    ) {
        if (!active || disposed || failed) return
        guarded {
            if (!force || hot) guard.frame(now, framePeriodMs, playing, warm, hot)
            applyProtection()
            val interval = guard.level.periodMs
            if (interval == 0L) return@guarded
            val due = force || now >= nextDue
            if (!due && slots.none { it.fence != 0L }) return@guarded
            val start = System.nanoTime()
            collect(now)
            if (due) {
                nextDue = if (force || nextDue == 0L || now - nextDue >= interval) now + interval
                          else nextDue + interval
                val index = slots.indexOfFirst { it.fence == 0L }
                val measure = playing && !force
                if (measure) guard.opportunity(index < 0)
                if (index >= 0) {
                    val slot = slots[index]
                    slot.measure = measure
                    val startWall = System.nanoTime()
                    val startCpu = if (measure) Debug.threadCpuTimeNanos() else -1L
                    submit(index, layout, now)
                    if (measure) {
                        slot.submitCpu = cpuSince(startCpu)
                        slot.submitWall = System.nanoTime() - startWall
                    }
                    if (force || !playing) armPoll(now)
                } else if (force || !playing) {
                    // New paused image with two obsolete requests. Delete names, never wait on fences.
                    destroyGl()
                    slots[0].measure = false
                    submit(0, layout, now)
                    armPoll(now)
                }
            }
            maxCostUs = maxOf(maxCostUs, (System.nanoTime() - start) / 1000)
            if (now - lastLog >= 10_000) {
                lastLog = now
                snapshot()
                Log.d(TAG, diagnostics)
            }
        }
    }

    private fun submit(index: Int, layout: StereoMode, now: Long) {
        // Flat output ends with framebuffer/VAO/pack buffer zero and texture unit zero active.
        GL.glGetIntegerv(GL.GL_VIEWPORT, viewport, 0)
        GL.glGetIntegerv(GL.GL_CURRENT_PROGRAM, lastBinding, 0)
        try {
            if (target[0] == 0) allocate()
            GL.glBindFramebuffer(GL.GL_FRAMEBUFFER, target[0])
            draw(W, H)
            GL.glBindBuffer(GL.GL_PIXEL_PACK_BUFFER, buffers[index])
            GL.glReadPixels(0, 0, W, H, GL.GL_RGBA, GL.GL_UNSIGNED_BYTE, 0)
            val s = slots[index]
            s.fence = GL.glFenceSync(GL.GL_SYNC_GPU_COMMANDS_COMPLETE, 0)
            check(s.fence != 0L && GL.glGetError() == GL.GL_NO_ERROR) { "readback" }
            s.layout = layout
            s.epoch = epoch
            s.order = ++submitted
            s.sampledAt = now
            // The movie was swapped before this pass. A paused movie has no later swap to flush it.
            GL.glFlush()
        } finally {
            GL.glBindBuffer(GL.GL_PIXEL_PACK_BUFFER, 0)
            GL.glBindFramebuffer(GL.GL_FRAMEBUFFER, 0)
            GL.glUseProgram(lastBinding[0])
            GL.glViewport(viewport[0], viewport[1], viewport[2], viewport[3])
        }
    }

    private fun allocate() {
        val old = IntArray(1)
        GL.glGetIntegerv(GL.GL_TEXTURE_BINDING_2D, old, 0)
        GL.glGenTextures(1, texture, 0)
        try {
            GL.glBindTexture(GL.GL_TEXTURE_2D, texture[0])
            GL.glTexStorage2D(GL.GL_TEXTURE_2D, 1, GL.GL_RGBA8, W, H)
        } finally {
            GL.glBindTexture(GL.GL_TEXTURE_2D, old[0])
        }
        GL.glGenFramebuffers(1, target, 0)
        check(target[0] != 0 && texture[0] != 0)
        GL.glBindFramebuffer(GL.GL_FRAMEBUFFER, target[0])
        GL.glFramebufferTexture2D(GL.GL_FRAMEBUFFER, GL.GL_COLOR_ATTACHMENT0, GL.GL_TEXTURE_2D, texture[0], 0)
        check(GL.glCheckFramebufferStatus(GL.GL_FRAMEBUFFER) == GL.GL_FRAMEBUFFER_COMPLETE)
        GL.glGenBuffers(buffers.size, buffers, 0)
        for (id in buffers) {
            check(id != 0)
            GL.glBindBuffer(GL.GL_PIXEL_PACK_BUFFER, id)
            GL.glBufferData(GL.GL_PIXEL_PACK_BUFFER, BYTES, null, GL.GL_STREAM_READ)
        }
        check(GL.glGetError() == GL.GL_NO_ERROR) { "allocate" }
    }

    private fun cpuSince(start: Long): Long {
        if (start < 0L) return -1L
        val end = Debug.threadCpuTimeNanos()
        return if (end > start) end - start else -1L
    }

    private fun collect(now: Long) {
        // If both are ready, process in submission order even after slot 0 has wrapped.
        val first = if (slots[0].order <= slots[1].order) 0 else 1
        for (offset in 0..1) {
            val index = first xor offset
            val slot = slots[index]
            if (slot.fence == 0L) continue
            when (GL.glClientWaitSync(slot.fence, 0, 0L)) {
                GL.GL_TIMEOUT_EXPIRED -> continue
                GL.GL_ALREADY_SIGNALED, GL.GL_CONDITION_SATISFIED -> Unit
                else -> error("sync")
            }
            GL.glDeleteSync(slot.fence)
            slot.fence = 0L
            val age = now - slot.sampledAt
            if (slot.epoch != epoch) continue
            worstDelayMs = maxOf(worstDelayMs, age)
            val item = if (age <= 200) pool.poll() else null
            if (item == null) {
                stale++
                if (slot.measure) guard.readback(age, true)
                continue
            }
            val startWall = System.nanoTime()
            val startCpu = if (slot.measure) Debug.threadCpuTimeNanos() else -1L
            GL.glBindBuffer(GL.GL_PIXEL_PACK_BUFFER, buffers[index])
            try {
                val mapped = GL.glMapBufferRange(GL.GL_PIXEL_PACK_BUFFER, 0, BYTES, GL.GL_MAP_READ_BIT)
                    as? ByteBuffer ?: error("map")
                try {
                    mapped.get(item.rgba)
                } finally {
                    check(GL.glUnmapBuffer(GL.GL_PIXEL_PACK_BUFFER)) { "unmap" }
                }
            } catch (failure: Exception) {
                pool.offer(item)
                throw failure
            } finally {
                GL.glBindBuffer(GL.GL_PIXEL_PACK_BUFFER, 0)
            }
            if (slot.measure) {
                val copyCpu = cpuSince(startCpu)
                guard.cost(slot.submitCpu, copyCpu, slot.submitWall, System.nanoTime() - startWall)
            }
            item.epoch = epoch
            item.order = slot.order
            item.layout = slot.layout
            item.sampledAt = slot.sampledAt
            item.reduced = guard.level == AmbientLoadGuard.Level.REDUCED
            val previous = pending.getAndSet(item)
            if (slot.measure) guard.readback(age, previous != null)
            if (previous == null) worker.execute(compute) else pool.offer(previous)
        }
    }

    private inline fun guarded(action: () -> Unit) {
        try { action() } catch (failure: Exception) { fault(failure) }
    }

    private fun fault(failure: Exception) {
        failed = true
        invalidate()
        destroyGl()
        snapshot()
        Log.w(TAG, "Lighting disabled for this surface", failure)
    }

    private fun destroyGl() {
        for (slot in slots) {
            if (slot.fence != 0L) GL.glDeleteSync(slot.fence)
            slot.fence = 0L
        }
        if (buffers[0] != 0) GL.glDeleteBuffers(2, buffers, 0)
        if (target[0] != 0) GL.glDeleteFramebuffers(1, target, 0)
        if (texture[0] != 0) GL.glDeleteTextures(1, texture, 0)
        buffers.fill(0)
        target[0] = 0
        texture[0] = 0
    }

    private fun snapshot() {
        running = active && !failed && guard.level != AmbientLoadGuard.Level.STOPPED
        diagnostics = "active=$active failed=$failed level=${guard.level} reason=${guard.reason} " +
            "changes=$changes submitted=$submitted applied=$applied busy=${guard.totalBusy} " +
            "late=${guard.totalLate} stale=$stale maxReadyMs=$worstDelayMs maxCostUs=$maxCostUs " +
            "long=${guard.totalLong} locked=${guard.locked} ${guard.counters()}"
    }

    fun close() {
        disposed = true
        invalidate()
        worker.shutdownNow()
        destroyGl()
    }

    private companion object {
        const val TAG = "CinemaAmbient"
        const val W = 32
        const val H = 18
        const val BYTES = W * H * 4
    }
}

package com.yingqiao.bridge.ui.player.stereo2d3d

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderException
import java.nio.ByteBuffer

/** Identifies only the extra decoder path. Stock codec and sink errors retain their original policy. */
@OptIn(UnstableApi::class)
internal class GuardedDecodeException(
    val guard: SurroundGuard,
    message: String,
    cause: Throwable? = null,
) : DecoderException(message, cause)

/** One per selected file/track in a playback session. Never persist a fallback in the user's settings. */
internal open class SurroundGuard {
    // Decoder release precedes ExoPlayer's onPlayerError. Stop counting work
    // immediately, but retain the guard identity for a possible same-track retry.
    @Volatile var attached = false
    @Volatile var allowEffect = true
    @Volatile var speed = 1f
    val hdPolicy = DtsContinuity(true)
    val coreLocked get() = hdPolicy.locked
    @Volatile var effectFailure: String? = null
        private set
    val effectLocked get() = effectFailure != null

    @OptIn(UnstableApi::class)
    open fun checkPacket(timeUs: Long, data: ByteBuffer): GuardedDecodeException? =
        if (!data.isDirect || !data.hasRemaining()) GuardedDecodeException(this, "Invalid audio packet at $timeUs")
        else null

    // The ordinary mix consumes the very same validated PCM, reusing the output and its timestamp.
    // Rewind both cursors in case the failing filter already wrote part of the packet.
    inline fun mixSafely(
        source: ByteBuffer,
        dest: ByteBuffer,
        requested: SurroundPreview.Route,
        reset: () -> Unit,
        mix: (SurroundPreview.Route) -> Unit,
    ): SurroundPreview.Route {
        val target = if (allowEffect && !effectLocked) requested else SurroundPreview.Route.UNKNOWN
        val read = source.position()
        val write = dest.position()
        try {
            mix(target)
            return target
        } catch (failure: RuntimeException) {
            if (effectFailure == "filter") throw failure
            lockFilter()
            reset()
            source.position(read)
            dest.position(write)
            mix(SurroundPreview.Route.UNKNOWN)
            return SurroundPreview.Route.UNKNOWN
        }
    }

    internal fun lockFilter() { effectFailure = "filter" }

    // Audio worker is the sole writer of timings. No formatting, sorting or allocations per packet.
    private val core = Timing()
    private val hd = Timing()
    private val trueHd = Timing()
    private val mix = Timing()
    private val load = Timing()
    private var decodedNs = 0L
    private var budgetNs = 0L
    private var decodeCostNs = 0L
    private var mixCostNs = 0L
    @Volatile private var windows = 0L
    @Volatile private var heavyWindows = 0
    @Volatile private var firstUnderrun = -1L
    private var firstWindow = 0L

    fun coreTime(ns: Long) {
        core.add(ns / 1000)
        decodedNs = ns
    }

    fun hdTime(ns: Long) {
        hd.add(ns / 1000)
        decodedNs += ns
    }

    fun trueHdTime(ns: Long) {
        trueHd.add(ns / 1000)
        decodedNs = ns
    }

    fun mixed(ns: Long, frames: Int, directional: Boolean) {
        mix.add(ns / 1000)
        val budget = (frames * 1_000_000_000.0 / 48_000 / speed.coerceIn(0.5f, 2f)).toLong()
        if (budget <= 0L) return
        load.add((decodedNs + ns) * 1000 / budget)
        if (!directional) {
            if (budgetNs != 0L || heavyWindows != 0 || firstUnderrun >= 0L) discontinuity()
            return
        }
        budgetNs += budget
        decodeCostNs += decodedNs
        mixCostNs += ns
        if (budgetNs < 1_000_000_000L) return
        // Two consecutive seconds of audio work over real time, at least half spent in the mixer.
        // A single blocked read, slow HD packet, or unusually expensive first call cannot do this.
        val heavy = decodeCostNs + mixCostNs > budgetNs && mixCostNs * 2 >= budgetNs
        heavyWindows = if (heavy) heavyWindows + 1 else 0
        windows++
        clearCosts()
    }

    private fun clearCosts() {
        decodeCostNs = 0
        mixCostNs = 0
        budgetNs = 0
    }

    fun discontinuity() {
        clearCosts()
        heavyWindows = 0
        firstUnderrun = -1L
    }

    // Called from the playback thread. Only repeated starvation while lights are already off
    // and freshly measured mixer pressure may fade the effect out. Never drop a codec for this.
    fun onUnderrun(nowMs: Long, lightingStopped: Boolean) {
        if (!lightingStopped || effectLocked) {
            firstUnderrun = -1L
            return
        }
        val first = firstUnderrun
        if (first < 0 || nowMs - first !in 0L..10_000L) {
            firstWindow = windows
            firstUnderrun = nowMs
        } else if (windows - firstWindow >= 2 && heavyWindows >= 2) {
            effectFailure = "budget"
        }
    }

    fun diagnostics(): String = "coreUs=$core hdUs=$hd trueHdUs=$trueHd mixUs=$mix " +
        "loadPermille=$load coreLocked=$coreLocked effect=${effectFailure ?: "ok"}"

    /** Count and peak cover the session. P95/P99 sample the most recent 512 packets. */
    private class Timing {
        private val recent = LongArray(512)
        @Volatile private var count = 0L
        private var peak = 0L

        fun add(value: Long) {
            recent[(count % recent.size).toInt()] = value
            peak = maxOf(peak, value)
            count++
        }

        override fun toString(): String {
            val n = count
            if (n == 0L) return "0/0/0/0"
            val data = recent.copyOf(minOf(n, recent.size.toLong()).toInt())
            data.sort()
            return "$n/${data[(95 * data.size - 1) / 100]}/${data[(99 * data.size - 1) / 100]}/$peak"
        }
    }
}

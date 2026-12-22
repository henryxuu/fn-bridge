package com.yingqiao.bridge.ui.player.stereo2d3d

import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi

/** Original tracks only. The zero-copy VR path does not set the fast-path flag. */
internal fun supportsSurroundDecode(
    legacy: Boolean, hls: Boolean, directSurface: Boolean, vrFastPath: Boolean,
) = !legacy && !hls && !directSurface && !vrFastPath

/**
 * Scope the recovery latch to a single visit and actual file. Never key it by URL
 * (expiring credentials), track list position, the currently displayed menu or language alone.
 * When the extractor provides no stable ID, err on the side of the same safe fallback.
 */
internal data class AudioStreamKey(
    val id: String?, val mime: String?, val language: String?, val channels: Int, val rate: Int,
)

@OptIn(UnstableApi::class)
internal fun Format.streamKey() = AudioStreamKey(id, sampleMimeType, language, channelCount, sampleRate)

/** Owned by the playback session; a replacement player for the same file reuses the locks. */
internal class SurroundVisit(private val factory: () -> SurroundGuard = { SurroundGuard() }) {
    private val guards = mutableMapOf<AudioStreamKey, SurroundGuard>()
    private val legacy = mutableSetOf<AudioStreamKey>()

    @Synchronized
    fun resolve(key: AudioStreamKey): SurroundGuard? =
        if (key in legacy) null else guards.getOrPut(key, factory)

    @Synchronized
    fun retryOnce(guard: SurroundGuard): AudioStreamKey? {
        val key = guards.entries.firstOrNull { it.value === guard }?.key ?: return null
        return key.takeIf { legacy.add(it) }
    }

    @Synchronized
    fun isLegacy(key: AudioStreamKey): Boolean = key in legacy
}

/** Both the sample-stream trimmer and the decoder consult this policy at format boundaries. */
@OptIn(UnstableApi::class)
internal class AudioDecodeRoute(
    private val visit: SurroundVisit,
    private val allowEffect: Boolean,
    private val dts: Boolean,
    private val trueHd: Boolean,
    speed: Float,
    private val cachedAudio: CachedAudioGate? = null,
    val orbit: Boolean = false,
) {
    @Volatile private var active: SurroundGuard? = null
    @Volatile private var currentSpeed = speed
    @Volatile private var retries = 0

    val processing: Boolean get() = active?.attached == true

    fun admits(format: Format): Boolean {
        val supported = if (orbit) {
            cachedAudio == null && acceptsOrbitPcm(format)
        } else {
            (dts && GuardedDtsRenderer.accepts(format)) || (trueHd && GuardedDtsRenderer.acceptsTrueHd(format))
        }
        return supported && format.streamKey().let { cachedAudio?.admits(it) != false && !visit.isLegacy(it) }
    }

    fun decoder(format: Format): SurroundGuard? {
        val key = format.streamKey()
        val next = if (admits(format)) visit.resolve(key) else null
        next?.allowEffect = allowEffect
        next?.speed = currentSpeed
        active = next
        return next
    }

    fun recover(failure: Throwable): AudioStreamKey? {
        // A network error, invalid container, stock decoder or output-sink failure
        // must never consume the enhancement retry or change track eligibility.
        val marker = generateSequence(failure) { it.cause }.take(12)
            .filterIsInstance<GuardedDecodeException>().firstOrNull() ?: return null
        if (active !== marker.guard) return null
        val key = visit.retryOnce(marker.guard) ?: return null
        active = null
        retries++
        return key
    }

    fun speed(value: Float) {
        currentSpeed = value
        active?.speed = value
    }

    fun underrun(nowMs: Long, lightStopped: Boolean) {
        active?.takeIf { it.attached }?.onUnderrun(nowMs, lightStopped)
    }

    fun diagnostics(): String = "retries=$retries " + (active?.takeIf { it.attached }?.diagnostics() ?: "legacy")
}

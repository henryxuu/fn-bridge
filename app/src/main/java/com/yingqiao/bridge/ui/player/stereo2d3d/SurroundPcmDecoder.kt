package com.yingqiao.bridge.ui.player.stereo2d3d

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderException
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.decoder.SimpleDecoder
import androidx.media3.decoder.SimpleDecoderOutputBuffer
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Must match the native layout tags. Unknown eight-channel layouts may be
 * mixed normally, but can never be presented as horizontal 7.1. */
internal fun pcmChannels(layout: Int): Int = when (layout) {
    1, 4 -> 8
    2, 3 -> 6
    else -> error("Invalid PCM layout tag")
}

/** Exactly one stereo frame per source frame for either codec. */
@OptIn(UnstableApi::class)
internal abstract class SurroundPcmDecoder(
    private val declared: Int,
    private val route: SurroundPreview.Output,
    protected val guard: SurroundGuard,
) : SimpleDecoder<DecoderInputBuffer, SimpleDecoderOutputBuffer, DecoderException>(
    arrayOfNulls(8), arrayOfNulls(8),
) {
    private val mixer = SurroundMixer()
    protected val stats = SurroundPreview.begin(route)
    init { guard.attached = true }
    private var probeAfter = 0L
    private var previous: SurroundPreview.Presentation? = null
    private var displayMap = 0
    private var displayRoute = SurroundPreview.Route.UNKNOWN
    private var displayAllowed = false
    private var displayFailure: String? = null

    override fun createInputBuffer() = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DIRECT)
    override fun createOutputBuffer() = SimpleDecoderOutputBuffer { releaseOutputBuffer(it) }
    override fun createUnexpectedDecodeException(error: Throwable) =
        GuardedDecodeException(guard, "Guarded decoder failed", error)

    protected abstract fun closeCodec()
    protected abstract fun decodePacket(
        data: ByteBuffer, timeUs: Long, output: SimpleDecoderOutputBuffer,
    ): DecoderException?

    private fun discard() {
        closeCodec()
        guard.discontinuity()
        mixer.reset()
        probeAfter = 0
        previous = null
        SurroundPreview.awaitingPcm(stats)
    }

    override fun release() {
        guard.attached = false
        super.release() // join SimpleDecoder's worker before closing its native resources
        discard()
        SurroundPreview.end(stats)
    }

    final override fun decode(
        input: DecoderInputBuffer, output: SimpleDecoderOutputBuffer, reset: Boolean,
    ): DecoderException? {
        return try {
            if (reset) discard()
            val data = input.data ?: return GuardedDecodeException(guard, "Missing audio input")
            if (input.isEncrypted) return GuardedDecodeException(guard, "Encrypted audio input")
            guard.checkPacket(input.timeUs, data) ?: decodePacket(data, input.timeUs, output)
        } catch (error: LinkageError) {
            GuardedDecodeException(guard, "Audio bridge unavailable", error)
        }
    }

    protected fun render(
        source: ByteBuffer, frames: Int, layout: Int, timeUs: Long, output: SimpleDecoderOutputBuffer,
    ): DecoderException? {
        val channels = pcmChannels(layout)
        source.position(0).limit(frames * channels * 2)
        val mode = SurroundPreview.presentation
        if (stats.frames >= probeAfter || mode !== previous) {
            stats.route = route.route()
            probeAfter = stats.frames + 4800
        }
        val requested = if (declared == channels && mode.accepts(layout)) stats.route
            else SurroundPreview.Route.UNKNOWN
        val dest = output.init(timeUs, frames * 4).order(ByteOrder.LITTLE_ENDIAN)
        val mixStart = System.nanoTime()
        val target = guard.mixSafely(source, dest, requested, { mixer.reset() }) {
            mixer.mix(source, dest, layout, it)
        }
        guard.mixed(System.nanoTime() - mixStart, frames, target != SurroundPreview.Route.UNKNOWN)
        dest.flip()
        when {
            layout == 1 -> stats.full++
            this is GuardedDtsDecoder -> stats.core++
            else -> stats.fallback = 1
        }
        if (target != SurroundPreview.Route.UNKNOWN) stats.virtual++
        stats.frames += frames
        stats.map = layout
        val allowed = guard.allowEffect
        val failure = guard.effectFailure
        if (previous !== mode || displayMap != layout || displayRoute != target ||
            displayAllowed != allowed || displayFailure != failure
        ) {
            val label = when {
                !mode.enabled -> "已关闭"
                !mode.cinema -> "未启用 · 当前为窗口播放"
                declared != channels && this is GuardedDtsDecoder -> "未启用 · 仅保留 DTS 核心"
                declared != channels -> "未启用 · 未保留完整声道"
                !mode.accepts(layout) -> "未启用 · 布局未确认"
                !allowed -> "未启用 · 当前播放路径暂不支持"
                failure == "budget" -> "未启用 · 优先保证播放流畅"
                failure != null -> "未启用 · 已恢复普通播放"
                target == SurroundPreview.Route.UNKNOWN -> "未启用 · 输出未确认"
                else -> (if (channels == 8) "7.1" else "5.1") +
                    (if (target == SurroundPreview.Route.SPEAKER) " 已生效 · 自带扬声器" else " 已生效 · 蓝牙耳机")
            }
            SurroundPreview.publish(stats, mode, label)
            previous = mode
            displayRoute = target
            displayAllowed = allowed
            displayFailure = failure
            displayMap = layout
        }
        return null
    }
}

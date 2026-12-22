package com.yingqiao.bridge.ui.player.stereo2d3d

import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.CryptoConfig
import androidx.media3.decoder.DecoderException
import androidx.media3.decoder.SimpleDecoderOutputBuffer
import androidx.media3.decoder.ffmpeg.CinemaDecoder
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import androidx.media3.decoder.ffmpeg.StockAudioDecoder
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DecoderAudioRenderer
import java.nio.ByteBuffer
import java.nio.ByteOrder

@OptIn(UnstableApi::class)
internal object GuardedDtsNative {
    private val bridge by lazy {
        try {
            if (FfmpegLibrary.getVersion() != "Lavc60.3.100") false else {
                System.loadLibrary("guarded_dts")
                true
            }
        } catch (_: LinkageError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    private fun probe(mime: String, openCodec: () -> Long): Boolean = try {
        if (!bridge || !FfmpegLibrary.supportsFormat(mime)) false else {
            val handle = openCodec()
            if (handle != 0L) close(handle)
            handle != 0L
        }
    } catch (_: LinkageError) {
        false
    }

    val available by lazy { probe(MimeTypes.AUDIO_DTS, ::open) }
    val trueHdAvailable by lazy { probe(MimeTypes.AUDIO_TRUEHD, ::openTrueHd) }
    val anyAvailable get() = available || trueHdAvailable

    external fun openTrueHd(): Long
    external fun open(): Long
    external fun decode(handle: Long, input: ByteBuffer, offset: Int, bytes: Int, output: ByteBuffer): Int
    external fun close(handle: Long)
}

@OptIn(UnstableApi::class)
internal class GuardedDtsRenderer(
    handler: Handler,
    listener: AudioRendererEventListener,
    sink: AudioSink,
    private val output: SurroundPreview.Output,
    private val stock: StockAudioDecoder,
    private val guardFor: (Format) -> SurroundGuard?,
) : DecoderAudioRenderer<CinemaDecoder>(handler, listener, sink) {
    private val stereo = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW)
        .setPcmEncoding(C.ENCODING_PCM_16BIT).setSampleRate(48_000).setChannelCount(2).build()

    override fun getName() = "GuardedFfmpegAudioRenderer"
    override fun supportsFormatInternal(format: Format) = stock.support(format)
    override fun supportsMixedMimeTypeAdaptation() = androidx.media3.exoplayer.RendererCapabilities.ADAPTIVE_NOT_SEAMLESS

    override fun createDecoder(format: Format, cryptoConfig: CryptoConfig?): CinemaDecoder {
        // The same route decision must be used by DtsCoreStream before it keeps any extensions.
        val guard = guardFor(format) ?: return stock.create(format, cryptoConfig)
        return when {
            accepts(format) -> GuardedDtsDecoder(format.channelCount, output, guard)
            acceptsTrueHd(format) -> GuardedTrueHdDecoder(output, guard)
            else -> stock.create(format, cryptoConfig)
        }
    }

    override fun getOutputFormat(decoder: CinemaDecoder) =
        if (decoder is SurroundPcmDecoder) stereo else stock.format(decoder)

    override fun onStarted() {
        super.onStarted()
        output.playback(true)
    }

    override fun onStopped() {
        output.playback(false)
        super.onStopped()
    }

    override fun onPositionReset(positionUs: Long, joining: Boolean) {
        super.onPositionReset(positionUs, joining)
        // SimpleDecoder.flush() is final. Do not wait for the next compressed packet.
        output.flushed()
    }

    companion object {
        private fun supportedPcmSource(format: Format) = format.cryptoType == C.CRYPTO_TYPE_NONE &&
            format.drmInitData == null && format.sampleRate == 48_000

        // DtsCoreStream uses only this predicate. TrueHD never goes through the core parser.
        fun accepts(format: Format) = format.sampleMimeType == MimeTypes.AUDIO_DTS &&
            (format.channelCount == 6 || format.channelCount == 8) && supportedPcmSource(format)

        fun acceptsTrueHd(format: Format) = format.sampleMimeType == MimeTypes.AUDIO_TRUEHD &&
            format.channelCount == 8 && supportedPcmSource(format)
    }
}

/**
 * The compatibility decoder consumes the core of every packet in parallel with HD.
 * Both contexts advance at the same PTS. Only one result is submitted to Media3,
 * so a one-way fallback needs neither a seek nor a second audio clock.
 */
@OptIn(UnstableApi::class)
internal class GuardedDtsDecoder(
    declared: Int,
    route: SurroundPreview.Output,
    guard: SurroundGuard = SurroundGuard(),
) : SurroundPcmDecoder(declared, route, guard) {
    private val policy = if (declared == 8) guard.hdPolicy else DtsContinuity(false)
    private val packet = DtsAccessUnit()
    private val core = ByteBuffer.allocateDirect(131072).order(ByteOrder.LITTLE_ENDIAN)
    private val hd = ByteBuffer.allocateDirect(131072).order(ByteOrder.LITTLE_ENDIAN)
    private var coreHandle = 0L
    private var hdHandle = 0L

    override fun getName() = "ffmpegLavc60.3.100-dca-guarded"

    override fun closeCodec() {
        if (coreHandle != 0L) GuardedDtsNative.close(coreHandle)
        if (hdHandle != 0L) GuardedDtsNative.close(hdHandle)
        coreHandle = 0
        hdHandle = 0
    }

    override fun decodePacket(
        data: ByteBuffer, timeUs: Long, output: SimpleDecoderOutputBuffer,
    ): DecoderException? {
        packet.read(data)
        if (packet.coreSize == 0) return GuardedDecodeException(guard, "DTS access unit has no safe core")
        val startNs = System.nanoTime()
        if (coreHandle == 0L) coreHandle = GuardedDtsNative.open()
        val coreResult = GuardedDtsNative.decode(coreHandle, data, data.position(), packet.coreSize, core)
        guard.coreTime(System.nanoTime() - startNs)
        val bytes = coreResult and 0xffffff
        if ((coreResult ushr 24) !in 2..3 || bytes !in 12..core.capacity() || bytes % 12 != 0) {
            stats.lastCode = coreResult
            return GuardedDecodeException(guard, "DTS core could not be decoded safely ($coreResult)")
        }
        val frames = bytes / 12
        var layout = coreResult ushr 24
        var source = core
        if (policy.tryExtension(packet.extension)) {
            val hdStart = System.nanoTime()
            if (hdHandle == 0L) hdHandle = GuardedDtsNative.open()
            val result = GuardedDtsNative.decode(hdHandle, data, data.position(), data.remaining(), hd)
            guard.hdTime(System.nanoTime() - hdStart)
            val hdBytes = result and 0xffffff
            val hdFrames = if (hdBytes in 16..hd.capacity() && hdBytes % 16 == 0) hdBytes / 16 else 0
            if (policy.acceptHd(result ushr 24, hdFrames, frames)) {
                source = hd
                layout = 1
            } else {
                stats.lastCode = result
            }
        }
        if (policy.locked) {
            if (hdHandle != 0L) {
                GuardedDtsNative.close(hdHandle)
                hdHandle = 0
            }
            stats.fallback = 1
        }
        return render(source, frames, layout, timeUs, output)
    }
}

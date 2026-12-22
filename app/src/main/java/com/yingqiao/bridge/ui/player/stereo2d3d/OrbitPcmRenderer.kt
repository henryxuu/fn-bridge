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
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DecoderAudioRenderer
import com.yingqiao.bridge.data.repository.LocalDemo
import java.nio.ByteBuffer
import java.nio.ByteOrder

// Only the app's own interleaved master establishes FL FR FC LFE BL BR SL SR.
// Other eight-channel PCM sources may carry heights or a different channel order.
internal fun isOrbitAsset(trusted: Boolean, uri: String): Boolean =
    trusted && uri == LocalDemo.ORBIT_URL

@OptIn(UnstableApi::class)
internal fun acceptsOrbitPcm(format: Format): Boolean =
    acceptsOrbitPcm(format.sampleMimeType, format.pcmEncoding, format.sampleRate, format.channelCount,
        format.cryptoType == C.CRYPTO_TYPE_NONE && format.drmInitData == null)

@OptIn(UnstableApi::class)
internal fun acceptsOrbitPcm(mime: String?, encoding: Int, rate: Int, channels: Int, clear: Boolean): Boolean =
    clear && mime == MimeTypes.AUDIO_RAW && encoding == C.ENCODING_PCM_16BIT && rate == 48_000 && channels == 8

@OptIn(UnstableApi::class)
internal class OrbitPcmRenderer(
    handler: Handler,
    listener: AudioRendererEventListener,
    sink: AudioSink,
    private val output: SurroundPreview.Output,
    private val route: AudioDecodeRoute,
) : DecoderAudioRenderer<SurroundPcmDecoder>(handler, listener, sink) {
    private val stereo = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW)
        .setPcmEncoding(C.ENCODING_PCM_16BIT).setSampleRate(48_000).setChannelCount(2).build()

    override fun getName() = "OrbitPcmRenderer"

    override fun supportsFormatInternal(format: Format) =
        if (route.orbit && route.admits(format) && sinkSupportsFormat(stereo)) C.FORMAT_HANDLED
        else C.FORMAT_UNSUPPORTED_SUBTYPE

    override fun createDecoder(format: Format, cryptoConfig: CryptoConfig?): SurroundPcmDecoder {
        if (!route.orbit || cryptoConfig != null) throw DecoderException("Invalid Orbit source")
        val guard = route.decoder(format) ?: throw DecoderException("Unsupported Orbit PCM")
        return OrbitPcmDecoder(output, guard)
    }

    override fun getOutputFormat(decoder: SurroundPcmDecoder) = stereo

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
        output.flushed()
    }
}

private const val FRAME_BYTES = 8 * 2

/** A packet is a whole number of little-endian PCM16 frames. Bound malformed input
 * before allocating the stereo output, and never widen the caller's buffer range. */
internal fun orbitPcmPayload(data: ByteBuffer): ByteBuffer? {
    val bytes = data.remaining()
    if (bytes !in FRAME_BYTES..(48_000 * FRAME_BYTES) || bytes % FRAME_BYTES != 0) return null
    return (if (data.position() == 0) data else data.slice()).order(ByteOrder.LITTLE_ENDIAN)
}

@OptIn(UnstableApi::class)
private class OrbitPcmDecoder(output: SurroundPreview.Output, guard: SurroundGuard) :
    SurroundPcmDecoder(8, output, guard) {
    override fun getName() = "orbit-pcm16-guarded"
    override fun closeCodec() = Unit

    override fun decodePacket(
        data: ByteBuffer, timeUs: Long, output: SimpleDecoderOutputBuffer,
    ): DecoderException? {
        val pcm = orbitPcmPayload(data) ?: return GuardedDecodeException(guard, "Invalid Orbit PCM frame boundary")
        return render(pcm, pcm.remaining() / FRAME_BYTES, 1, timeUs, output)
    }
}

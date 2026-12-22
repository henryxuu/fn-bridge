package androidx.media3.decoder.ffmpeg

import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.CryptoConfig
import androidx.media3.decoder.DecoderException
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.decoder.SimpleDecoder
import androidx.media3.decoder.SimpleDecoderOutputBuffer

// Package-local adapter to the pinned Jellyfin 1.6.1+1 renderer. FfmpegAudioDecoder
// isn't public. Delegate its format and creation policies rather than copying them.
@OptIn(UnstableApi::class)
internal typealias CinemaDecoder = SimpleDecoder<DecoderInputBuffer, SimpleDecoderOutputBuffer, out DecoderException>

@OptIn(UnstableApi::class)
internal class StockAudioDecoder(private val renderer: FfmpegAudioRenderer) {
    fun support(format: Format) = renderer.supportsFormatInternal(format)
    fun create(format: Format, cryptoConfig: CryptoConfig?): CinemaDecoder =
        renderer.createDecoder(format, cryptoConfig)
    fun format(decoder: CinemaDecoder): Format = renderer.getOutputFormat(decoder as FfmpegAudioDecoder)
}

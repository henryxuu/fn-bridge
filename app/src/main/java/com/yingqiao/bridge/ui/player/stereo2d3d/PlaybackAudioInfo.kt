package com.yingqiao.bridge.ui.player.stereo2d3d

/** Observed at the decoder input and PCM output. Neither value describes the physical headset. */
data class PlaybackAudioInfo(
    val receivedCodec: String = "",
    val receivedChannels: Int = 0,
    val outputChannels: Int = 0,
)

/** One instance per Media3 player. A track change may reuse the same output. */
internal class PlaybackAudioMonitor(private val onChanged: (PlaybackAudioInfo) -> Unit) {
    private var activeOutputs = 0
    private var info = PlaybackAudioInfo()
        set(value) {
            if (field == value) return
            field = value
            onChanged(value)
        }

    fun input(codec: String, channels: Int) {
        info = info.copy(receivedCodec = codec, receivedChannels = channels.coerceAtLeast(0))
    }

    fun outputInitialized(linearPcm: Boolean, channelMask: Int) {
        activeOutputs++
        // Android positional output masks start at FRONT_LEFT (bit 2).
        // An unspecified mask or a compressed transport is inconclusive.
        val count = if (linearPcm && channelMask > 0 && (channelMask and 3) == 0) channelMask.countOneBits() else 0
        info = info.copy(outputChannels = count)
    }

    fun outputReleased() {
        // DefaultAudioSink may release the previous AudioTrack asynchronously after creating its replacement.
        if (activeOutputs > 0) activeOutputs--
        if (activeOutputs == 0) info = info.copy(outputChannels = 0)
    }

    fun disabled() {
        info = PlaybackAudioInfo()
    }
}

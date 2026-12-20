package com.yingqiao.bridge.platform

import android.media.MediaCodecList
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import java.util.concurrent.ConcurrentHashMap

/** A failed query is different from a successful lookup with no matching codec. */
internal interface OfflineDecoders {
    data class Video(val profiles: Set<Int>, val supportsSize: (Int, Int) -> Boolean?)

    fun video(mime: String): List<Video>?
    fun audio(mime: String): Boolean?
}

/** Offline playback can also use software decoders. Keep the online transcode policy separate. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal object LocalDecoders : OfflineDecoders {
    private val codecs by lazy {
        runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                .filterNot { it.isEncoder || it.name.endsWith(".secure", ignoreCase = true) }
                .flatMap { codec -> codec.supportedTypes.map { it.lowercase() to codec } }
                .groupBy({ it.first }, { it.second })
                // An empty service response is not evidence against every file on the NAS.
                .takeIf { map -> map.keys.any { it.startsWith("video/") } && map.keys.any { it.startsWith("audio/") } }
        }.getOrNull()
    }
    private val videos = ConcurrentHashMap<String, List<OfflineDecoders.Video>>()
    private val audioSupport = ConcurrentHashMap<String, Boolean>()

    override fun video(mime: String): List<OfflineDecoders.Video>? {
        val available = codecs ?: return null
        return videos.getOrPut(mime) {
            available[mime].orEmpty().map { info ->
                val caps = runCatching { info.getCapabilitiesForType(mime) }.getOrNull()
                val profiles = caps?.profileLevels?.map { it.profile }.orEmpty().toSet()
                OfflineDecoders.Video(profiles) { width, height ->
                    runCatching { caps?.videoCapabilities?.isSizeSupported(width, height) }.getOrNull()
                }
            }
        }
    }

    override fun audio(mime: String): Boolean? {
        val available = codecs ?: return null
        return audioSupport.getOrPut(mime) {
            mime in available || FfmpegLibrary.supportsFormat(mime)
        }
    }
}

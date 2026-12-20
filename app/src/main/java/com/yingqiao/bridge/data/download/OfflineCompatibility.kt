package com.yingqiao.bridge.data.download

import android.media.MediaCodecInfo.CodecProfileLevel as Profile
import com.yingqiao.bridge.data.repository.VideoFormatResolver
import com.yingqiao.bridge.domain.model.MediaSourceOption
import com.yingqiao.bridge.domain.model.OfflineNotice
import com.yingqiao.bridge.platform.DeviceCodecCapabilities
import com.yingqiao.bridge.platform.LocalDecoders
import com.yingqiao.bridge.platform.OfflineDecoders

/** Advisory only. No stream request, trial playback or dependence on the NAS transcode result. */
internal object OfflineCompatibility {
    private val containers = setOf("mp4", "m4v", "mov", "mkv", "matroska", "webm", "ts", "m2ts", "mpegts")
    private val tenBitProfiles = mapOf(
        "video/avc" to setOf(Profile.AVCProfileHigh10, Profile.AVCProfileHigh422, Profile.AVCProfileHigh444),
        "video/hevc" to setOf(Profile.HEVCProfileMain10, Profile.HEVCProfileMain10HDR10, Profile.HEVCProfileMain10HDR10Plus),
        "video/av01" to setOf(Profile.AV1ProfileMain10, Profile.AV1ProfileMain10HDR10, Profile.AV1ProfileMain10HDR10Plus),
        "video/x-vnd.on2.vp9" to setOf(Profile.VP9Profile2, Profile.VP9Profile2HDR, Profile.VP9Profile2HDR10Plus),
    )

    fun check(source: MediaSourceOption, decoders: OfflineDecoders = LocalDecoders): OfflineNotice? {
        val video = runCatching { checkVideo(source, decoders) }.getOrDefault(OfflineNotice.UNKNOWN_DEVICE)
        if (video?.risk == true) return video

        // One usable track is enough. Missing metadata does not prove that a file has no sound.
        val audio = source.audio.map { track ->
            audioMime(track.codecName)?.let { runCatching { decoders.audio(it) }.getOrNull() }
        }
        if (audio.isNotEmpty() && audio.all { it == false }) return OfflineNotice.AUDIO_DECODER
        if (video != null) return video
        val extension = source.fileName.substringAfterLast('.', "").lowercase()
        if (extension !in containers && source.wrapper.lowercase() !in containers) return OfflineNotice.UNKNOWN_CONTAINER
        return if (true in audio) null else OfflineNotice.UNKNOWN_AUDIO
    }

    private fun checkVideo(source: MediaSourceOption, decoders: OfflineDecoders): OfflineNotice? {
        val mime = DeviceCodecCapabilities.normalizeMimeType(source.codecName) ?: return OfflineNotice.UNKNOWN_VIDEO
        val profile = source.profile.lowercase().filter { it.isLetterOrDigit() }
        if (source.width <= 0 || source.height <= 0 || source.dvProfile > 0 || mime == "video/dolby-vision" ||
            profile.contains("422") || profile.contains("444") ||
            VideoFormatResolver.isMultiView(source.fileName, source.codecName)) {
            return OfflineNotice.UNKNOWN_VIDEO
        }
        val depth = when {
            profile.startsWith("high10") || profile == "hi10p" || profile == "main10" -> 10
            source.bitDepth > 0 -> source.bitDepth
            mime == "video/avc" && profile in setOf("baseline", "constrainedbaseline", "main", "high") -> 8
            mime == "video/hevc" && profile == "main" -> 8
            else -> return OfflineNotice.UNKNOWN_VIDEO
        }
        val profiles = when (depth) {
            8 -> null
            10 -> tenBitProfiles[mime] ?: return OfflineNotice.UNKNOWN_VIDEO
            else -> return OfflineNotice.UNKNOWN_VIDEO
        }

        // Size and profile must match on the same decoder. Partial information stays inconclusive.
        val candidates = decoders.video(mime) ?: return OfflineNotice.UNKNOWN_DEVICE
        if (candidates.isEmpty()) return OfflineNotice.VIDEO_DECODER
        var incomplete = false
        var sizeFits = false
        for (decoder in candidates) {
            when (decoder.supportsSize(source.width, source.height)) {
                false -> continue
                null -> { incomplete = true; continue }
                true -> sizeFits = true
            }
            if (profiles == null || decoder.profiles.any { it in profiles }) return null
            if (decoder.profiles.isEmpty()) incomplete = true
        }
        return when {
            incomplete -> OfflineNotice.UNKNOWN_DEVICE
            sizeFits -> OfflineNotice.VIDEO_PROFILE
            else -> OfflineNotice.VIDEO_SIZE
        }
    }

    private fun audioMime(codec: String): String? = when (codec.trim().lowercase()) {
        "aac", "mp4a", "aac_latm" -> "audio/mp4a-latm"
        "ac3", "ac-3" -> "audio/ac3"
        "eac3", "e-ac-3", "ec-3" -> "audio/eac3"
        "dts", "dca", "dts-hd", "dtshd" -> "audio/vnd.dts"
        "truehd", "true-hd" -> "audio/true-hd"
        "mp3" -> "audio/mpeg"
        "flac", "opus", "vorbis" -> "audio/${codec.trim().lowercase()}"
        else -> null
    }
}

package com.yingqiao.bridge.data.download

import android.media.MediaCodecInfo.CodecProfileLevel as Profile
import com.yingqiao.bridge.data.remote.FntvApi
import com.yingqiao.bridge.data.repository.VideoFormatResolver
import com.yingqiao.bridge.domain.model.MediaSourceOption
import com.yingqiao.bridge.domain.model.OfflineNotice
import com.yingqiao.bridge.platform.DeviceCodecCapabilities
import com.yingqiao.bridge.platform.LocalDecoders
import com.yingqiao.bridge.platform.OfflineDecoders

/** Only use the original's existing stream list and local playback paths. */
internal object OfflineCompatibility {
    private val containers = setOf("mp4", "m4v", "mov", "mkv", "matroska", "webm", "ts", "m2ts", "mpegts")
    private val tenBitProfiles = mapOf(
        "video/avc" to setOf(Profile.AVCProfileHigh10, Profile.AVCProfileHigh422, Profile.AVCProfileHigh444),
        "video/hevc" to setOf(Profile.HEVCProfileMain10, Profile.HEVCProfileMain10HDR10, Profile.HEVCProfileMain10HDR10Plus),
        "video/av01" to setOf(Profile.AV1ProfileMain10, Profile.AV1ProfileMain10HDR10, Profile.AV1ProfileMain10HDR10Plus),
        "video/x-vnd.on2.vp9" to setOf(Profile.VP9Profile2, Profile.VP9Profile2HDR, Profile.VP9Profile2HDR10Plus),
    )

    /** The catalogue collapses video tracks by file. Never infer a block from its first track. */
    fun assess(source: MediaSourceOption, streams: FntvApi.StreamList, decoders: OfflineDecoders = LocalDecoders): OfflineNotice? =
        confirmedBlock(streams, source.mediaGuid, decoders) ?: check(source, decoders)

    // Only exact codec identifiers qualify. Size/profile reports, vendor aliases, unknown tracks,
    // MV-HEVC's separate player and Dolby Vision's HEVC fallback remain advisory.
    private val plainVideo = setOf("h264", "h.264", "avc", "avc1", "h265", "h.265", "hevc", "hev1", "hvc1",
        "av1", "av01", "vp8", "vp9", "vp09", "mpeg4", "mpeg2video")
    private val plainAudio = setOf("aac", "mp3", "flac", "opus", "vorbis")

    fun confirmedBlock(
        streams: FntvApi.StreamList, fileId: String, decoders: OfflineDecoders = LocalDecoders,
    ): OfflineNotice? {
        val file = streams.originalFor(fileId) ?: return null
        val name = file.fileName.ifBlank { file.path }
        if (file.guid.isBlank() && (name.isBlank() || file.size <= 0)) return null
        // A track with no owner in a multi-file listing might be a usable alternative.
        fun possible(id: String) = id.isBlank() || id == fileId
        fun identified(id: String) = id == fileId || (id.isBlank() && streams.singleFile)
        val videos = streams.videoStreams.filter { possible(it.mediaGuid) }
        if (videos.isEmpty() || videos.any { !identified(it.mediaGuid) || it.dvProfile > 0 ||
                VideoFormatResolver.isMultiView(name, it.codecName) }) return null
        if (videos.all { track ->
                val codec = track.codecName.trim().lowercase()
                val mime = DeviceCodecCapabilities.normalizeMimeType(codec)
                track.guid.isNotBlank() && track.width > 0 && track.height > 0 &&
                    codec in plainVideo && mime != null && runCatching { decoders.video(mime) }.getOrNull()?.isEmpty() == true
            }) return OfflineNotice.NO_VIDEO_PATH

        // The audio probe includes FFmpeg. Compressed surround formats may have a core track
        // or an alternative output path, so absence of a matching MIME alone isn't conclusive.
        val audio = streams.audioStreams.filter { possible(it.mediaGuid) }
        if (audio.isNotEmpty() && audio.all { track ->
                val codec = track.codecName.trim().lowercase()
                val mime = audioMime(codec)
                identified(track.mediaGuid) && track.guid.isNotBlank() && codec in plainAudio &&
                    mime != null && runCatching { decoders.audio(mime) }.getOrNull() == false
            }) return OfflineNotice.NO_AUDIO_PATH
        return null
    }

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

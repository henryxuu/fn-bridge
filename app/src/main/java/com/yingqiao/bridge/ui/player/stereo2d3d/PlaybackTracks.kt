package com.yingqiao.bridge.ui.player.stereo2d3d

import com.yingqiao.bridge.domain.model.AudioTrack
import com.yingqiao.bridge.domain.model.SubtitleTrack
import java.util.Locale

// fnOS sorts its streams independently of their order inside Matroska.
internal fun trackLanguage(code: String): String =
    when (val language = code.trim().lowercase().substringBefore('-').substringBefore('_')) {
        "", "und", "mul", "zxx" -> ""
        "zho", "chi", "chs", "cht", "cmn" -> "zh"
        "jpn" -> "ja"
        "eng" -> "en"
        "kor" -> "ko"
        "ger", "deu" -> "de"
        "fre", "fra" -> "fr"
        "spa" -> "es"
        "ita" -> "it"
        "por" -> "pt"
        "rus" -> "ru"
        else -> language
    }

private fun label(title: String, language: String): String {
    val name = title.trim().lowercase(Locale.ROOT)
    return when {
        name.equals(language.trim(), true) || name.startsWith("字幕 ") || name.startsWith("音轨 ") -> ""
        else -> name
    }
}

private fun subtitleType(format: String): String = when (val type = format.lowercase()) {
    "sup", "pgs", "hdmv_pgs_subtitle", "application/pgs", "application/x-pgs" -> "pgs"
    "srt", "subrip", "application/x-subrip", "application/subrip" -> "srt"
    "ass", "ssa", "text/x-ssa", "text/x-ass" -> "ass"
    "vtt", "webvtt", "text/vtt", "application/x-mp4-vtt" -> "vtt"
    "dvd_subtitle", "vobsub", "application/vobsub" -> "vobsub"
    "", "application/x-media3-cues" -> ""
    else -> type
}

internal data class EmbeddedSubtitleRequest(
    val enabled: Boolean = false,
    val preferredIndex: Int = -1,
    val preferredLanguage: String = "",
    val preferredLabel: String = "",
    val preferredFormat: String = "",
    val bitmap: Boolean = false,
) {
    fun match(formats: List<SubtitleTrack?>): Int? {
        val language = trackLanguage(preferredLanguage)
        val title = label(preferredLabel, preferredLanguage)
        val codec = subtitleType(preferredFormat)
        val picture = bitmap || codec in pictureTypes
        return formats.indices.filter { index ->
            val f = formats[index] ?: return@filter false
            val lang = trackLanguage(f.language)
            language.isBlank() || lang.isBlank() || language == lang
        }.maxWithOrNull(
            compareBy<Int> { language.isNotBlank() && language == trackLanguage(formats[it]!!.language) }
                .thenBy { label(formats[it]!!.title, formats[it]!!.language) == title }
                .thenBy { codec.isNotBlank() && subtitleType(formats[it]!!.format) == codec }
                .thenBy { (subtitleType(formats[it]!!.format) in pictureTypes) == picture }
                .thenBy { it == preferredIndex },
        )
    }

    private companion object {
        val pictureTypes = setOf("pgs", "vobsub", "dvb_subtitle", "application/dvbsubs")
    }
}

private fun codec(value: String) = value.lowercase().filter(Char::isLetterOrDigit)
    .removeSuffix("atmos")

private fun audioRank(wanted: AudioTrack, actual: AudioTrack, sameIndex: Boolean): Int {
    val lang = trackLanguage(wanted.language)
    val actualLang = trackLanguage(actual.language)
    if (lang.isNotEmpty() && actualLang.isNotEmpty() && lang != actualLang) return -1
    val title = label(wanted.title, wanted.language)
    val actualTitle = label(actual.title, actual.language)
    return (if (lang.isNotBlank() && lang == actualLang) 32 else 0) +
        (if (title == actualTitle && title.isNotEmpty()) 16 else 0) +
        (if (wanted.channels > 0 && wanted.channels == actual.channels) 8 else 0) +
        (if (wanted.codecName.isNotBlank() && codec(wanted.codecName) == codec(actual.codecName)) 4 else 0) +
        (if (title == actualTitle) 2 else 0) + (if (sameIndex) 1 else 0)
}

internal fun matchAudioTrack(formats: List<AudioTrack?>, index: Int, track: AudioTrack): Int? {
    if (track.guid.startsWith(LOCAL_AUDIO_GUID_PREFIX)) {
        return formats.indexOfFirst { it?.guid == track.guid }.takeIf { it >= 0 }
    }
    return formats.mapIndexedNotNull { i, f ->
        val rank = f?.let { audioRank(track, it, i == index) } ?: -1
        if (rank >= 0) i to rank else null
    }.maxByOrNull { it.second }?.first
}

/** Keep file order for live selection and server IDs for reporting. Pair a named
 * commentary/dub first so an anonymous stream cannot take its ID. */
internal fun playableAudioTracks(server: List<AudioTrack>, decoded: List<AudioTrack>): List<AudioTrack> {
    val candidates = server.flatMapIndexed { i, wanted ->
        decoded.mapIndexedNotNull { j, actual ->
            val rank = audioRank(wanted, actual, actual.guid == "$LOCAL_AUDIO_GUID_PREFIX$i")
            if (rank < 0) null else Triple(i, j, rank)
        }
    }.sortedByDescending { it.third }
    val assigned = mutableSetOf<Int>()
    val matches = mutableMapOf<Int, AudioTrack>()
    for ((i, j) in candidates) {
        if (j !in matches && assigned.add(i)) matches[j] = server[i]
    }
    return decoded.mapIndexed { j, actual ->
        val source = matches[j] ?: return@mapIndexed actual
        source.copy(
            title = actual.title.ifBlank { source.title },
            language = actual.language.ifBlank { source.language },
            codecName = actual.codecName.ifBlank { source.codecName },
            channels = actual.channels.takeIf { it > 0 } ?: source.channels,
            sampleRate = actual.sampleRate.takeIf { it > 0 } ?: source.sampleRate,
            layout = source.layout.takeIf { source.channels == actual.channels }.orEmpty(),
        )
    }
}

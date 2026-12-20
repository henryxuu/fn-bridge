package com.yingqiao.bridge.ui.common

import com.yingqiao.bridge.domain.model.AudioTrack

internal fun languageName(code: String): String = when (code.trim().lowercase().substringBefore('-').substringBefore('_')) {
    "zh", "chi", "zho", "chs", "cht", "cmn" -> "中文"
    "yue" -> "粤语"
    "ja", "jpn" -> "日语"
    "ko", "kor" -> "韩语"
    "en", "eng" -> "英语"
    "de", "deu", "ger" -> "德语"
    "fr", "fra", "fre" -> "法语"
    "es", "spa" -> "西班牙语"
    "und", "mul", "zxx", "unknown", "n/a", "null", "" -> ""
    else -> code.trim()
}

internal fun channelCountLabel(count: Int): String = when {
    count == 1 -> "单声道"
    count == 2 -> "双声道"
    count > 2 -> "$count 声道"
    else -> ""
}

// The layout is explicit file metadata. A channel count alone never implies 5.1 or 7.1.
private val numericLayout = Regex("""(\d\.\d(?:\.\d)?)(?:\([^()]+\))?""")

private fun AudioTrack.sourceChannels(expanded: Boolean = false): String {
    val value = layout.trim().lowercase()
    val name = numericLayout.matchEntire(value)?.groupValues?.get(1)
    val expected = when (value) {
        "mono" -> 1
        "stereo" -> 2
        else -> name?.filter(Char::isDigit)?.sumOf { it.digitToInt() } ?: 0
    }
    if (expected == 0 || channels > 0 && channels != expected) return channelCountLabel(channels)
    return if (expanded && name != null) value else name ?: channelCountLabel(expected)
}

private fun codecLabel(codec: String): String = when (val label = codec.trim().uppercase()) {
    "UNKNOWN", "X-UNKNOWN", "AUDIO/X-UNKNOWN", "N/A", "NULL" -> ""
    "EAC3", "EC-3" -> "E-AC-3"
    "AC3" -> "AC-3"
    "TRUEHD" -> "TrueHD"
    else -> label
}

internal fun audioSummary(tracks: List<AudioTrack>): String {
    if (tracks.isEmpty()) return ""
    val count = "${tracks.size} 条音轨"
    val track = tracks.singleOrNull() ?: tracks.singleOrNull { it.isDefault } ?: return count
    val description = listOf(languageName(track.language), track.sourceChannels())
        .filter { it.isNotBlank() }.joinToString(" ").ifBlank { codecLabel(track.codecName) }
    return when {
        description.isBlank() -> count
        tracks.size == 1 -> description
        else -> "$count · 原片默认$description"
    }
}

internal fun AudioTrack.sourceAudioLabel(): String =
    listOf(languageName(language), codecLabel(codecName), sourceChannels())
        .filter { it.isNotBlank() }.joinToString(" · ")

internal fun AudioTrack.sourceAudioDetails(): String {
    // The stream API repeats the raw language code in title when no title is available.
    val name = title.trim().takeUnless { it.equals(language.trim(), ignoreCase = true) ||
        languageName(it).isBlank() }
    return listOfNotNull(
        languageName(language), name, codecLabel(codecName), sourceChannels(expanded = true),
        if (sampleRate > 0) "$sampleRate Hz" else null, if (isDefault) "默认" else null,
    ).filter { it.isNotBlank() }.distinct().joinToString(" · ").ifBlank { "暂未获取" }
}

internal fun receivedAudioLabel(codec: String, channels: Int): String =
    listOf(codecLabel(codec), channelCountLabel(channels)).filter { it.isNotBlank() }.joinToString(" · ")

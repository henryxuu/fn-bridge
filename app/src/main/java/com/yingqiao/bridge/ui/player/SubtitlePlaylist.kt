package com.yingqiao.bridge.ui.player

import com.yingqiao.bridge.domain.model.SubtitleTrack
import com.yingqiao.bridge.ui.player.stereo2d3d.trackLanguage
import java.net.URI
import kotlin.math.roundToLong

internal data class HlsSubtitleSegment(
    val startMs: Long,
    val durationMs: Long,
    val url: String,
)

private val attributes = Regex("""([A-Za-z0-9-]+)=(?:"([^"]*)"|([^,]+))""")

internal fun findSubtitlePlaylistUrl(master: String, masterUrl: String, track: SubtitleTrack?): String? {
    val entries = master.lineSequence().map { it.trim() }
        .filter { it.startsWith("#EXT-X-MEDIA:", ignoreCase = true) }
        .map { line ->
            attributes.findAll(line).associate { m ->
                m.groupValues[1].uppercase() to (m.groups[2]?.value ?: m.groupValues[3]).trim()
            }
        }.filter { it["TYPE"].equals("SUBTITLES", true) && !it["URI"].isNullOrBlank() }.toList()
    val lang = trackLanguage(track?.language.orEmpty())
    val name = track?.title?.trim().orEmpty()
    val entry = entries.maxWithOrNull(
        compareBy<Map<String, String>> { lang.isNotEmpty() && trackLanguage(it["LANGUAGE"].orEmpty()) == lang }
            .thenBy { name.isNotBlank() && it["NAME"].equals(name, true) }
            .thenBy { it["DEFAULT"].equals("YES", true) }
    ) ?: return null
    return resolveUrl(masterUrl, entry.getValue("URI"))
}

/** Preserve fractional milliseconds until each boundary. Rounding each EXTINF
 * separately can move the last cue by seconds in a feature-length program. */
internal fun parseSubtitleSegments(playlist: String, playlistUrl: String): List<HlsSubtitleSegment> {
    val segments = mutableListOf<HlsSubtitleSegment>()
    var elapsedMs = 0.0
    var durationMs: Double? = null
    playlist.lineSequence().forEach { raw ->
        val line = raw.trim()
        when {
            line.startsWith("#EXTINF:", ignoreCase = true) -> {
                durationMs = line.substringAfter(':').substringBefore(',').trim().toDoubleOrNull()
                    ?.times(1_000.0)?.takeIf { it.isFinite() && it >= 1.0 && it < Long.MAX_VALUE - elapsedMs }
            }
            line.isNotEmpty() && !line.startsWith('#') -> {
                val length = durationMs ?: return@forEach
                durationMs = null
                val start = elapsedMs.roundToLong()
                elapsedMs += length
                segments += HlsSubtitleSegment(start, elapsedMs.roundToLong() - start, resolveUrl(playlistUrl, line))
            }
        }
    }
    return segments
}

private fun resolveUrl(base: String, relative: String): String =
    runCatching { URI(base).resolve(relative).toString() }.getOrElse { relative }

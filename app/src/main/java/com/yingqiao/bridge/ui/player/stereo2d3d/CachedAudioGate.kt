package com.yingqiao.bridge.ui.player.stereo2d3d

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.trackselection.MappingTrackSelector.MappedTrackInfo
import com.yingqiao.bridge.data.repository.PlaybackPlan
import com.yingqiao.bridge.domain.model.AudioTrack
import com.yingqiao.bridge.ui.player.cacheTrackMatches
import com.yingqiao.bridge.ui.player.surroundPathVerified

/** One instance per opened local player. Never grant access by menu index or a previous visit. */
internal class CachedAudioGate(private val plan: PlaybackPlan) {
    @Volatile private var allowed: Set<AudioStreamKey> = emptySet()

    fun admits(key: AudioStreamKey) = key in allowed

    fun inspect(streams: List<AudioStreamKey>) {
        if (!plan.isOffline || !plan.surroundPathVerified()) {
            allowed = emptySet()
            return
        }
        val decoded = streams.mapIndexed { index, stream ->
            AudioTrack(
                guid = "$LOCAL_AUDIO_GUID_PREFIX$index", title = "", language = stream.language.orEmpty(),
                codecName = formatAudioCodecLabel(stream.mime), channels = stream.channels, sampleRate = stream.rate,
            )
        }
        allowed = streams.filterIndexed { index, stream ->
            !stream.id.isNullOrBlank() && streams.count { it.id == stream.id } == 1 &&
                plan.cacheTrackMatches(decoded, index)
        }.toSet()
    }
}

/**
 * The main-thread onTracksChanged callback is too late to protect the first DTS packet.
 * Inspect the file's complete audio list on the playback thread before enabling streams.
 * Never override the player's choice, including its defaults and manual track overrides.
 */
@OptIn(UnstableApi::class)
internal class CachedAudioTrackSelector(context: Context, private val gate: CachedAudioGate) :
    DefaultTrackSelector(context) {

    override fun selectAudioTrack(
        mappedTrackInfo: MappedTrackInfo,
        rendererFormatSupports: Array<Array<IntArray>>,
        rendererMixedMimeTypeAdaptationSupports: IntArray,
        params: Parameters,
    ): android.util.Pair<ExoTrackSelection.Definition, Int>? {
        val streams = mutableListOf<AudioStreamKey>()
        fun inspect(groups: TrackGroupArray) {
            for (i in 0 until groups.length) {
                val group = groups[i]
                if (group.type != C.TRACK_TYPE_AUDIO) continue
                for (j in 0 until group.length) streams.add(group.getFormat(j).streamKey())
            }
        }
        for (i in 0 until mappedTrackInfo.rendererCount) inspect(mappedTrackInfo.getTrackGroups(i))
        inspect(mappedTrackInfo.unmappedTrackGroups)
        gate.inspect(streams)
        return super.selectAudioTrack(
            mappedTrackInfo, rendererFormatSupports, rendererMixedMimeTypeAdaptationSupports, params,
        )
    }
}

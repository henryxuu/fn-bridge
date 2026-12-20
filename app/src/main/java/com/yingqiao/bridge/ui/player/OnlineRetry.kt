package com.yingqiao.bridge.ui.player

import com.yingqiao.bridge.data.download.DownloadEntry
import com.yingqiao.bridge.data.download.DownloadStatus
import com.yingqiao.bridge.data.download.OfflineMedia
import com.yingqiao.bridge.data.download.downloadFile
import com.yingqiao.bridge.data.remote.FntvApi
import com.yingqiao.bridge.data.repository.PlaybackPlan
import com.yingqiao.bridge.domain.model.AccountConfig
import kotlinx.coroutines.CancellationException

/** A retry is valid for exactly one owned copy. No account token or URL travels through the UI. */
internal data class OnlineRetry(
    val key: String,
    val itemGuid: String,
    val fileGuid: String,
    val size: Long,
    val positionSec: Int,
) {
    fun matches(plan: PlaybackPlan): Boolean {
        val selected = plan.videoTracks.getOrNull(plan.sourceIndex) ?: return false
        val source = plan.sourceOptions.singleOrNull { it.mediaGuid == fileGuid } ?: return false
        return !plan.isOffline && plan.itemGuid == itemGuid && plan.playInfo.guid == itemGuid &&
            plan.playInfo.mediaGuid == fileGuid && selected.mediaGuid == fileGuid &&
            source.fileSize == size && source.canPlay && source.playError.isBlank()
    }
}

private val retryId = Regex("[a-zA-Z0-9_-]+")

/** Called only from the local error state. The lookup is metadata-only, never a playback URL. */
internal suspend fun onlineRetryFor(
    key: String,
    copy: DownloadEntry?,
    owner: AccountConfig?,
    enabled: Boolean,
    positionSec: Int?,
    catalog: suspend (String) -> FntvApi.StreamList,
): OnlineRetry? {
    if (!enabled || copy == null || owner == null || owner.token.isBlank() ||
        owner.serverGuid.isBlank() || owner.profileGuid.isBlank() ||
        key != OfflineMedia.PREFIX + copy.id || copy.status != DownloadStatus.DONE ||
        !copy.mediaGuid.matches(retryId) || !copy.sourceId.matches(retryId) ||
        !copy.belongsTo(owner.cacheServer, owner.cacheUser)) return null
    val streams = try {
        catalog(copy.mediaGuid)
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: Exception) {
        return null
    }
    val file = streams.downloadFile(copy) ?: return null
    if (file.playError.isNotBlank() || streams.files.count { it.guid == copy.sourceId } > 1) return null
    return OnlineRetry(
        key, copy.mediaGuid, file.guid, file.size,
        positionSec?.takeIf { it >= 0 } ?: copy.positionSec.coerceAtLeast(0),
    )
}

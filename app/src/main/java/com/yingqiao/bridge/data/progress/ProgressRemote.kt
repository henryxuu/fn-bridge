package com.yingqiao.bridge.data.progress

import com.yingqiao.bridge.data.remote.FntvApi
import com.yingqiao.bridge.domain.model.AccountConfig
import com.yingqiao.bridge.platform.AppGraph
import org.json.JSONObject

internal data class RemotePoint(
    val seconds: Int,
    val duration: Int,
    val video: String,
    val audio: String,
    val subtitle: String,
) {
    companion object {
        private fun JSONObject.id(name: String) = optString(name).takeUnless {
            isNull(name) || it.equals("null", ignoreCase = true)
        }.orEmpty()

        /** Missing or malformed timestamps are not evidence of a restart. */
        fun parse(json: JSONObject, key: ProgressKey): RemotePoint? {
            if (key.item.isBlank() || key.file.isBlank() || json.id("guid") != key.item ||
                json.id("media_guid") != key.file) return null
            val item = json.optJSONObject("item")
            if (listOf(json.id("item_guid"), item?.id("guid").orEmpty())
                    .any { it.isNotBlank() && it != key.item }) return null
            val position = json.opt("ts")?.toString()?.toIntOrNull()?.takeIf { it >= 0 } ?: return null
            // JSONObject.optInt silently wraps large numbers into valid-looking durations.
            val duration = item?.opt("duration")?.toString()?.toIntOrNull()?.takeIf { it > 0 }
                ?: json.opt("duration")?.toString()?.toIntOrNull()?.takeIf { it > 0 } ?: 0
            if (duration > 0 && position > duration) return null
            return RemotePoint(if (duration > 0 && position == duration) 0 else position, duration,
                json.id("video_guid"), json.id("audio_guid"), json.id("subtitle_guid"))
        }
    }
}

internal interface ProgressRemote {
    fun active(key: ProgressKey): Boolean
    suspend fun read(key: ProgressKey): RemotePoint?
    suspend fun write(mark: Bookmark, original: RemotePoint): Boolean
}

internal class SessionProgress(
    private val owner: AccountConfig,
    private val api: FntvApi,
    private val connected: () -> Boolean,
) : ProgressRemote {
    override fun active(key: ProgressKey) = owner.serverGuid.isNotBlank() && owner.profileGuid.isNotBlank() &&
        owner.token.isNotBlank() && api.currentToken == owner.token && key.belongsTo(owner) && connected()

    override suspend fun read(key: ProgressKey): RemotePoint? {
        if (!active(key)) return null
        val data = api.resumeInfo(key.item) ?: return null
        return if (active(key)) RemotePoint.parse(data, key) else null
    }

    override suspend fun write(mark: Bookmark, original: RemotePoint): Boolean {
        val duration = original.duration.takeIf { it > 0 } ?: mark.duration
        if (duration <= 0 || !active(mark.key) || (!mark.completed && mark.seconds >= duration)) return false
        // Keep the NAS track selection. A local decoder's track IDs are not NAS track IDs.
        return api.recordPlayStatus(mark.key.item, mark.key.file, original.video, original.audio,
            original.subtitle, if (mark.completed) duration else mark.seconds, duration, cachedPlayback = true)
    }

    companion object {
        fun current(): SessionProgress? {
            val account = AppGraph.currentAccount() ?: return null
            val api = AppGraph.authRepository.currentApi() ?: return null
            return SessionProgress(account, api) {
                account === AppGraph.currentAccount() && api === AppGraph.authRepository.currentApi() &&
                    !AppGraph.configStore.offlineMode && !AppGraph.offline.value && AppGraph.canConnect()
            }
        }
    }
}

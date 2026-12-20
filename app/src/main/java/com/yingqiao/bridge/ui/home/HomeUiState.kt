package com.yingqiao.bridge.ui.home

import com.yingqiao.bridge.domain.model.MediaItem
import com.yingqiao.bridge.domain.model.MediaLibrary
import com.yingqiao.bridge.domain.usecase.withoutPlayback
import com.yingqiao.bridge.domain.model.PlayListItem

data class HomeAccount(
    val accountName: String = "",
    val serverName: String = "",
    val serverHost: String = "",
)

internal data class ConnectionInfo(val address: String = "", val protocol: String = "", val fnId: String? = null)

// The details page may show the endpoint, but never credentials, queries or access paths.
internal fun HomeAccount.connectionInfo(): ConnectionInfo {
    val raw = serverHost.trim()
    if (raw.isEmpty()) return ConnectionInfo()
    val uri = runCatching { java.net.URI(if ("://" in raw) raw else "//$raw") }.getOrNull()
        ?: return ConnectionInfo()
    val host = uri.host?.lowercase() ?: return ConnectionInfo()
    val protocol = uri.scheme?.uppercase().orEmpty()
    if (protocol !in setOf("", "HTTP", "HTTPS") || uri.port > 65535) return ConnectionInfo()
    val candidate = when {
        host == "5ddd.com" || host == "www.5ddd.com" -> uri.path?.trimStart('/')?.substringBefore('/')
        host.endsWith(".fnos.net") -> host.removeSuffix(".fnos.net")
        else -> null
    }
    val fnId = candidate?.takeIf { it.matches(Regex("[a-zA-Z0-9_-]{6,30}")) && it.lowercase() !in setOf("login", "signin") }
    val address = host + if (uri.port >= 0) ":" + uri.port else ""
    return ConnectionInfo(address, protocol, fnId)
}

data class HomeUiState(
    val loading: Boolean = false,
    val refreshing: Boolean = false,
    val continueWatching: List<PlayListItem> = emptyList(),
    val libraries: List<MediaLibrary> = emptyList(),
    val additions: List<MediaItem> = emptyList(),
    val additionsError: String = "",
    val historyError: String = "",
    val error: String = "",
    val account: HomeAccount = HomeAccount(),
) {
    /** The cache position is updated only by local playback or a verified sync. */
    internal fun withLocalHistory(local: List<PlayListItem>, finished: Set<String> = emptySet()): HomeUiState {
        val files = continueWatching.associate { it.guid to it.fileGuid }
        val matched = local.filter { files[it.guid].isNullOrBlank() || files[it.guid] == it.fileGuid }
        val history = (matched + continueWatching).filter { it.guid.isNotBlank() && it.guid !in finished }
            .distinctBy { it.guid }
        return copy(continueWatching = history, additions = additions.withoutPlayback(history))
    }
}

internal fun PlayListItem.hasResumePosition() = tsSec > 0 && (durationSec <= 0 || tsSec < durationSec)

sealed interface HomeEvent {
    data object Refresh : HomeEvent
    data object Logout : HomeEvent
    data object OpenSearch : HomeEvent
    data class OpenItem(val guid: String) : HomeEvent
    data class OpenLibrary(val guid: String, val title: String) : HomeEvent
    data class PlayContinue(val item: PlayListItem) : HomeEvent
}

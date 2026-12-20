package com.yingqiao.bridge.data.remote

import android.util.Base64
import android.util.Log
import com.yingqiao.bridge.domain.model.AudioTrack
import com.yingqiao.bridge.domain.model.CloudStorageInfo
import com.yingqiao.bridge.domain.model.DirectLink
import com.yingqiao.bridge.domain.model.Episode
import com.yingqiao.bridge.domain.model.ItemListPage
import com.yingqiao.bridge.domain.model.MediaItem
import com.yingqiao.bridge.domain.model.MediaLibrary
import com.yingqiao.bridge.domain.model.MediaType
import com.yingqiao.bridge.domain.model.PlayInfo
import com.yingqiao.bridge.domain.model.PlayListItem
import com.yingqiao.bridge.domain.model.Season
import com.yingqiao.bridge.domain.model.StreamFileInfo
import com.yingqiao.bridge.domain.model.StreamInfo
import com.yingqiao.bridge.domain.model.StreamQuality
import com.yingqiao.bridge.domain.model.SubtitleTrack
import com.yingqiao.bridge.domain.model.VideoTrack
import com.yingqiao.bridge.domain.model.Credit
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

data class LoginResult(
    val success: Boolean,
    val baseUrl: String,
    val token: String = "",
    val serverName: String = "",
    val error: String = "",
)

data class PlayLinkOutcome(
    val playLink: String? = null,
    val code: Int = 0,
    val message: String = "",
)

data class StreamTarget(
    val url: String,
    val headers: Map<String, String>,
    val isCloudDirect: Boolean,
    val cloudType: Int,
    val fileName: String,
    val isHls: Boolean = false,
) {
    val isHlsStream: Boolean
        get() = isHls || url.contains(".m3u8", ignoreCase = true)

    // The player chooses its extractor before opening the URL. Switching between
    // an HLS playlist and a progressive file requires reopening the player.
    internal fun compatibleFallback(candidate: StreamTarget?): StreamTarget? =
        candidate?.takeIf { it.isHlsStream == isHlsStream }
}

class FntvApi(
    private val http: FntvHttp,
    private val baseUrl: String,
    private val token: String = "",
    private val accessCookie: String = "",
    private val isFnConnect: Boolean = false,
    private val trustAll: Boolean = false,
) {
    val normalizedBaseUrl: String = baseUrl.trimEnd('/')
    val currentToken: String = token

    fun withSession(newBaseUrl: String, newToken: String, newAccessCookie: String = accessCookie): FntvApi {
        return FntvApi(
            http = http,
            baseUrl = newBaseUrl,
            token = newToken,
            accessCookie = newAccessCookie,
            isFnConnect = isFnConnect,
            trustAll = trustAll,
        )
    }

    suspend fun login(username: String, password: String): LoginResult {
        val v1Body = JSONObject()
            .put("app_name", "trimemedia-web")
            .put("username", username)
            .put("password", password)
        val v1 = call("/v/api/v1/login", "POST", body = v1Body, allowApiRedirect = true)
        if (v1.success) {
            val data = v1.obj()
            val newToken = data?.str("token").orEmpty()
            if (newToken.isNotBlank()) {
                return LoginResult(true, v1.baseUrl.ifBlank { normalizedBaseUrl }, newToken)
            }
        }

        // Newer media servers accept a SHA-256 password on the v2 endpoint.
        val v2Body = JSONObject()
            .put("app_name", "trimemedia-web")
            .put("username", username)
            .put("password", FntvHttp.sha256(password))
        val v2 = call("/v/api/v2/user/loginByPassword", "POST", body = v2Body, allowApiRedirect = true)
        if (v2.success) {
            val data = v2.obj()
            val newToken = data?.str("token").orEmpty()
            if (newToken.isNotBlank()) {
                return LoginResult(true, v2.baseUrl.ifBlank { normalizedBaseUrl }, newToken)
            }
        }

        val message = when {
            v1.tokenInvalid || v2.tokenInvalid -> "影视账号未通过验证。NAS 账号请使用 FN ID 或 HTTPS 安全登录。"
            v1.message.isNotBlank() -> v1.message
            v2.message.isNotBlank() -> v2.message
            else -> "登录失败"
        }
        return LoginResult(false, normalizedBaseUrl, error = message)
    }

    suspend fun getSysConfig(timeoutSeconds: Long = 30): JSONObject? {
        return call("/v/api/v1/sys/config", "GET", timeoutSeconds = timeoutSeconds, allowApiRedirect = timeoutSeconds >= 30).takeIf { it.success }?.obj()
    }

    /** Exchanges a FN Connect OAuth authorization code for a media token. */
    suspend fun auth(code: String): String? {
        val response = call(
            "/v/api/v1/auth",
            "POST",
            body = JSONObject().put("source", "Trim-NAS").put("code", code),
            allowApiRedirect = false,
        )
        return response.takeIf { it.success }?.obj()?.str("token")?.takeIf { it.isNotBlank() }
    }

    suspend fun getUserInfo(timeoutSeconds: Long = 30): ApiEnvelope = call("/v/api/v1/user/info", "GET", timeoutSeconds = timeoutSeconds, allowApiRedirect = timeoutSeconds >= 30)

    suspend fun logout(): ApiEnvelope = call("/v/api/v1/user/logout", "POST", body = JSONObject())

    suspend fun getMediaDbList(): List<MediaLibrary> {
        val response = call("/v/api/v1/mediadb/list", "GET")
        if (!response.success) return emptyList()
        val array = response.array() ?: response.obj()?.arr("list") ?: return emptyList()
        return buildList {
            for (index in 0 until array.length()) {
                val json = array.optJSONObject(index) ?: continue
                add(
                    MediaLibrary(
                        guid = json.str("guid"),
                        title = json.str("title").ifBlank { json.str("name") },
                        category = json.str("category"),
                        poster = json.str("poster"),
                        count = json.int("count").takeIf { it > 0 }
                            ?: json.int("total").takeIf { it > 0 }
                            ?: 0,
                    ),
                )
            }
        }
    }

    suspend fun getMediaSum(): Map<String, Int> {
        val response = call("/v/api/v1/mediadb/sum", "GET")
        val obj = response.obj() ?: return emptyMap()
        return buildMap {
            obj.keys().forEach { key ->
                val value = obj.opt(key)
                if (value is Number) put(key, value.toInt())
            }
        }
    }

    suspend fun getPlayList(): List<PlayListItem> {
        val response = call("/v/api/v1/play/list", "GET")
        if (!response.success) return emptyList()
        val array = response.array() ?: response.obj()?.arr("list") ?: return emptyList()
        return buildList {
            for (index in 0 until array.length()) {
                val json = array.optJSONObject(index) ?: continue
                add(parsePlayListItem(json))
            }
        }
    }

    suspend fun getItemList(
        ancestorGuid: String,
        page: Int = 1,
        pageSize: Int = 60,
        sortColumn: String = "create_time",
        sortType: String = "DESC",
        tags: JSONObject? = null,
        includeFolders: Boolean = true,
        excludeGroupedVideo: Boolean = true,
        parentGuid: String = "",
        videoDirectory: Boolean = false,
    ): ItemListPage {
        val body = JSONObject()
            .put("ancestor_guid", ancestorGuid)
            .put(
                "tags",
                if (videoDirectory) JSONObject().put("type", JSONArray().put("Video"))
                else tags ?: JSONObject().put(
                    "type",
                    JSONArray().apply {
                        put("Movie")
                        put("TV")
                        put("Directory")
                        put("Video")
                    },
                ),
            )
            .put("exclude_grouped_video", if (excludeGroupedVideo) 1 else 0)
            .put("sort_type", sortType)
            .put("sort_column", sortColumn)
            .put("page", page)
            .put("page_size", pageSize)
        if (parentGuid.isNotBlank()) {
            body.put("parent_guid", parentGuid)
        }
        if (!includeFolders && !videoDirectory) {
            body.optJSONObject("tags")?.put("type", JSONArray().apply { put("Movie"); put("TV"); put("Video") })
        }
        val response = call("/v/api/v1/item/list", "POST", body = body)
        if (!includeFolders && !response.success) throw java.io.IOException("无法获取最近添加的影片")
        if (videoDirectory && !response.success) return ItemListPage()
        val data = response.obj() ?: return ItemListPage()
        val list = data.arr("list")
        val items = buildList {
            if (list != null) {
                for (index in 0 until list.length()) {
                    // Skipping an invalid row would turn a non-adjacent video into "next".
                    val json = list.optJSONObject(index)
                    if (json == null) {
                        if (videoDirectory) return ItemListPage()
                        continue
                    }
                    add(parseMediaItem(json))
                }
            }
        }
        return ItemListPage(
            total = data.int("total"),
            list = items,
            mdbName = data.str("mdb_name"),
            dir = data.str("dir"),
        )
    }

    suspend fun search(query: String): List<MediaItem> {
        if (query.isBlank()) return emptyList()
        val response = call("/v/api/v1/search/list", "GET", query = mapOf("q" to query))
        if (!response.success) return emptyList()
        val array = response.array() ?: response.obj()?.arr("list") ?: return emptyList()
        return buildList {
            for (index in 0 until array.length()) {
                val json = array.optJSONObject(index) ?: continue
                add(parseMediaItem(json))
            }
        }
    }

    @Volatile private var genreNames = emptyMap<Int, String>()

    /** Prefer season artwork over a landscape episode still when a poster is absent. */
    internal suspend fun offlineDetail(guid: String): MediaItem? {
        val item = getItemDetail(guid)?.takeIf { it.guid == guid } ?: return null
        if (item.type != MediaType.EPISODE) return item
        if (item.poster.isNotBlank() && item.tvTitle.isNotBlank()) return item
        val parent = item.parentGuid.takeIf { it.matches(Regex("[a-zA-Z0-9_-]+")) }?.let { id ->
            try {
                call("/v/api/v1/item/$id", "GET", timeoutSeconds = 3, allowApiRedirect = false)
                    .obj()?.let(::parseMediaItem)?.takeIf { it.guid == id }
            } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
            catch (_: Exception) { null }
        }
        return item.copy(
            poster = item.poster.ifBlank { parent?.poster.orEmpty() }.ifBlank { item.stillPath },
            tvTitle = item.tvTitle.ifBlank { parent?.tvTitle.orEmpty() }.ifBlank {
                if (parent?.type == MediaType.TV) parent.title else parent?.parentTitle.orEmpty()
            },
        )
    }

    /** Only the item's artwork is needed here. Skip people, seasons, genres and streams. */
    internal suspend fun homeBackdrop(guid: String): String? {
        if (!guid.matches(creditId)) return null
        val result = call("/v/api/v1/item/$guid", "GET", timeoutSeconds = 4, allowApiRedirect = false)
        val data = result.obj()?.takeIf { result.success } ?: return null
        return parseMediaItem(data).takeIf { it.guid == guid }?.stillPath?.takeIf {
            it.startsWith("/") && !it.startsWith("//")
        }
    }

    /** Optional metadata. The account session owns this request and its artwork. */
    internal suspend fun getCredits(guid: String): List<Credit> {
        if (!guid.matches(creditId)) return emptyList()
        return withTimeoutOrNull(3500) {
            try {
                val result = call("/v/api/v1/person/list/$guid", "POST",
                    JSONObject().put("page", 1).put("page_size", 200), timeoutSeconds = 3)
                if (result.success) parseCredits(result.obj()?.arr("list") ?: result.array()) else emptyList()
            } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
            catch (_: Exception) { emptyList() }
        }.orEmpty()
    }

    suspend fun getItemDetail(guid: String): MediaItem? = coroutineScope {
        val data = call("/v/api/v1/item/$guid", "GET").obj() ?: return@coroutineScope null
        val item = parseMediaItem(data)
        val people = async { item.resolveCredits(::getCredits) }
        val ids = data.arr("genres")
        if (ids != null && genreNames.isEmpty()) {
            withTimeoutOrNull(3500) {
                try {
                    val names = call("/v/api/v1/tag/genres", "GET", query = mapOf("lan" to "zh-CN")).array()
                    if (names != null) genreNames = (0 until names.length()).mapNotNull {
                        names.optJSONObject(it)?.let { row -> row.int("id") to row.str("value") }
                    }.toMap()
                } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
                catch (_: Exception) { /* Optional metadata. */ }
            }
        }
        val genres = if (ids == null) emptyList() else (0 until ids.length()).mapNotNull { genreNames[ids.optInt(it)] }
        people.await().copy(genres = genres)
    }

    suspend fun getSeasonList(tvGuid: String): List<Season> {
        val response = call("/v/api/v1/season/list/$tvGuid", "GET")
        if (!response.success) return emptyList()
        val array = response.array() ?: response.obj()?.arr("list") ?: return emptyList()
        return buildList {
            for (index in 0 until array.length()) {
                val json = array.optJSONObject(index) ?: continue
                add(
                    Season(
                        guid = json.str("guid"),
                        title = json.str("title"),
                        parentGuid = json.str("parent_guid"),
                        seasonNumber = json.int("season_number"),
                        episodeNumber = json.int("episode_number"),
                        localNumberOfEpisodes = json.int("local_number_of_episodes"),
                        poster = json.str("poster"),
                    ),
                )
            }
        }
    }

    suspend fun getEpisodeList(seasonGuid: String): List<Episode> {
        val response = call("/v/api/v1/episode/list/$seasonGuid", "GET")
        if (!response.success) return emptyList()
        val array = response.array() ?: response.obj()?.arr("list") ?: return emptyList()
        return buildList {
            for (index in 0 until array.length()) {
                val json = array.optJSONObject(index) ?: continue
                add(
                    Episode(
                        guid = json.str("guid"),
                        title = json.str("title"),
                        tvTitle = json.str("tv_title"),
                        parentGuid = json.str("parent_guid"),
                        parentTitle = json.str("parent_title"),
                        seasonNumber = json.int("season_number"),
                        episodeNumber = json.int("episode_number"),
                        poster = json.str("poster").ifBlank { json.str("still_path") },
                        durationSec = json.int("duration"),
                        watchedTs = json.int("watched_ts").takeIf { it > 0 } ?: json.int("ts"),
                        watched = json.int("watched") == 1,
                        overview = json.str("overview"),
                    ),
                )
            }
        }
    }

    // Ask for the last played file without suggesting a new file. Some servers
    // echo a requested media_guid while returning an item-level timestamp.
    internal suspend fun resumeInfo(item: String): JSONObject? {
        val result = call("/v/api/v1/play/info", "POST", JSONObject().put("item_guid", item),
            allowApiRedirect = false, timeoutSeconds = 3)
        return result.takeIf { it.success && !it.tokenInvalid }?.obj()
    }

    suspend fun getPlayInfo(itemGuid: String, mediaGuid: String = ""): PlayInfo? {
        val body = JSONObject().put("item_guid", itemGuid)
        if (mediaGuid.isNotBlank()) body.put("media_guid", mediaGuid)
        val response = call("/v/api/v1/play/info", "POST", body = body)
        val data = response.obj() ?: return null
        val item = data.obj("item")?.let { parseMediaItem(it) }
        val playConfig = data.obj("play_config")
        return PlayInfo(
            guid = data.str("guid"),
            parentGuid = data.str("parent_guid"),
            grandGuid = data.str("grand_guid"),
            mediaGuid = data.str("media_guid"),
            videoGuid = data.str("video_guid"),
            audioGuid = data.str("audio_guid"),
            subtitleGuid = data.str("subtitle_guid"),
            tsSec = data.int("ts"),
            durationSec = item?.durationSec ?: data.int("duration"),
            type = mediaType(data.str("type")),
            item = item,
            skipOpening = playConfig?.nullableInt("skip_opening"),
            skipEnding = playConfig?.nullableInt("skip_ending"),
        )
    }

    data class StreamList(
        val videoStreams: List<VideoTrack> = emptyList(),
        val audioStreams: List<AudioTrack> = emptyList(),
        val subtitleStreams: List<SubtitleTrack> = emptyList(),
        val files: List<StreamFileInfo> = emptyList(),
    ) {
        // Track order is independent of file order. Only a single file can safely
        // supply a missing media ID. Additional unprobed files are handled by the catalog.
        internal val fileVideos: List<VideoTrack> by lazy {
            val seen = mutableSetOf<String>()
            videoStreams.mapNotNull { track ->
                val id = track.mediaGuid.ifBlank { files.singleOrNull()?.guid.orEmpty() }
                when {
                    id.isBlank() || !seen.add(id) -> null
                    id == track.mediaGuid -> track
                    else -> track.copy(mediaGuid = id)
                }
            }
        }

        internal val singleFile: Boolean
            get() = files.size <= 1 && fileVideos.size <= 1 &&
                (files.isEmpty() || fileVideos.isEmpty() || files[0].guid.isBlank() || files[0].guid == fileVideos[0].mediaGuid)

        /** A stream-local ID alone need not be the library's file ID. Require corroborating evidence. */
        internal fun identifiesOtherFile(requested: String, response: StreamInfo): Boolean {
            val id = response.fileStream?.guid?.takeIf { it.isNotBlank() && it != requested } ?: return false
            return response.videoStream?.mediaGuid == id && files.any { it.guid == id }
        }
    }

    suspend fun getStreamList(itemGuid: String, forDownload: Boolean = false): StreamList {
        val response = call("/v/api/v1/stream/list/$itemGuid", "GET", timeoutSeconds = if (forDownload) 8 else 30)
        if (forDownload && !response.success &&
            (response.httpCode == 0 || response.httpCode == 408 || response.httpCode == 429 || response.httpCode in 500..599))
            throw java.io.IOException("片源服务暂不可用")
        if (forDownload && !response.success) return StreamList()
        val data = response.obj() ?: return StreamList()
        return StreamList(
            videoStreams = parseVideoStreams(data.arr("video_streams")),
            audioStreams = parseAudioStreams(data.arr("audio_streams")),
            subtitleStreams = parseSubtitleStreams(data.arr("subtitle_streams")),
            files = parseFiles(data.arr("files")),
        )
    }

    suspend fun getStream(mediaGuid: String, account: String): StreamInfo? {
        val body = JSONObject()
            .put("media_guid", mediaGuid)
            .put("ip", accountToUuid(account))
            .put("level", 1)
            .put(
                "header",
                // Match official trim_player UA so fnOS signs 115 / cloud / STRM direct
                // links consistently and returns the matching downstream headers.
                JSONObject().put("User-Agent", JSONArray().put(STREAM_USER_AGENT)),
            )
        val response = call("/v/api/v1/stream", "POST", body = body)
        val data = response.obj() ?: return null
        return parseStreamResponse(data)
    }

    /**
     * Asks the media server for a play link. For HDR / 10-bit / 8K sources this
     * starts a server-side transcode (H.264 + SDR) that the SDK player can
     * decode reliably; the plain range URL is used as a fallback.
     */
    suspend fun requestPlayLink(
        itemGuid: String,
        mediaGuid: String,
        videoGuid: String,
        videoEncoder: String,
        resolution: String,
        bitrate: Long,
        startTimestamp: Int,
        audioEncoder: String,
        audioGuid: String,
        subtitleGuid: String,
        channels: Int,
        forcedSdr: Boolean,
    ): String? = requestPlayLinkOutcome(
        itemGuid = itemGuid,
        mediaGuid = mediaGuid,
        videoGuid = videoGuid,
        videoEncoder = videoEncoder,
        resolution = resolution,
        bitrate = bitrate,
        startTimestamp = startTimestamp,
        audioEncoder = audioEncoder,
        audioGuid = audioGuid,
        subtitleGuid = subtitleGuid,
        channels = channels,
        forcedSdr = forcedSdr,
    ).playLink

    suspend fun requestPlayLinkOutcome(
        itemGuid: String,
        mediaGuid: String,
        videoGuid: String,
        videoEncoder: String,
        resolution: String,
        bitrate: Long,
        startTimestamp: Int,
        audioEncoder: String,
        audioGuid: String,
        subtitleGuid: String,
        channels: Int,
        forcedSdr: Boolean,
    ): PlayLinkOutcome {
        val body = JSONObject()
            .put("item_guid", itemGuid)
            .put("media_guid", mediaGuid)
            .put("video_guid", videoGuid)
            .put("video_encoder", videoEncoder)
            .put("resolution", resolution)
            .put("bitrate", bitrate)
            .put("startTimestamp", startTimestamp)
            .put("audio_encoder", audioEncoder)
            .put("audio_guid", audioGuid)
            .put("subtitle_guid", subtitleGuid)
            .put("channels", channels)
            .put("forced_sdr", if (forcedSdr) 1 else 0)
        val response = call("/v/api/v1/play/play", "POST", body = body)
        val data = response.obj()
        val link = data?.str("play_link").orEmpty().takeIf { it.isNotBlank() }
        Log.i("FntvPlayer", "play/play code=${response.code} hasLink=${link != null}")
        return PlayLinkOutcome(
            playLink = link,
            code = response.code,
            message = response.message,
        )
    }

    fun absoluteUrl(path: String): String {
        if (path.startsWith("http://") || path.startsWith("https://")) return path
        val base = normalizedBaseUrl
        return if (path.startsWith("/")) "$base$path" else "$base/$path"
    }

    /**
     * Picks the stream that will actually be played and returns the target
     * (possibly a cloud direct URL) plus the headers needed by the local
     * proxy. The SDK player only accepts a URL, so auth headers are added
     * by [com.yingqiao.bridge.data.remote.LocalPlaybackProxy].
     */
    suspend fun resolveStreamTarget(
        itemGuid: String,
        sourceIndex: Int,
        useNasLocal: Boolean,
        account: String,
    ): Pair<StreamTarget, StreamInfo>? {
        val list = getStreamList(itemGuid)
        if (list.videoStreams.isEmpty()) return null
        val selected = list.videoStreams.getOrNull(sourceIndex) ?: list.videoStreams.first()
        val stream = getStream(selected.mediaGuid, account) ?: return null
        return makeStreamTarget(selected.mediaGuid, stream, list.files, useNasLocal) to stream
    }

    fun makeStreamTarget(
        mediaGuid: String,
        stream: StreamInfo,
        files: List<StreamFileInfo>,
        useNasLocal: Boolean,
    ): StreamTarget {
        return makeStreamTargets(mediaGuid, stream, files, useNasLocal).first
    }

    fun makeStreamTargets(
        mediaGuid: String,
        stream: StreamInfo,
        files: List<StreamFileInfo>,
        useNasLocal: Boolean,
    ): Pair<StreamTarget, StreamTarget?> {
        val listed = files.firstOrNull { it.guid == mediaGuid } ?: files.singleOrNull()?.takeIf { it.guid.isBlank() }
        val scoped = stream.fileStream?.takeIf { listed == null || it.guid.isBlank() || it.guid == mediaGuid }
        val fileName = scoped?.fileName?.takeIf { it.isNotBlank() }
            ?: listed?.fileName?.takeIf { it.isNotBlank() }
            ?: scoped?.path?.takeIf { it.isNotBlank() }
            ?: listed?.path.orEmpty()
        val nasHeaders = linkedMapOf<String, String>()
        nasHeaders["User-Agent"] = FntvHttp.USER_AGENT
        if (token.isNotBlank()) nasHeaders["Authorization"] = token
        val cookie = buildCookieHeader()
        if (cookie.isNotBlank()) nasHeaders["Cookie"] = cookie
        // An unprobed STRM may have no cloud metadata, and its direct URL names the target movie.
        val declaredType = stream.cloudStorageInfo?.type ?: 0
        val isStrm = listOfNotNull(scoped?.fileName, scoped?.path, listed?.fileName, listed?.path)
            .any { it.endsWith(".strm", ignoreCase = true) }
        val cloudType = if (declaredType == 0 && isStrm) CloudStorageInfo.TYPE_STRM else declaredType
        val nasTarget = StreamTarget(
            url = "$normalizedBaseUrl/v/api/v1/media/range/$mediaGuid",
            headers = nasHeaders,
            isCloudDirect = false,
            cloudType = cloudType,
            fileName = fileName,
            isHls = false,
        )
        if (useNasLocal) return nasTarget to null

        val reachableLinks = stream.directLinks.filter { link ->
            link.url.isNotBlank() && !isDeviceUnreachableLoopback(absoluteUrl(link.url.trim()))
        }
        val direct = selectBestDirectLink(reachableLinks)
        if (direct != null) {
            val resolvedUrl = absoluteUrl(direct.url.trim())
            val headers = linkedMapOf<String, String>()
            stream.responseHeaders.forEach { (key, value) ->
                if (value.isNotBlank() && !isHopByHopOrControlledHeader(key)) {
                    headers[key] = value
                }
            }
            val defaultDirectUa = if (cloudType == CloudStorageInfo.TYPE_BAIDU) {
                BAIDU_USER_AGENT
            } else {
                STREAM_USER_AGENT
            }
            headers["User-Agent"] = stream.userAgent.ifBlank { defaultDirectUa }
            if (stream.cloudCookie.isNotBlank()) {
                headers["Cookie"] = stream.cloudCookie
            } else {
                headers.keys.removeAll { it.equals("Cookie", ignoreCase = true) }
            }
            val isHlsLink = direct.isM3u8 || resolvedUrl.contains(".m3u8", ignoreCase = true)
            return StreamTarget(
                url = resolvedUrl,
                headers = headers,
                isCloudDirect = true,
                cloudType = cloudType,
                fileName = fileName,
                isHls = isHlsLink,
            ) to nasTarget
        }
        return nasTarget to null
    }

    suspend fun quitPlayLink(playLink: String) {
        if (playLink.isBlank()) return
        val body = JSONObject()
            .put("req", "media.quit")
            .put("reqid", "1234567890ABCDEF")
            .put("playLink", playLink)
        runCatching { call("/v/api/v1/media/p", "POST", body = body) }
    }

    suspend fun recordPlayStatus(
        itemGuid: String,
        mediaGuid: String,
        videoGuid: String,
        audioGuid: String,
        subtitleGuid: String,
        tsSec: Int,
        durationSec: Int,
        playbackSpeed: Float = 1f,
        playLink: String? = null,
        resolution: String = "",
        bitrate: Long = 0L,
        cachedPlayback: Boolean = false,
    ): Boolean {
        val body = JSONObject(
            buildRecordPlayStatusFields(
                itemGuid = itemGuid,
                mediaGuid = mediaGuid,
                videoGuid = videoGuid,
                audioGuid = audioGuid,
                subtitleGuid = subtitleGuid,
                tsSec = tsSec,
                durationSec = durationSec,
                playbackSpeed = playbackSpeed,
                playLink = playLink,
                resolution = resolution,
                bitrate = bitrate,
            ),
        )
        val extraHeaders = if (itemGuid.isNotBlank() && mediaGuid.isNotBlank()) {
            mapOf("Referer" to "$normalizedBaseUrl/v/video/$itemGuid?media_guid=$mediaGuid")
        } else {
            emptyMap()
        }
        val response = call("/v/api/v1/play/record", "POST", body = body, extraHeaders = extraHeaders,
            allowApiRedirect = !cachedPlayback, timeoutSeconds = if (cachedPlayback) 4 else 30)
        if (!playLink.isNullOrBlank()) {
            Log.i(
                "FntvPlayer",
                "transcode heartbeat ok=${response.success} code=${response.code} ts=$tsSec res=$resolution bps=$bitrate",
            )
        }
        return response.success
    }

    suspend fun setSkipConfig(parentGuid: String, skipStart: Int, skipEnd: Int): Boolean {
        val body = JSONObject()
            .put("parent_guid", parentGuid)
            .put("skip_start", skipStart)
            .put("skip_end", skipEnd)
        return call("/v/api/v1/play/setConfigByItem", "POST", body = body).success
    }

    suspend fun setFavorite(guid: String, favorite: Boolean): Boolean {
        val method = if (favorite) "PUT" else "DELETE"
        return call("/v/api/v1/item/favorite", method, body = JSONObject().put("item_guid", guid)).success
    }

    suspend fun setWatched(guid: String, watched: Boolean): Boolean {
        val method = if (watched) "POST" else "DELETE"
        return call("/v/api/v1/item/watched", method, body = JSONObject().put("item_guid", guid)).success
    }

    suspend fun downloadSubtitle(guid: String, offlineLimit: Long? = null): String? {
        if (offlineLimit != null && !guid.matches(creditId)) return null
        // Subtitle endpoints return SRT/ASS text, not the JSON envelope used by
        // the rest of the API, so this call must bypass ApiEnvelope parsing.
        val outcome = http.call(
            baseUrl = normalizedBaseUrl,
            path = "/v/api/v1/subtitle/dl/$guid",
            method = "GET",
            token = token,
            accessCookie = accessCookie,
            trustAll = trustAll,
            isFnConnect = isFnConnect,
            timeoutSeconds = if (offlineLimit == null) 60 else 8,
            allowApiRedirect = offlineLimit == null,
            maxResponseBytes = offlineLimit?.times(2),
        )
        if (!outcome.isSuccessful) return null
        return decodeSubtitleBody(outcome.body).takeIf { it.isNotBlank() }
    }

    /**
     * fnOS normally returns raw SRT/ASS/WebVTT. Some builds wrap the payload in
     * the usual `{code,data}` envelope, and occasionally base64-encode it. Accept
     * all three so a single track format cannot silently kill subtitles.
     */
    private fun decodeSubtitleBody(body: String): String {
        val trimmed = body.trimStart('\uFEFF', ' ', '\n', '\r')
        if (!trimmed.startsWith("{")) return body
        return runCatching {
            val json = JSONObject(trimmed)
            val data = json.opt("data")
            if (data is String && data.isNotBlank()) {
                val decoded = runCatching {
                    Base64.decode(data, Base64.DEFAULT).toString(Charsets.UTF_8)
                }.getOrNull()
                if (decoded != null &&
                    (decoded.contains("-->") || decoded.contains("[Events]") || decoded.startsWith("WEBVTT"))
                ) {
                    decoded
                } else {
                    data
                }
            } else {
                body
            }
        }.getOrDefault(body)
    }

    /** Fetch an HLS playlist / segment with the same media auth headers. */
    suspend fun fetchText(url: String, headers: Map<String, String>, readTimeoutSeconds: Long = 12L): String? {
        val bytes = http.fetchBytesCancellable(
            url = url,
            headers = headers,
            trustAll = trustAll,
            readTimeoutSeconds = readTimeoutSeconds,
        ) ?: return null
        return bytes.toString(Charsets.UTF_8)
    }

    internal fun fetchPoster(path: String): ByteArray? =
        http.fetchBytes(imageUrl(path), imageHeaders(path), trustAll)

    fun imageUrl(path: String): String {
        if (path.isBlank()) return ""
        if (path.startsWith("http://") || path.startsWith("https://")) return path
        val normalized = if (path.startsWith("/")) path else "/$path"
        return if (normalized.startsWith("/v/api/")) {
            "$normalizedBaseUrl$normalized"
        } else {
            "$normalizedBaseUrl/v/api/v1/sys/img$normalized"
        }
    }

    fun imageHeaders(path: String): Map<String, String> {
        val imageUrl = imageUrl(path)
        val urlPath = runCatching {
            val rawPath = imageUrl.toHttpUrlOrNull()?.encodedPath ?: "/v/api/v1/sys/img$path"
            // For FN Connect (https://5ddd.com/<fnId>/v/api/...), Authx signs `/v/...` without `/<fnId>`.
            val apiIdx = rawPath.indexOf("/v/")
            if (apiIdx > 0) rawPath.substring(apiIdx) else rawPath
        }.getOrElse { "/v/api/v1/sys/img$path" }
        val query = runCatching {
            imageUrl.toHttpUrlOrNull()?.let { url ->
                buildMap {
                    url.queryParameterNames.forEach { name ->
                        url.queryParameterValues(name).firstOrNull()?.let { put(name, it) }
                    }
                }
            } ?: emptyMap()
        }.getOrElse { emptyMap() }
        val headers = linkedMapOf<String, String>()
        headers["User-Agent"] = FntvHttp.USER_AGENT
        headers["Accept"] = "image/avif,image/webp,image/apng,image/*,*/*;q=0.8"
        if (token.isNotBlank()) headers["Authorization"] = token
        headers["Authx"] = run {
            // Authx for image requests uses the same path/query signature.
            val nonce = FntvHttp.randomNonce()
            val timestamp = System.currentTimeMillis()
            val dataMd5 = if (query.isEmpty()) FntvHttp.md5("") else FntvHttp.md5(
                query.entries.sortedBy { it.key }.joinToString("&") { "${it.key}=${it.value}" },
            )
            val sign = FntvHttp.md5(
                listOf(
                    "NDzZTVxnRKP8Z0jXg1VAMonaG8akvh",
                    urlPath,
                    nonce,
                    timestamp.toString(),
                    dataMd5,
                    "16CCEB3D-AB42-077D-36A1-F355324E4237",
                ).joinToString("_"),
            )
            "nonce=$nonce&timestamp=$timestamp&sign=$sign"
        }
        val cookie = buildCookieHeader()
        if (cookie.isNotBlank()) headers["Cookie"] = cookie
        return headers
    }

    fun buildCookieHeader(): String {
        val parts = mutableListOf<String>()
        if (token.isNotBlank()) {
            parts += "Trim-MC-token=$token"
            parts += "authorization=$token"
        }
        if (accessCookie.isNotBlank()) parts += accessCookie
        val merged = parts.joinToString("; ")
        if ((isFnConnect || normalizedBaseUrl.contains("5ddd.com")) && !merged.lowercase().contains("mode=relay")) {
            return if (merged.isBlank()) "mode=relay" else "$merged; mode=relay"
        }
        return merged
    }

    private suspend fun call(
        path: String,
        method: String,
        body: JSONObject? = null,
        query: Map<String, String> = emptyMap(),
        extraHeaders: Map<String, String> = emptyMap(),
        allowApiRedirect: Boolean = true,
        timeoutSeconds: Long = 30,
    ): ApiEnvelope {
        val outcome = http.call(
            baseUrl = normalizedBaseUrl,
            path = path,
            method = method,
            token = token,
            accessCookie = accessCookie,
            body = body,
            query = query,
            extraHeaders = extraHeaders,
            trustAll = trustAll,
            isFnConnect = isFnConnect,
            allowApiRedirect = allowApiRedirect,
            timeoutSeconds = timeoutSeconds,
        )
        return ApiEnvelope.from(outcome)
    }

    companion object {
        private const val TAG = "FntvApi"
        const val STREAM_USER_AGENT = "trim_player"
        const val BAIDU_USER_AGENT = "pan.baidu.com"

        internal fun parseStreamResponse(data: JSONObject): StreamInfo {
            val header = data.obj("header")
            val responseHeaders = linkedMapOf<String, String>()
            var cookieText = ""
            var userAgent = ""
            if (header != null) {
                val keys = header.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val values = extractHeaderValues(header.opt(key))
                    if (values.isEmpty()) continue
                    when {
                        key.equals("Cookie", ignoreCase = true) -> {
                            cookieText = values.joinToString("; ")
                            responseHeaders["Cookie"] = cookieText
                        }
                        key.equals("User-Agent", ignoreCase = true) -> {
                            userAgent = values.first()
                            responseHeaders["User-Agent"] = userAgent
                        }
                        else -> {
                            responseHeaders[key] = values.first()
                        }
                    }
                }
            }
            val cloud = data.obj("cloud_storage_info")?.let {
                CloudStorageInfo(
                    type = it.int("cloud_storage_type"),
                    nickname = it.str("cloud_nick_name"),
                    valid = it.bool("valid"),
                    disabled = it.bool("disabled"),
                    isVip = it.bool("is_vip"),
                )
            }
            val direct = buildList {
                data.arr("direct_link_qualities")?.let { array ->
                    for (index in 0 until array.length()) {
                        val json = array.optJSONObject(index) ?: continue
                        add(
                            DirectLink(
                                url = json.str("url"),
                                resolution = json.str("resolution"),
                                bitrate = json.long("bitrate"),
                                isM3u8 = json.bool("is_m3u8"),
                                expiredAt = json.long("expired_at"),
                            ),
                        )
                    }
                }
            }
            return StreamInfo(
                videoStream = data.obj("video_stream")?.let { parseVideoTrack(it) },
                audioStreams = parseAudioStreams(data.arr("audio_streams")),
                subtitleStreams = parseSubtitleStreams(data.arr("subtitle_streams")),
                fileStream = data.obj("file_stream")?.let { parseFile(it) },
                cloudStorageInfo = cloud,
                cloudCookie = cookieText,
                userAgent = userAgent,
                responseHeaders = responseHeaders,
                directLinks = direct,
                qualities = parseQualities(data.arr("qualities")),
            )
        }

        private fun extractHeaderValues(raw: Any?): List<String> = when (raw) {
            is JSONArray -> buildList {
                for (index in 0 until raw.length()) {
                    val value = raw.optString(index).trim()
                    if (value.isNotBlank() && value != "null") add(value)
                }
            }
            is String -> raw.trim().takeIf { it.isNotBlank() && it != "null" }?.let(::listOf).orEmpty()
            else -> emptyList()
        }

        /**
         * Selects the best freshly returned direct link from `/v/api/v1/stream`.
         * Never compares `expired_at` against the headset's local wall clock:
         * device clocks can be skewed relative to NAS/cloud servers (or `expired_at`
         * may be a relative TTL), which would falsely discard valid fresh links.
         * Truly expired links fail over automatically via HTTP 403/410 fallback.
         */
        internal fun selectBestDirectLink(directLinks: List<DirectLink>): DirectLink? {
            val valid = directLinks.filter { it.url.isNotBlank() }
            if (valid.isEmpty()) return null
            // Prefer progressive direct links (instant keyframe seek + lossless codecs),
            // but accept HLS (.m3u8) direct links when that is the only available STRM source.
            return valid.firstOrNull { !it.isM3u8 && !it.url.contains(".m3u8", ignoreCase = true) }
                ?: valid.first()
        }

        /**
         * STRM files hosted on the NAS often point to `127.0.0.1` or `localhost`
         * (e.g., Alist/OpenList/CloudDrive2 running alongside fnOS). On the headset
         * loopback refers to the headset itself, so skip direct play and use NAS proxy.
         */
        internal fun isDeviceUnreachableLoopback(url: String): Boolean {
            val host = url.toHttpUrlOrNull()?.host?.lowercase()?.trim('[', ']') ?: return false
            return host == "localhost" ||
                host == "127.0.0.1" ||
                host == "::1" ||
                host == "0.0.0.0" ||
                host.startsWith("127.")
        }

        // URLs can include session tokens in the path as well as the query.
        internal fun redactUrlForLog(url: String): String =
            url.toHttpUrlOrNull()?.let { "${it.scheme}://[redacted]" } ?: "[redacted]"

        private fun isHopByHopOrControlledHeader(name: String): Boolean =
            name.equals("Host", ignoreCase = true) ||
                name.equals("Content-Length", ignoreCase = true) ||
                name.equals("Range", ignoreCase = true) ||
                name.equals("If-Range", ignoreCase = true) ||
                name.equals("Connection", ignoreCase = true) ||
                name.equals("Accept-Encoding", ignoreCase = true) ||
                name.equals("User-Agent", ignoreCase = true) ||
                name.equals("Cookie", ignoreCase = true)

        internal fun buildRecordPlayStatusFields(
            itemGuid: String,
            mediaGuid: String,
            videoGuid: String,
            audioGuid: String,
            subtitleGuid: String,
            tsSec: Int,
            durationSec: Int,
            playbackSpeed: Float = 1f,
            playLink: String? = null,
            resolution: String = "",
            bitrate: Long = 0L,
        ): Map<String, Any> = linkedMapOf<String, Any>(
            "item_guid" to itemGuid,
            "media_guid" to mediaGuid,
            "video_guid" to videoGuid,
            "audio_guid" to audioGuid,
            "subtitle_guid" to subtitleGuid,
            "ts" to tsSec,
            "duration" to durationSec,
            "playback_speed" to playbackSpeed,
        ).apply {
            if (resolution.isNotBlank()) put("resolution", resolution)
            if (bitrate > 0L) put("bitrate", bitrate)
            if (!playLink.isNullOrBlank()) put("play_link", playLink)
        }

        fun accountToUuid(account: String): String {
            if (account.isBlank()) return "00000000-0000-0000-0000-000000000000"
            val digest = MessageDigest.getInstance("SHA-1").digest(account.toByteArray(Charsets.UTF_8))
            val hex = digest.joinToString("") { "%02x".format(it) }.substring(0, 32)
            return "${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-${hex.substring(16, 20)}-${hex.substring(20)}"
        }

        fun mediaType(value: String): MediaType = when (value.lowercase()) {
            "movie" -> MediaType.MOVIE
            "tv" -> MediaType.TV
            "season" -> MediaType.SEASON
            "episode" -> MediaType.EPISODE
            "video" -> MediaType.VIDEO
            "directory", "folder" -> MediaType.DIRECTORY
            "mediadb" -> MediaType.MEDIA_DB
            else -> MediaType.UNKNOWN
        }
    }
}

// ---- JSON helpers -------------------------------------------------------

private fun JSONObject.str(key: String): String {
    if (!has(key) || isNull(key)) return ""
    val value = opt(key)
    return when (value) {
        null, JSONObject.NULL -> ""
        is String -> value
        is Number, is Boolean -> value.toString()
        else -> ""
    }.let { if (it == "null") "" else it }
}

private fun JSONObject.int(key: String): Int {
    if (!has(key) || isNull(key)) return 0
    return when (val value = opt(key)) {
        is Number -> value.toInt()
        is String -> value.toIntOrNull() ?: 0
        else -> 0
    }
}

private fun JSONObject.nullableInt(key: String): Int? {
    if (!has(key) || isNull(key)) return null
    return when (val value = opt(key)) {
        is Number -> value.toInt()
        is String -> value.toIntOrNull()
        else -> null
    }
}

private fun JSONObject.long(key: String): Long {
    if (!has(key) || isNull(key)) return 0L
    return when (val value = opt(key)) {
        is Number -> value.toLong()
        is String -> value.toLongOrNull() ?: 0L
        else -> 0L
    }
}

private fun JSONObject.bool(key: String): Boolean {
    if (!has(key) || isNull(key)) return false
    return when (val value = opt(key)) {
        is Boolean -> value
        is Number -> value.toInt() != 0
        is String -> value.equals("true", true) || value == "1"
        else -> false
    }
}

// Older servers use integers or numeric strings. A JSON Boolean true is also a valid playable flag.
private fun JSONObject.canPlay(): Boolean = !has("can_play") || bool("can_play") || int("can_play") != 0

private fun JSONObject.obj(key: String): JSONObject? =
    if (!has(key) || isNull(key)) null else optJSONObject(key)

private fun JSONObject.arr(key: String): JSONArray? =
    if (!has(key) || isNull(key)) null else optJSONArray(key)

// ---- Model parsers ------------------------------------------------------

private val creditId = Regex("[a-zA-Z0-9_-]+")

/** Never borrow a different episode's cast. Only the declared parent may supply a fallback. */
internal suspend fun MediaItem.resolveCredits(fetch: suspend (String) -> List<Credit>): MediaItem {
    val own = fetch(guid)
    if (own.isEmpty() && type == MediaType.EPISODE && parentGuid != guid && parentGuid.matches(creditId)) {
        val parent = fetch(parentGuid)
        if (parent.isNotEmpty()) return copy(credits = parent, creditsFromParent = true)
    }
    return copy(credits = own, creditsFromParent = false)
}

internal fun parseCredits(list: JSONArray?): List<Credit> {
    if (list == null) return emptyList()
    return (0 until list.length()).mapNotNull {
        val p = list.optJSONObject(it) ?: return@mapNotNull null
        val name = p.str("name").trim().ifBlank { p.str("original_name").trim() }.ifBlank { return@mapNotNull null }
        val job = p.str("job")
        val role = when {
            job.equals("director", true) || job == "导演" -> "导演"
            p.str("role").isNotBlank() -> "饰 " + p.str("role").removePrefix("饰 ")
            else -> job
        }
        Credit(name, role, p.str("profile_path"))
    }.distinct().sortedByDescending { it.role == "导演" }
}

/** fnOS can return epoch seconds or milliseconds, including numeric strings. */
private fun JSONObject.addedAtMillis(): Long {
    val stamp = long("create_time")
    return when {
        stamp in 1..99_999_999_999L -> stamp * 1_000
        stamp >= 100_000_000_000L -> stamp
        else -> 0L
    }
}

internal fun parseMediaItem(json: JSONObject): MediaItem {
    val mediaStream = json.obj("media_stream")
    val resolutions = buildList {
        mediaStream?.arr("resolutions")?.let { array ->
            for (index in 0 until array.length()) {
                array.optString(index).takeIf { it.isNotBlank() }?.let { add(it) }
            }
        }
    }
    val audioTypes = buildList {
        mediaStream?.arr("audio_type")?.let { array ->
            for (index in 0 until array.length()) {
                array.optString(index).takeIf { it.isNotBlank() }?.let { add(it) }
            }
        }
    }
    return MediaItem(
        guid = json.str("guid").ifBlank { json.str("item_guid") },
        title = json.str("title").ifBlank { json.str("name") },
        tvTitle = json.str("tv_title"),
        parentTitle = json.str("parent_title"),
        parentGuid = json.str("parent_guid"),
        type = FntvApi.mediaType(json.str("type")),
        poster = json.str("poster").ifBlank { json.str("posters") },
        stillPath = json.str("still_path").ifBlank {
            json.arr("backdrops")?.optString(0)?.takeIf { it.startsWith("/") }
                ?: json.str("backdrops").takeIf { it.startsWith("/") }.orEmpty()
        },
        addedAtMillis = json.addedAtMillis(),
        originalTitle = json.str("original_title"),
        imdbId = json.str("imdb_id"),
        contentRating = json.str("content_ratings"),
        countries = json.arr("production_countries")?.let { a ->
            (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() }.map {
                if (it.length == 2) java.util.Locale("", it).getDisplayCountry(java.util.Locale.SIMPLIFIED_CHINESE) else it
            }
        }.orEmpty(),
        overview = json.str("overview"),
        voteAverage = json.str("vote_average"),
        releaseDate = json.str("release_date").ifBlank { json.str("air_date") },
        isFavorite = json.int("is_favorite") == 1,
        watched = json.int("watched") == 1 || json.int("is_watched") == 1,
        watchedTs = json.int("watched_ts").takeIf { it > 0 } ?: json.int("ts"),
        durationSec = json.int("duration").takeIf { it > 0 } ?: json.int("runtime").coerceIn(0, 100000) * 60,
        seasonNumber = json.int("season_number"),
        episodeNumber = json.int("episode_number"),
        numberOfSeasons = json.int("number_of_seasons"),
        numberOfEpisodes = json.int("number_of_episodes"),
        localNumberOfEpisodes = json.int("local_number_of_episodes"),
        localNumberOfSeasons = json.int("local_number_of_seasons"),
        ancestorGuid = json.str("ancestor_guid"),
        ancestorName = json.str("ancestor_name"),
        ancestorCategory = json.str("ancestor_category"),
        singleChildGuid = json.str("single_child_guid"),
        fileName = json.str("file_name"),
        canPlay = json.canPlay(),
        playError = json.str("play_error"),
        resolutions = resolutions,
        audioTypes = audioTypes,
    )
}

private fun parsePlayListItem(json: JSONObject): PlayListItem {
    return PlayListItem(
        fileGuid = json.str("media_guid"),
        guid = json.str("guid"),
        title = json.str("title"),
        tvTitle = json.str("tv_title"),
        parentGuid = json.str("parent_guid"),
        type = FntvApi.mediaType(json.str("type")),
        poster = json.str("poster").ifBlank { json.str("still_path") },
        stillPath = json.str("still_path"),
        tsSec = json.int("ts").takeIf { it > 0 } ?: json.int("watched_ts"),
        durationSec = json.int("duration"),
        seasonNumber = json.int("season_number"),
        episodeNumber = json.int("episode_number"),
        watched = json.int("watched") == 1,
        watchedTs = json.int("watched_ts"),
        ancestorName = json.str("ancestor_name"),
        overview = json.str("overview"),
    )
}

private fun parseVideoStreams(array: JSONArray?): List<VideoTrack> {
    if (array == null) return emptyList()
    return buildList {
        for (index in 0 until array.length()) {
            val json = array.optJSONObject(index) ?: continue
            add(parseVideoTrack(json))
        }
    }
}

private fun parseVideoTrack(json: JSONObject): VideoTrack = VideoTrack(
    guid = json.str("guid"),
    mediaGuid = json.str("media_guid"),
    title = json.str("title"),
    codecName = json.str("codec_name"),
    width = json.int("width"),
    height = json.int("height"),
    resolutionType = json.str("resolution_type"),
    durationSec = json.int("duration"),
    bitrate = json.long("bps"),
    rotation = json.int("rotation"),
    profile = json.str("profile"),
    bitDepth = json.int("bit_depth").takeIf { it > 0 } ?: json.int("bits_per_raw_sample"),
    colorRangeType = json.str("color_range_type"),
    colorTransfer = json.str("color_transfer"),
    colorPrimaries = json.str("color_primaries"),
    dvProfile = json.int("dv_profile"),
    wrapper = json.str("wrapper"),
)

private fun parseQualities(array: JSONArray?): List<StreamQuality> {
    if (array == null) return emptyList()
    return buildList {
        for (index in 0 until array.length()) {
            val json = array.optJSONObject(index) ?: continue
            add(
                StreamQuality(
                    resolution = json.str("resolution"),
                    bitrate = json.long("bitrate"),
                    isM3u8 = json.bool("is_m3u8"),
                    progressive = json.bool("progressive"),
                ),
            )
        }
    }
}

private fun parseAudioStreams(array: JSONArray?): List<AudioTrack> {
    if (array == null) return emptyList()
    return buildList {
        for (index in 0 until array.length()) {
            val json = array.optJSONObject(index) ?: continue
            add(
                AudioTrack(
                    guid = json.str("guid"),
                    title = json.str("title").ifBlank { json.str("language") },
                    language = json.str("language"),
                    codecName = json.str("codec_name"),
                    sampleRate = json.int("sample_rate"),
                    layout = json.str("channel_layout"),
                    channels = json.int("channels"),
                    isDefault = json.int("is_default") == 1 || json.bool("is_default"),
                    mediaGuid = json.str("media_guid"),
                ),
            )
        }
    }
}

private fun parseSubtitleStreams(array: JSONArray?): List<SubtitleTrack> {
    if (array == null) return emptyList()
    return buildList {
        for (index in 0 until array.length()) {
            val json = array.optJSONObject(index) ?: continue
            add(
                SubtitleTrack(
                    guid = json.str("guid"),
                    title = json.str("title").ifBlank { json.str("language") }.ifBlank { "字幕 ${index + 1}" },
                    language = json.str("language"),
                    format = json.str("format").ifBlank { "srt" },
                    isExternal = json.int("is_external") == 1 || json.bool("is_external"),
                    mediaGuid = json.str("media_guid"),
                    isBitmap = json.int("is_bitmap") == 1 || json.bool("is_bitmap"),
                ),
            )
        }
    }
}

private fun parseFiles(array: JSONArray?): List<StreamFileInfo> {
    if (array == null) return emptyList()
    return buildList {
        for (index in 0 until array.length()) {
            val json = array.optJSONObject(index) ?: continue
            add(parseFile(json))
        }
    }
}

private fun parseFile(json: JSONObject): StreamFileInfo = StreamFileInfo(
    created = json.long("file_birth_time"),
    added = json.long("create_time"),
    guid = json.str("guid"),
    path = json.str("path"),
    fileName = json.str("file_name").ifBlank { json.str("fileName") },
    size = json.long("size"),
    canPlay = json.canPlay(),
    playError = json.str("play_error"),
)

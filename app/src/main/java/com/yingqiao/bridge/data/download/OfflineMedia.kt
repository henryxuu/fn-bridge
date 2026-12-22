package com.yingqiao.bridge.data.download

import android.net.Uri
import com.yingqiao.bridge.data.remote.FntvApi
import com.yingqiao.bridge.data.remote.StreamTarget
import com.yingqiao.bridge.data.repository.PlaybackPlan
import com.yingqiao.bridge.data.repository.VideoFormatResolver
import com.yingqiao.bridge.domain.model.*
import com.yingqiao.bridge.platform.AppGraph
import org.json.JSONArray
import org.json.JSONObject

/** Only messages explicitly prepared for the viewer can leave the local cache layer. */
internal class OfflineOpenException(val reason: String) : IllegalStateException(reason)

/** No session secrets, URL or file path is persisted. Only stable track IDs identify local text. */
internal object OfflineMedia {
    const val PREFIX = "offline:"
    fun owned(e: DownloadEntry): Boolean {
        val account = AppGraph.currentAccount() ?: return false
        return e.belongsTo(account.cacheServer, account.cacheUser)
    }

    fun entry(item: MediaItem, source: MediaSourceOption): DownloadEntry? {
        val user = AppGraph.currentAccount() ?: return null
        if (item.guid.isBlank() || item.type.cacheKind != CacheKind.FILE || !source.cacheable()) return null
        val id = DownloadEntry.idOf(user.cacheServer, user.cacheUser, item.guid, source.mediaGuid)
        return DownloadEntry(id, item.guid, source.index, item.cacheTitle, source.fileName.substringAfterLast('/'),
            source.fileSize, 0, DownloadStatus.QUEUED, System.currentTimeMillis(), sourceId = source.mediaGuid,
            episode = CachedEpisode.from(item), sidecarIds = suggestedSubtitles(source.subtitles),
            downloadBlocked = source.offlineNotice?.blocksDownload == true)
    }

    fun ready(entry: DownloadEntry, manager: DownloadManager): Boolean =
        entry.status == DownloadStatus.DONE && manager.localFileOrNull(entry) != null &&
            runCatching { localPlan(entry, "file:///local", null, null, false) }.isSuccess

    fun preferred(entries: List<DownloadEntry>, guid: String): DownloadEntry? {
        val matches = entries.filter { it.status == DownloadStatus.DONE && it.mediaGuid == guid }
        return matches.singleOrNull() ?: matches.filter { it.positionUpdated > 0 }.maxByOrNull { it.positionUpdated }
    }

    fun start(entry: DownloadEntry, promote: Boolean = true) {
        check(owned(entry) && !AppGraph.configStore.offlineMode)
        AppGraph.downloadManager.enqueue(entry, {
            if (promote) DownloadService.start(AppGraph.appContext)
        }, ::resolve)
    }

    suspend fun startBatch(items: List<Pair<MediaItem, DownloadEntry>>) {
        val entries = items.map { it.second }
        check(!AppGraph.configStore.offlineMode && entries.all { !it.downloadBlocked && owned(it) })
        val loader = AppGraph.posters
        loader?.remember(items.map { it.first })
        check(loader === AppGraph.posters && !AppGraph.configStore.offlineMode && entries.all(::owned))
        AppGraph.downloadManager.enqueueBatch(entries, { DownloadService.start(AppGraph.appContext) }, ::resolve)
    }

    fun recover(promote: Boolean = true) {
        if (AppGraph.configStore.offlineMode) return
        AppGraph.downloadManager.entries.value.filter { it.resumePending && owned(it) }
            .sortedBy { it.updatedAt }.forEach { runCatching { start(it, promote) } }
    }

    suspend fun repairSubtitles(entry: DownloadEntry): SubtitleRepair {
        val auth = AppGraph.authRepository
        val owner = auth.currentAccount() ?: return SubtitleRepair.OFFLINE
        val api = auth.currentApi() ?: return SubtitleRepair.OFFLINE
        if (!entry.canRepairFrom(owner, api.currentToken)) return SubtitleRepair.UNAVAILABLE
        return AppGraph.downloadManager.repairSubtitles(
            expected = entry,
            connected = { !AppGraph.configStore.offlineMode && !AppGraph.offline.value &&
                api === auth.currentApi() && owner === auth.currentAccount() && AppGraph.canConnect() },
            list = { api.getStreamList(entry.mediaGuid, forDownload = true) },
            fetch = { id -> api.downloadSubtitle(id, MAX_SUBTITLE_BYTES) },
        )
    }

    private suspend fun resolve(entry: DownloadEntry): TransferTarget {
        check(!AppGraph.configStore.offlineMode)
        check(owned(entry)) { "当前账号与缓存不匹配" }
        val api = checkNotNull(AppGraph.authRepository.currentApi())
        val routes = AppGraph.authRepository.routes
        routes.prepareForMedia(900)
        val selected = routes.preferred(api)
        val initial = try { selected.getStreamList(entry.mediaGuid, forDownload = true) }
        catch (failure: java.io.IOException) {
            if (selected === api) throw failure
            FntvApi.StreamList()
        }
        val streams = initial.let { list ->
            if (list.files.isEmpty() && selected !== api && api === AppGraph.authRepository.currentApi()) {
                routes.failed(selected)
                api.getStreamList(entry.mediaGuid, forDownload = true)
            } else list
        }
        val file = streams.downloadFile(entry) ?: error("所选片源已变化或无读取权限")
        // The listing can change while queued, including recovery of older pending downloads.
        if (OfflineCompatibility.confirmedBlock(streams, entry.sourceId) != null) throw IncompatibleOriginal()
        val candidates = streams.selectedSidecars(entry)
        val extras = AppGraph.downloadStore.sidecars.save(entry, candidates) { id ->
            if (owned(entry) && api === AppGraph.authRepository.currentApi() && !AppGraph.configStore.offlineMode)
                api.downloadSubtitle(id, MAX_SUBTITLE_BYTES) else null
        }
        val metadata = snapshot(streams, entry.sourceId, extras)
        val target = api.makeStreamTarget(entry.sourceId, StreamInfo(fileStream = file), listOf(file), true)
        check(owned(entry) && api === AppGraph.authRepository.currentApi()) { "登录已变化" }
        return TransferTarget(entry.copy(metadata = metadata), target.url, target.headers) {
            val auth = AppGraph.authRepository
            check(owned(entry) && !AppGraph.configStore.offlineMode)
            val base = checkNotNull(auth.currentApi())
            auth.routes.mediaSegment(base, file)
        }
    }

    /** Never expose a partial file as a completed title. Only published bytes may feed this player. */
    fun savedPrefix(item: String, file: StreamFileInfo): com.yingqiao.bridge.data.remote.SavedPrefix? {
        val entry = AppGraph.downloadManager.entries.value.firstOrNull {
            it.mediaGuid == item && it.sourceId == file.guid && it.bytesTotal == file.size &&
                it.bytesDone > 0 && it.metadata.isNotEmpty() && owned(it)
        } ?: return null
        val path = if (entry.status == DownloadStatus.DONE)
            AppGraph.downloadManager.localFileOrNull(entry) ?: return null
        else AppGraph.downloadStore.partFor(entry)
        return com.yingqiao.bridge.data.remote.SavedPrefix(path, entry.bytesDone, entry.validator)
    }

    fun snapshot(streams: FntvApi.StreamList, id: String, extras: List<SubtitleTrack> = emptyList()): String {
        val video = streams.fileVideos.firstOrNull { it.mediaGuid == id }
        val audio = JSONArray()
        val subtitles = JSONArray()
        streams.audioStreams.filter { it.mediaGuid == id || (it.mediaGuid.isBlank() && streams.singleFile) }.forEach {
            audio.put(JSONObject().put("id", it.guid).put("name", it.title).put("lang", it.language)
                .put("codec", it.codecName).put("channels", it.channels).put("default", it.isDefault)
                .put("layout", it.layout).put("sampleRate", it.sampleRate))
        }
        streams.subtitleStreams.filter {
            !it.isExternal && (it.mediaGuid == id || (it.mediaGuid.isBlank() && streams.singleFile))
        }.forEach {
            subtitles.put(JSONObject().put("id", it.guid).put("name", it.title).put("lang", it.language)
                .put("format", it.format).put("bitmap", it.isBitmap))
        }
        extras.forEach {
            subtitles.put(JSONObject().put("id", it.guid).put("name", it.title).put("lang", it.language)
                .put("format", it.format).put("external", true))
        }
        return JSONObject().put("audio",audio).put("subs",subtitles)
            .put("duration",video?.durationSec ?: 0).put("w",video?.width ?: 0).put("h",video?.height ?: 0)
            .put("codec",video?.codecName.orEmpty()).put("range",video?.colorRangeType.orEmpty())
            .put("dv",video?.dvProfile ?: 0).put("bits",video?.bitDepth ?: 0)
            .put("transfer",video?.colorTransfer.orEmpty()).put("primaries",video?.colorPrimaries.orEmpty())
            .put("resolution",video?.resolutionType.orEmpty()).toString()
    }

    fun plan(key: String, audioId: String?, subId: String?, autoSub: Boolean): PlaybackPlan {
        val store = AppGraph.downloadStore
        val entry = store.find(key.removePrefix(PREFIX))?.takeIf(::owned)
            ?: throw OfflineOpenException("该缓存不属于当前账号或已删除")
        val file = AppGraph.downloadManager.localFileOrNull(entry)
            ?: throw OfflineOpenException(store.playbackFileIssue(entry)?.message ?: OFFLINE_UNAVAILABLE)
        val catalog = AppGraph.posters?.catalog
        val episodes = localSeason(entry, store.list(), { owned(it) && ready(it, AppGraph.downloadManager) },
            { catalog?.get(it) })
        check(owned(entry))
        val plan = localPlan(entry, Uri.fromFile(file).toString(), audioId, subId, autoSub) { id ->
            id in entry.sidecarIds && store.sidecars.exists(entry, id)
        }
        return plan.copy(
            episodes = episodes, currentIndex = episodes.indexOfFirst { it.guid == key }.coerceAtLeast(0),
            // localFileOrNull verified DONE and the actual file length. A metadata-only
            // localPlan (used for directory checks) does not authorize enhanced decoding.
            completeCacheSourceId = entry.sourceId.takeIf { entry.bytesDone == entry.bytesTotal }.orEmpty(),
        )
    }

    /** Recheck the same owned file if it disappeared or changed during playback. */
    fun playbackFileIssue(key: String): OfflineFileIssue? {
        if (!key.startsWith(PREFIX)) return null
        val store = AppGraph.downloadStore
        val entry = store.find(key.removePrefix(PREFIX))?.takeIf(::owned) ?: return null
        return store.playbackFileIssue(entry)
    }

    fun readSubtitle(key: String, id: String): String? {
        if (!key.startsWith(PREFIX)) return null
        val store = AppGraph.downloadStore
        val copy = store.find(key.removePrefix(PREFIX))?.takeIf { owned(it) && it.status == DownloadStatus.DONE }
            ?: return null
        return runCatching { store.sidecars.read(copy, id) }.getOrNull()
    }

    fun localPlan(e: DownloadEntry, url: String, audioId: String?, subId: String?, autoSub: Boolean,
                  hasSubtitle: (String) -> Boolean = { it in e.sidecarIds }): PlaybackPlan {
        require(url.startsWith("file:"))
        val m = JSONObject(e.metadata)
        val v = VideoTrack(e.sourceId, e.sourceId, codecName=m.optString("codec"), width=m.optInt("w"),
            height=m.optInt("h"), durationSec=m.optInt("duration"), resolutionType=m.optString("resolution"),
            colorRangeType=m.optString("range"), dvProfile=m.optInt("dv"), bitDepth=m.optInt("bits"),
            colorTransfer=m.optString("transfer"), colorPrimaries=m.optString("primaries"))
        fun rows(key: String) = m.getJSONArray(key).let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
        val audio = rows("audio").map { AudioTrack(it.getString("id"), it.optString("name"), it.optString("lang"),
            it.optString("codec"), it.optInt("channels"), it.optBoolean("default"), e.sourceId,
            sampleRate = it.optInt("sampleRate"), layout = it.optString("layout")) }
        val subs = rows("subs").map { SubtitleTrack(it.getString("id"), it.optString("name"), it.optString("lang"),
            it.optString("format"), it.optBoolean("external"), it.optBoolean("bitmap"), e.sourceId) }
            .filter { !it.isExternal || hasSubtitle(it.guid) }
        val sub = subs.find { it.guid == subId } ?: if (autoSub) subs.find {
            it.language.lowercase() in listOf("chi","zh","zho","chs","cht") || "中" in it.title
        } ?: subs.firstOrNull() else null
        return PlaybackPlan(
            itemGuid = PREFIX+e.id, playInfo = PlayInfo(e.mediaGuid, mediaGuid=e.sourceId, durationSec=v.durationSec),
            videoTracks=listOf(v), audioTracks=audio, subtitleTracks=subs,
            streamInfo=StreamInfo(v, audio, subs), target=StreamTarget(url, emptyMap(), false, 0, e.fileName),
            episodes=emptyList(), currentIndex=0, format=VideoFormatResolver.resolve(
                VideoFormat.AUTO, e.fileName, v.width, v.height, v.codecName), sourceIndex=0,
            vrProjection=VideoFormatResolver.resolveVrProjection(e.fileName),
            title=e.title, subtitle="离线 · 原画", startPositionSec=e.positionSec, durationSec=v.durationSec,
            skipStartSec=null, skipEndSec=null, selectedSubtitleGuid=sub?.guid.orEmpty(),
            selectedAudioGuid=audio.find { it.guid == audioId }?.guid ?: audio.find { it.isDefault }?.guid.orEmpty(),
        )
    }
}

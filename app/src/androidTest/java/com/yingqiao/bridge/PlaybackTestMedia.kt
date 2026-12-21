package com.yingqiao.bridge

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.yingqiao.bridge.data.remote.StreamTarget
import com.yingqiao.bridge.data.repository.LocalDemo
import com.yingqiao.bridge.data.repository.MediaRepository
import com.yingqiao.bridge.data.repository.forPlaybackFile
import com.yingqiao.bridge.data.repository.resumeSeconds
import com.yingqiao.bridge.data.repository.PlaybackPlan
import com.yingqiao.bridge.data.repository.PlaybackResolution
import com.yingqiao.bridge.data.repository.UpdatedHistoryFile
import com.yingqiao.bridge.data.repository.VideoFormatResolver
import com.yingqiao.bridge.domain.model.Episode
import com.yingqiao.bridge.domain.model.PlayInfo
import com.yingqiao.bridge.domain.model.PlaybackQualityOption
import com.yingqiao.bridge.domain.model.VideoFormat
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred

/** ConfigStore and AndroidX both resolve the application context before opening preferences. */
internal class PlaybackTestPreferences(base: Context) : ContextWrapper(base), Closeable {
    private val prefix = "playback-test-${UUID.randomUUID()}-"
    private val files = mutableSetOf<String>()

    override fun getApplicationContext(): Context = this

    override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
        val file = prefix + name
        files.add(file)
        return baseContext.getSharedPreferences(file, mode)
    }

    override fun close() = files.forEach {
        // Wait for outstanding apply() writes before removing this test's private preferences.
        baseContext.getSharedPreferences(it, Context.MODE_PRIVATE).edit().commit()
        baseContext.deleteSharedPreferences(it)
    }
}

/** The episode list is deliberately stale. Only fresh play info reflects the last report. */
internal class PlaybackTestMedia(private val context: Context, private val demo: LocalDemo) : MediaRepository, Closeable {
    val reports = CopyOnWriteArrayList<Pair<String, Int>>()
    @Volatile var progressGate: CompletableDeferred<Unit>? = null
    @Volatile var expireFirstManifest = false
    val transcodeRetries = CopyOnWriteArrayList<Int>()
    private val episodes = listOf(
        Episode("ep1", "One", episodeNumber = 1, watchedTs = 12),
        Episode("ep2", "Two", episodeNumber = 2),
    )
    private val server = lazy { LoopbackMovie(context) }

    fun target(name: String) = StreamTarget("${server.value.base}/$name", emptyMap(), false, 0, name)

    override suspend fun resolvePlayback(
        itemGuid: String, sourceIndex: Int, preferredFormat: VideoFormat,
        subtitleGuid: String, audioGuid: String, autoSubtitle: Boolean,
        forceCompatibleTranscode: Boolean, startTimestampSec: Int, preferredQuality: PlaybackQualityOption?,
        sourceMediaGuid: String, recentPositions: Map<String, Int>,
        fromHistoryCard: Boolean,
    ): PlaybackResolution {
        if (fromHistoryCard && itemGuid == "film" && sourceMediaGuid == "removed") return UpdatedHistoryFile("cut")
        val episode = episodes.single { it.guid == itemGuid }
        val seconds = reports.lastOrNull { it.first == itemGuid }?.second ?: episode.watchedTs
        val name = if (sourceIndex == 1) "film.SBS.mp4" else "film.mp4"
        val plan = demo.plan(null, null, false)
        val track = plan.videoTracks.single()
        val history = plan.playInfo.copy(guid = itemGuid, tsSec = seconds)
            .forPlaybackFile(track.mediaGuid, singleFile = true)
        val playback = plan.copy(
            demo = null, itemGuid = itemGuid, playInfo = history,
            startPositionSec = history.resumeSeconds(recentPositions), target = target(name), sourceIndex = sourceIndex.coerceAtLeast(0),
            format = VideoFormatResolver.resolve(VideoFormat.AUTO, name, track.width, track.height, track.codecName),
            videoTracks = listOf(track, track.copy(guid = "v2")), subtitleTracks = emptyList(),
            episodes = listOf(episode), currentIndex = 0,
        )
        if (forceCompatibleTranscode) transcodeRetries.add(startTimestampSec)
        if (!expireFirstManifest) return playback
        expireFirstManifest = false
        return playback.copy(
            isTranscoding = true, playLink = "/expired.m3u8",
            target = target("expired.m3u8").copy(isHls = true), fallbackTarget = playback.target,
        )
    }

    override suspend fun loadEpisodesForPlayback(playInfo: PlayInfo) = episodes

    override suspend fun recordProgress(
        owner: String?,
        itemGuid: String, mediaGuid: String, videoGuid: String, audioGuid: String, subtitleGuid: String,
        positionSec: Int, durationSec: Int, speed: Float, playLink: String?, resolution: String, bitrate: Long,
    ): Boolean {
        progressGate?.await()
        reports.add(itemGuid to positionSec)
        return true
    }

    override fun close() {
        progressGate?.complete(Unit)
        if (server.isInitialized()) server.value.close()
    }

    // Keep unexpected calls local as well. No production repository or authenticated client.
    override suspend fun continueWatching(): Nothing = error("Unexpected continueWatching")
    override suspend fun libraries(): Nothing = error("Unexpected libraries")
    override suspend fun additions(libraryGuid: String, limit: Int): Nothing = error("Unexpected additions")
    override suspend fun library(
        guid: String, page: Int, pageSize: Int, sortColumn: String, sortType: String,
        excludeGroupedVideo: Boolean, parentGuid: String,
    ): Nothing = error("Unexpected library")
    override suspend fun detail(guid: String): Nothing = error("Unexpected detail")
    override suspend fun streamSources(itemGuid: String): Nothing = error("Unexpected streamSources")
    override suspend fun seasons(tvGuid: String): Nothing = error("Unexpected seasons")
    override suspend fun seasonCredits(seasonGuid: String): Nothing = error("Unexpected seasonCredits")
    override suspend fun episodes(seasonGuid: String): Nothing = error("Unexpected episodes")
    override suspend fun search(query: String): Nothing = error("Unexpected search")
    override suspend fun setSkip(itemGuid: String, skipStart: Int, skipEnd: Int): Nothing = error("Unexpected setSkip")
    override suspend fun setFavorite(guid: String, favorite: Boolean): Nothing = error("Unexpected setFavorite")
    override suspend fun setWatched(guid: String, watched: Boolean): Nothing = error("Unexpected setWatched")
    override suspend fun downloadSubtitle(guid: String): Nothing = error("Unexpected downloadSubtitle")
    override suspend fun fetchText(url: String, headers: Map<String, String>): Nothing = error("Unexpected fetchText")
    override suspend fun releasePlayback(playLink: String) = Unit
    override fun imageUrl(path: String): Nothing = error("Unexpected imageUrl")
    override fun imageHeaders(path: String): Nothing = error("Unexpected imageHeaders")
}

/** Only the packaged sample is served. Independent range reads allow an in-flight seek. */
private class LoopbackMovie(private val context: Context) : Closeable {
    private val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
    val base = "http://127.0.0.1:${server.localPort}"
    private val clients = ConcurrentHashMap.newKeySet<Socket>()
    private val workers = Executors.newCachedThreadPool()

    private val acceptor = thread(name = "playback-test-loopback", isDaemon = true) {
        while (!server.isClosed) {
            val socket = try { server.accept() } catch (_: IOException) { break }
            clients.add(socket)
            workers.execute {
                try {
                    socket.use { respond(it) }
                } catch (_: IOException) {
                    // Seeking and stopping both close outstanding requests.
                } finally {
                    clients.remove(socket)
                }
            }
        }
    }

    private fun respond(socket: Socket) {
        socket.soTimeout = 5_000
        val input = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
        val request = input.readLine() ?: return
        val requestHeaders = generateSequence { input.readLine() }.takeWhile { it.isNotBlank() }.toList()
        val output = socket.getOutputStream()
        fun headers(status: String, length: Long) {
            output.write(("HTTP/1.1 $status\r\nContent-Type: video/mp4\r\nAccept-Ranges: bytes\r\n" +
                "Content-Length: $length\r\nConnection: close\r\n\r\n").toByteArray())
        }
        if (request.substringAfter(' ').substringBefore(' ') == "/expired.m3u8") {
            headers("410 Gone", 0)
            return
        }
        context.assets.openFd(LocalDemo.VIDEO).use { asset ->
            val range = requestHeaders.firstOrNull { it.startsWith("Range:", true) }?.substringAfter("bytes=")
            val start = range?.substringBefore('-')?.toLongOrNull() ?: 0L
            val end = minOf(range?.substringAfter('-')?.toLongOrNull() ?: Long.MAX_VALUE, asset.length - 1)
            if (start !in 0L..end) {
                headers("416 Range Not Satisfiable", 0)
                return
            }
            val length = end - start + 1
            headers(if (range == null) "200 OK" else
                "206 Partial Content\r\nContent-Range: bytes $start-$end/${asset.length}", length)
            if (request.startsWith("HEAD ")) return
            asset.createInputStream().use { movie ->
                if (movie.skip(start) != start) throw IOException("Cannot seek asset to $start")
                val buffer = ByteArray(64 * 1024)
                var left = length
                while (left > 0) {
                    val count = movie.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                    if (count < 0) break
                    output.write(buffer, 0, count)
                    left -= count
                }
            }
        }
    }

    override fun close() {
        server.close()
        acceptor.join(2_000)
        clients.forEach { it.close() }
        workers.shutdownNow()
        check(workers.awaitTermination(5, TimeUnit.SECONDS)) { "Loopback server did not stop" }
    }
}

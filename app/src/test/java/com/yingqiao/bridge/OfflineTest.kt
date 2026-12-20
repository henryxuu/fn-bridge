package com.yingqiao.bridge

import com.yingqiao.bridge.data.download.*
import com.yingqiao.bridge.data.remote.*
import com.yingqiao.bridge.domain.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OfflineTest {
    @get:Rule val tmp = TemporaryFolder()
    private val entry = DownloadEntry(DownloadEntry.idOf("nas", "a", "film", "source"), "film", 0,
        "Movie", "movie.mkv", 6, 0, DownloadStatus.QUEUED, 0, sourceId = "source")
    private fun client(code: Int, range: String, body: String, observer: (Request) -> Unit = {}) =
        OkHttpClient.Builder().addInterceptor { chain ->
            observer(chain.request())
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(code).message("test").header("Content-Range", range).header("ETag", "\"v1\"")
                .body(body.toResponseBody()).build()
        }.build()
    private fun waitFor(manager: DownloadManager, status: DownloadStatus) = runBlocking {
        withTimeout(5000) { manager.entries.first { entries -> entries.singleOrNull()?.status == status }.single() }
    }
    @Test fun localSearchMatchesMovieYearShowAndFilenameAcrossCategories() {
        val film = entry.copy(title = "你的名字", status = DownloadStatus.DONE)
        val tv = film.copy(mediaGuid = "show", title = "第一集", fileName = "S01E01.mkv")
        val meta = mapOf("film" to MediaItem("film", "你的名字", releaseDate = "2016-08-26"),
            "show" to MediaItem("show", "第一集", tvTitle = "地球脉动", type = com.yingqiao.bridge.domain.model.MediaType.EPISODE))
        val ready = listOf(film, tv)
        assertEquals(listOf(film), searchOfflineCopies(ready, meta, "  你的   2016 "))
        assertEquals(listOf(tv), searchOfflineCopies(ready, meta, "脉动 s01e01"))
        assertEquals(listOf(tv), searchOfflineCopies(ready, emptyMap(), "第一集"))
        assertTrue(searchOfflineCopies(ready, meta, "不存在").isEmpty())
    }

    @Test fun localSearchExcludesPartialTransfersAndMetadataOnlyRecords() {
        val meta = mapOf("film" to MediaItem("film", "Movie"), "other" to MediaItem("other", "Movie"))
        val ready = entry.copy(status = DownloadStatus.DONE)
        val transfers = DownloadStatus.entries.map { entry.copy(status = it) }
        assertEquals(listOf(ready), searchOfflineCopies(transfers, meta, "Movie"))
        assertEquals(listOf(ready), searchOfflineCopies(transfers, meta, " "))
        assertTrue(searchOfflineCopies(emptyList(), meta, "Movie").isEmpty())
    }

    @Test fun resumesAtDiskOffsetAndRecoversPosition() {
        val store = DownloadStore(tmp.newFolder())
        store.partFor(entry).writeText("abc")
        store.upsert(entry.copy(status = DownloadStatus.DOWNLOADING, validator = "\"v1\""))
        var request: Request? = null
        val manager = DownloadManager(store, client(206, "bytes 3-5/6", "def") { request = it })
        val paused = manager.entries.value.single()
        assertEquals(DownloadStatus.PAUSED, paused.status)
        assertEquals(3L, paused.bytesDone)
        manager.start(paused, "https://example.invalid/file")
        val done = waitFor(manager, DownloadStatus.DONE)
        assertEquals("bytes=3-5", request?.header("Range"))
        assertEquals("\"v1\"", request?.header("If-Range"))
        assertEquals("abcdef", manager.localFileOrNull(done)?.readText())
        manager.savePosition(entry.id, 123)
        assertEquals(123, DownloadStore(store.rootDir).recover().single().positionSec)
        store.fileFor(done).writeText("x")
        assertNull(manager.localFileOrNull(done))
        assertEquals(DownloadStatus.FAILED, store.recover().single().status)
    }

    @Test fun shortUnvalidatedResumeAcceptsMatchingBytesAndRejectsChangedSource() {
        val current = ByteArray(256 * 1024) { (it % 191).toByte() }
        for (changed in listOf(false, true)) {
            val store = DownloadStore(tmp.newFolder())
            val partial = current.copyOf(32 * 1024)
            if (changed) partial[0]++
            val paused = entry.copy(status = DownloadStatus.PAUSED, bytesTotal = current.size.toLong(),
                bytesDone = partial.size.toLong(), positionSec = 33)
            store.partFor(paused).writeBytes(partial)
            store.upsert(paused)
            var range: String? = null
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                val req = chain.request()
                range = req.header("Range")
                val start = checkNotNull(range).substringAfter("=").substringBefore("-").toInt()
                Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(206).message("Partial Content")
                    .header("Content-Range", "bytes $start-${current.lastIndex}/${current.size}")
                    .body(current.copyOfRange(start, current.size).toResponseBody()).build()
            }.build()
            val manager = DownloadManager(store, client)
            manager.start(manager.entries.value.single(), "https://example.invalid/file")
            val result = waitFor(manager, if (changed) DownloadStatus.FAILED else DownloadStatus.DONE)
            assertEquals("bytes=0-${current.lastIndex}", range)
            assertEquals(paused.positionSec, result.positionSec)
            if (changed) {
                assertEquals(paused.bytesDone, result.bytesDone)
                assertArrayEquals(partial, store.partFor(paused).readBytes())
                assertFalse(store.fileFor(paused).exists())
            } else {
                assertArrayEquals(current, store.fileFor(paused).readBytes())
                assertFalse(store.partFor(paused).exists())
            }
        }
    }

    @Test fun rejectsOffsetChangeDifferentVersionLengthAndLoginResponses() {
        for ((code, range, body) in listOf(Triple(206, "bytes 2-4/6", "def"), Triple(206,"bytes 3-5/6","de"),
            Triple(200,"","abcdef"), Triple(401,"","no"), Triple(302,"",""), Triple(206,"bytes 3-5/6","def"))) {
            val store = DownloadStore(tmp.newFolder())
            store.partFor(entry).writeText("abc")
            val manager = DownloadManager(store, client(code,range,body))
            val changed = range == "bytes 3-5/6" && body == "def"
            manager.start(entry.copy(validator = if (changed) "\"v0\"" else ""), "https://example.invalid/file")
            waitFor(manager, DownloadStatus.FAILED)
            assertEquals("abc", store.partFor(entry).readText())
            assertFalse(store.fileFor(entry).exists())
        }
    }

    @Test fun pausesBeforePublication() {
        val store = DownloadStore(tmp.newFolder())
        val gate = java.util.concurrent.CountDownLatch(1)
        val manager = DownloadManager(store, client(206,"bytes 0-5/6","abcdef") {
            gate.await(3, java.util.concurrent.TimeUnit.SECONDS)
        })
        manager.start(entry, "https://example.invalid/file")
        waitFor(manager, DownloadStatus.DOWNLOADING)
        manager.pause(entry.id)
        gate.countDown()
        waitFor(manager, DownloadStatus.PAUSED)
        assertFalse(store.fileFor(entry).exists())
    }

    @Test fun localPlanFiltersOtherVersionsAndExternalTracks() {
        val streams = FntvApi.StreamList(
            videoStreams = listOf(VideoTrack("v", "source", durationSec=100)),
            audioStreams = listOf(AudioTrack("a","日语",mediaGuid="source"),AudioTrack("b","其他",mediaGuid="another")),
            subtitleStreams = listOf(SubtitleTrack("s","中文",mediaGuid="source"),
                SubtitleTrack("external","外挂",isExternal=true,mediaGuid="source")))
        val saved = entry.copy(metadata = OfflineMedia.snapshot(streams,"source"),positionSec = 30)
        val plan = OfflineMedia.localPlan(saved,"file:///private/movie", null, null, true)
        assertTrue(plan.isOffline)
        assertTrue(plan.target.headers.isEmpty())
        assertEquals(30, plan.startPositionSec)
        assertEquals("a", plan.audioTracks.single().guid)
        assertEquals("s", plan.subtitleTracks.single().guid)
        assertEquals("s", plan.selectedSubtitleGuid)
        assertTrue(saved.belongsTo("nas","a"))
        assertFalse(saved.belongsTo("nas","b"))
        assertFalse(saved.belongsTo("other","a"))
    }

    @Test fun localPlaybackKeepsNativeLayoutsWithoutServerConversion() {
        for ((name, codec, format) in listOf(
            Triple("movie.mkv", "hevc", VideoFormat.MONO_2D),
            Triple("movie.360p.mp4", "hevc", VideoFormat.MONO_2D),
            Triple("movie.HSBS.mkv", "hevc", VideoFormat.SBS_3D),
            Triple("movie.HOU.mkv", "hevc", VideoFormat.TB_3D),
            Triple("movie.mov", "mvhevc", VideoFormat.MV_HEVC_3D),
            Triple("movie.VR180.LR.mp4", "hevc", VideoFormat.VR180_3D),
            Triple("movie.VR360.TB.mp4", "hevc", VideoFormat.VR360_3D_TB),
        )) {
            val track = VideoTrack("v", entry.sourceId, codecName = codec, width = 3840, height = 2160)
            val streams = FntvApi.StreamList(videoStreams = listOf(track))
            val saved = entry.copy(
                fileName = name, status = DownloadStatus.DONE, bytesDone = entry.bytesTotal,
                metadata = OfflineMedia.snapshot(streams, entry.sourceId),
            )
            // Downloaded files have opaque names. Format detection must use saved metadata.
            val url = "file:///private/${saved.id}"
            val plan = OfflineMedia.localPlan(saved, url, null, null, false)
            assertEquals(name, format, plan.format)
            assertTrue(plan.isOffline)
            assertEquals(url, plan.target.url)
            assertFalse(plan.isTranscoding)
            assertNull(plan.fallbackTarget)
        }
    }

    @Test fun untaggedTrackOfASingleFileKeepsItsDimensionsInTheOfflineCopy() {
        val streams = FntvApi.StreamList(
            videoStreams = listOf(VideoTrack("v", "", codecName = "hevc", width = 3840, height = 1080)),
            files = listOf(StreamFileInfo(entry.sourceId, fileName = entry.fileName)),
        )
        val saved = entry.copy(status = DownloadStatus.DONE, bytesDone = entry.bytesTotal,
            metadata = OfflineMedia.snapshot(streams, entry.sourceId))
        val plan = OfflineMedia.localPlan(saved, "file:///private/${saved.id}", null, null, false)
        assertEquals(VideoFormat.SBS_3D, plan.format)
        assertEquals(3840, plan.videoTracks.single().width)
    }

    @Test fun localPlaybackRestoresFisheyeProjectionFromOriginalFileName() {
        val streams = FntvApi.StreamList(videoStreams = listOf(VideoTrack("v", entry.sourceId)))
        val saved = entry.copy(
            fileName = "clip.MKX200.LR.mp4", status = DownloadStatus.DONE, bytesDone = entry.bytesTotal,
            metadata = OfflineMedia.snapshot(streams, entry.sourceId),
        )
        val plan = OfflineMedia.localPlan(saved, "file:///private/${saved.id}", null, null, false)
        assertEquals(VideoFormat.VR180_3D, plan.format)
        assertEquals(VrProjectionType.FISHEYE_200, plan.vrProjection)
    }

    @Test fun confirmedRemovalIsLimitedToOneVersionEvenAfterResumePositionChanges() {
        val store = DownloadStore(tmp.newFolder())
        val done = entry.copy(status = DownloadStatus.DONE, bytesDone = 6)
        val otherVersion = done.copy(id = DownloadEntry.idOf("nas","a","film","alt"), sourceId = "alt")
        val otherAccount = done.copy(id = DownloadEntry.idOf("nas","b","film","source"))
        for (e in listOf(done, otherVersion, otherAccount)) {
            store.upsert(e)
            store.fileFor(e).writeText("abcdef")
        }
        val manager = DownloadManager(store, OkHttpClient())
        manager.savePosition(done.id, 55)
        manager.delete(done)
        assertNull(store.find(done.id))
        assertFalse(store.fileFor(done).exists())
        assertEquals(2, manager.entries.value.size)
        for (e in listOf(otherVersion, otherAccount)) assertTrue(store.complete(e))
    }

    @Test fun staleConfirmationCannotRemoveReplacementOrActiveDownload() {
        val store = DownloadStore(tmp.newFolder())
        val paused = entry.copy(status = DownloadStatus.PAUSED, bytesDone = 3)
        store.partFor(paused).writeText("abc")
        store.upsert(paused)
        val manager = DownloadManager(store, OkHttpClient())
        for (status in listOf(DownloadStatus.QUEUED, DownloadStatus.DOWNLOADING, DownloadStatus.PAUSED)) {
            val replacement = paused.copy(status = status, updatedAt = 42)
            store.upsert(replacement)
            assertTrue(runCatching { manager.delete(paused) }.isFailure)
            if (status != DownloadStatus.PAUSED) assertTrue(runCatching { manager.delete(replacement) }.isFailure)
            assertEquals("abc",store.partFor(paused).readText())
        }
        manager.delete(store.find(paused.id)!!)
        assertFalse(store.partFor(paused).exists())
    }

    @Test fun runtimeAndCredits() {
        val data = JSONObject("""{"duration":0,"runtime":169,"production_countries":["GB","US"],"content_ratings":"PG-13"}""")
        val item = parseMediaItem(data)
        assertEquals(10140, item.durationSec)
        assertEquals("PG-13", item.contentRating)
        assertEquals(listOf("英国","美国"), item.countries)
        assertEquals(3600, parseMediaItem(data.put("duration",3600)).durationSec)
        val credits = parseCredits(JSONArray("""[{"name":"演员","role":"角色"},{"original_name":"Nolan","job":"Director"}]"""))
        assertEquals("导演", credits.first().role)
        assertEquals("饰 角色", credits.last().role)
    }
}


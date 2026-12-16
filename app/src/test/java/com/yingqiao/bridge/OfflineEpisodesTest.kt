package com.yingqiao.bridge

import com.yingqiao.bridge.data.download.*
import com.yingqiao.bridge.data.remote.FntvApi
import com.yingqiao.bridge.domain.model.SubtitleTrack
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CopyOnWriteArrayList

class OfflineEpisodesTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun ep(n: Int, season: Int = 1, src: String = "v1", series: String = "show", who: String = "me"): DownloadEntry {
        val key = "$series-$season-$n"
        return DownloadEntry(DownloadEntry.idOf("nas", who, key, src), key, 0, "Test · $season · $n",
            "same.mkv", 6, 6, DownloadStatus.DONE, 0, sourceId = src,
            metadata = """{"audio":[],"subs":[],"duration":120}""",
            episode = CachedEpisode(series, season, n, "Test", "Ep $n"))
    }
    private fun plan(e: DownloadEntry, all: List<DownloadEntry>) =
        OfflineMedia.localPlan(e, "file:///test", null, null, false).let { plan ->
            val season = localSeason(e, all, { it.belongsTo("nas", "me") && it.bytesDone == it.bytesTotal }, { null })
            plan.copy(episodes = season, currentIndex = season.indexOfFirst { it.guid == plan.itemGuid })
        }

    @Test fun groupsOnlyCompleteSameAccountSameSeasonInEpisodeOrder() {
        val all = listOf(ep(3),ep(2,2),ep(4,who="other"),ep(4,series="other"),
            ep(5).copy(status=DownloadStatus.PAUSED),ep(6).copy(bytesDone=2),ep(2),ep(1))
        val p = plan(ep(2), all)
        assertEquals(listOf(1,2,3), p.episodes.map { it.episodeNumber })
        assertTrue(p.episodes.all { it.guid.startsWith("offline:") })
        assertEquals(1,p.currentIndex)
        assertTrue(p.canStep(-1))
        assertTrue(p.canStep(1))
        assertFalse(p.copy(currentIndex=2).canStep(1))
        assertFalse(p.copy(currentIndex=0).canStep(-1))
    }

    @Test fun noImplicitJumpAcrossGapOrSpecials() {
        val p = plan(ep(1),listOf(ep(1),ep(3)))
        assertFalse(p.canStep(1))
        assertTrue(p.localEpisodeHint.contains("第 2 集"))
        assertFalse(p.copy(currentIndex=1).canStep(-1))
        assertFalse(plan(ep(0,0),listOf(ep(0,0),ep(1,0))).canStep(1))
        assertFalse(plan(ep(1),listOf(ep(1),ep(2))).canStep(2))
    }

    @Test fun currentVersionIsExactAndAmbiguousTargetNeedsPriorSelection() {
        val selected = ep(1,src="v2")
        val newer = ep(2,src="v2")
        val files = listOf(ep(1),selected,ep(2),newer,ep(3))
        val p = plan(selected,files)
        assertEquals("offline:"+selected.id,p.episodes[0].guid)
        assertFalse(p.canStep(1))
        val watched = plan(selected,files.map { if (it==newer) it.copy(positionSec=52,positionUpdated=2) else it })
        assertTrue(watched.canStep(1))
        assertEquals("offline:"+newer.id,watched.episodes[1].guid)
        assertEquals(52,watched.episodes[1].watchedTs)
    }

    @Test fun restartRecoversExactSeasonProgressAndLegacyLookup() {
        val store = DownloadStore(tmp.newFolder())
        val old = ep(1).copy(episode=null)
        val second = ep(2).copy(sidecarIds=listOf("chs"))
        listOf(old,second,ep(2,2)).forEach { store.fileFor(it).writeText("abcdef"); store.upsert(it) }
        store.savePosition(old.id,39)
        store.savePosition(second.id,17)
        val fresh = DownloadStore(store.rootDir)
        val restored = fresh.recover()
        val episodes = localSeason(old, restored, { fresh.complete(it) }, { if (it==old.mediaGuid) ep(1).episodeItem() else null })
        assertEquals(listOf(39,17), episodes.map { it.watchedTs })
        assertEquals(listOf("chs"),fresh.find(second.id)?.sidecarIds)
        assertEquals(0,fresh.find(ep(2,2).id)?.positionSec)
        assertEquals(second.episodeItem(),fresh.find(second.id)?.episodeItem())
        assertEquals(emptyList<Any>(),localSeason(old, restored, { true }, { null }))
        fresh.remove(second.id)
        assertTrue(fresh.complete(old))
        assertTrue(fresh.complete(ep(2,2)))
        assertFalse(fresh.complete(second))
    }

    @Test fun capacityIncludesMarginAndTextAndRejectsOverflow() {
        val items = listOf(ep(1), ep(2).copy(sidecarIds=listOf("chs","eng")))
        val required = STORAGE_MARGIN + 12L + 2L*MAX_SUBTITLE_BYTES
        assertEquals(12L,batchBytes(items))
        assertTrue(fitsBatch(items,required))
        assertFalse(fitsBatch(items,required-1))
        assertFalse(fitsBatch(emptyList(),Long.MAX_VALUE))
        val large = listOf(ep(1),ep(2).copy(bytesTotal=Long.MAX_VALUE))
        assertFalse(fitsBatch(large,Long.MAX_VALUE))
        assertThrows(ArithmeticException::class.java) { batchBytes(large) }
    }

    @Test fun refuseDuplicatesAndOversizeBeforeServiceOrWrites() {
        val store = DownloadStore(tmp.newFolder())
        val mgr = DownloadManager(store,OkHttpClient())
        val old = ep(1).copy(status=DownloadStatus.PAUSED,bytesDone=0)
        store.upsert(old)
        var started = false
        listOf(listOf(ep(2),ep(2,src="b")),listOf(ep(2),ep(1)),listOf(ep(2).copy(bytesTotal=Long.MAX_VALUE))).forEach { batch ->
            assertTrue(runCatching { mgr.enqueueBatch(batch,{ started=true }) { error("no request") } }.isFailure)
        }
        assertFalse(started)
        assertEquals(listOf(old),store.list())
    }

    @Test fun queuePromotesOnceAndContinuesPastFailedResolver() = runBlocking {
        val store = DownloadStore(tmp.newFolder())
        val mgr = DownloadManager(store,OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(206).message("ok").header("Content-Range", "bytes 0-5/6").header("ETag", "v1")
                .body("abcdef".toResponseBody()).build()
        }.build())
        val order = CopyOnWriteArrayList<Int>()
        var promotions = 0
        val input = listOf(ep(1),ep(2),ep(3))
        mgr.enqueueBatch(input,{promotions++}) { e ->
            val number = e.episode!!.number
            order.add(number)
            if (number == 2) error("missing file")
            TransferTarget(e,"https://nas.invalid/movie",emptyMap())
        }
        val done = withTimeout(5000) { mgr.entries.first { rows ->
            rows.size==3 && rows.all { it.status in listOf(DownloadStatus.DONE,DownloadStatus.FAILED) }
        } }
        assertEquals(listOf(1,2,3), order.toList())
        assertEquals(1,promotions)
        assertEquals(setOf(1,3),done.filter { it.status==DownloadStatus.DONE }.map { it.episode!!.number }.toSet())
        assertFalse(store.complete(ep(2)))
    }

    @Test fun serviceFailureLeavesAllEpisodesManuallyRecoverable() {
        val store = DownloadStore(tmp.newFolder())
        val manager = DownloadManager(store,OkHttpClient())
        manager.enqueueBatch(listOf(ep(1),ep(2)), { error("service failed") }) { error("not requested") }
        val restored = store.recover()
        assertEquals(2,restored.size)
        assertTrue(restored.all { it.status==DownloadStatus.PAUSED && !it.resumePending })
    }

    private val zh = SubtitleTrack("chs","中文","zh","srt",isExternal=true,mediaGuid="v1")
    private val en = zh.copy(guid="en",language="en",title="English")
    private val text = "1\n00:00:01,000 --> 00:00:02,000\n字幕\n"

    @Test fun chooseExternalTextOnlyPrioritizingChineseAndEnforcingLimits() {
        val options = listOf(en,zh,zh,zh.copy(guid="embedded",isExternal=false),
            zh.copy(guid="../unsafe"),zh.copy(guid="pgs",isBitmap=true),zh.copy(guid="other",format="binary"))
        assertEquals(listOf("chs"),suggestedSubtitles(options))
        assertEquals(listOf(en,zh),options.downloadableText())
        assertEquals(listOf("en"),suggestedSubtitles(listOf(en)))
        assertEquals(MAX_SIDECARS,suggestedSubtitles((1..12).map { zh.copy(guid="s$it") }).size)
    }

    @Test fun invalidTextIsSkippedAndRemovedSidecarIsNeverOffered() = runBlocking {
        val store = DownloadStore(tmp.newFolder())
        val entry = ep(1).copy(sidecarIds=listOf("chs","en"))
        val tracks = store.sidecars.save(entry,listOf(zh,en)) { if(it=="chs") text else "<html>login</html>" }
        assertEquals(listOf(zh),tracks)
        assertEquals(text,store.sidecars.read(entry,"chs"))
        assertNull(store.sidecars.read(entry,"en"))
        val copy = entry.copy(metadata=OfflineMedia.snapshot(FntvApi.StreamList(),entry.sourceId,tracks))
        val p = OfflineMedia.localPlan(copy,"file:///test",null,null,true) { store.sidecars.exists(copy,it) }
        assertEquals("chs",p.selectedSubtitleGuid)
        assertTrue(p.subtitleTracks.single().isExternal)
        store.sidecars.remove(copy)
        val noSub = OfflineMedia.localPlan(copy,"file:///test",null,"chs",true) { store.sidecars.exists(copy,it) }
        assertTrue(noSub.subtitleTracks.isEmpty())
        assertEquals("",noSub.selectedSubtitleGuid)
    }

    @Test fun removalLeavesOtherVersionsAndAccountsIntact() = runBlocking {
        val store = DownloadStore(tmp.newFolder())
        val files = listOf(ep(1),ep(1,src="other"),ep(1,who="other"),ep(2)).map { it.copy(sidecarIds=listOf("chs")) }
        files.forEach { e ->
            store.upsert(e)
            store.fileFor(e).writeText("abcdef")
            store.sidecars.save(e,listOf(zh.copy(mediaGuid=e.sourceId))) { text }
        }
        store.remove(files.first().id)
        assertNull(store.sidecars.read(files.first(),"chs"))
        files.drop(1).forEach { e ->
            assertTrue(store.complete(e))
            assertEquals(text,store.sidecars.read(e,"chs"))
        }
    }

    @Test fun subtitleSizeErrorsAndCancellationDoNotPublishPartialFiles() = runBlocking {
        val store = DownloadStore(tmp.newFolder())
        val copy = ep(1).copy(sidecarIds=listOf("chs"))
        assertTrue(store.sidecars.save(copy,listOf(zh)) { text + "a".repeat(MAX_SUBTITLE_BYTES.toInt()) }.isEmpty())
        assertTrue(store.sidecars.save(copy,listOf(zh)) { error("network") }.isEmpty())
        assertTrue(runCatching { store.sidecars.save(copy,listOf(zh)) { throw CancellationException() } }
            .exceptionOrNull() is CancellationException)
        assertTrue(store.rootDir.listFiles().orEmpty().isEmpty())
    }

    @Test fun pauseOneQueuedEpisodeDuringOutageAndResumeOnlyTheOthers() = runBlocking {
        val store = DownloadStore(tmp.newFolder())
        val mgr = DownloadManager(store,OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(206).message("ok").header("Content-Range","bytes 0-5/6").header("ETag","v1")
                .body("abcdef".toResponseBody()).build()
        }.build())
        val requested = CopyOnWriteArrayList<Int>()
        mgr.traffic.networkChanged(false)
        val input = listOf(ep(1),ep(2).copy(sidecarIds=listOf("chs")),ep(3))
        mgr.enqueueBatch(input, {}) { e ->
            requested.add(e.episode!!.number)
            TransferTarget(e,"https://nas.invalid/episode",emptyMap())
        }
        withTimeout(5000) { mgr.entries.first { list -> list.any { it.message.contains("等待网络") } } }
        assertEquals(100L,mgr.availableForPlayback(118L+MAX_SUBTITLE_BYTES))
        assertTrue(requested.isEmpty())
        mgr.pause(ep(2).id)
        withTimeout(5000) { mgr.entries.first { list -> list.any { it.status==DownloadStatus.PAUSED } } }
        mgr.traffic.networkChanged(true)
        withTimeout(5000) { mgr.entries.first { list -> list.count { it.status==DownloadStatus.DONE }==2 } }
        assertEquals(listOf(1,3),requested.toList())
        assertFalse(store.complete(ep(2)))
        assertFalse(store.find(ep(2).id)!!.resumePending)
        assertEquals(DownloadStatus.PAUSED,store.find(ep(2).id)?.status)
    }

    @Test fun textFormatsParseBeforeCachingAndResumeReusesOnlyValidatedFiles() = runBlocking {
        val store = DownloadStore(tmp.newFolder())
        val formats = mapOf(
            "srt" to text,
            "ass" to "[Events]\nDialogue: 0,0:00:01.00,0:00:02.00,Default,,0,0,0,,字幕\n",
            "vtt" to "WEBVTT\n\n00:00:01.000 --> 00:00:02.000\n字幕\n",
        )
        val entry = ep(1).copy(sidecarIds=formats.keys.toList())
        val candidates = formats.keys.map { zh.copy(guid=it,format=it) } + en
        val fetched = mutableListOf<String>()
        val tracks = store.sidecars.save(entry,candidates) { fetched.add(it); formats[it] }
        assertEquals(formats.keys.toList(),fetched)
        assertEquals(fetched,tracks.map { it.guid })
        val after = DownloadStore(store.rootDir)
        assertEquals(tracks,after.sidecars.save(entry,candidates) { error("duplicate fetch") })
        formats.forEach { (id,original) -> assertEquals(original,after.sidecars.read(entry,id)) }
        assertNull(after.sidecars.read(entry,en.guid))
    }
}

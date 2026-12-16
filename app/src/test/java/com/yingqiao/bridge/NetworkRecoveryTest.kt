package com.yingqiao.bridge

import com.yingqiao.bridge.data.download.*
import com.yingqiao.bridge.data.remote.RangeMeter
import com.yingqiao.bridge.data.remote.WindowInfo
import com.yingqiao.bridge.domain.model.PlaybackQualityOption
import com.yingqiao.bridge.ui.player.PlaybackNetwork
import com.yingqiao.bridge.ui.player.WeakLink
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

class NetworkRecoveryTest {
    @get:Rule val tmp = TemporaryFolder()
    private val entry = DownloadEntry(DownloadEntry.idOf("nas","u","film","file"), "film", 0,
        "movie", "movie.mkv", 6, 0, DownloadStatus.QUEUED, 0, sourceId = "file")
    private val url = "https://media.example/file"
    private val sample = WindowInfo("relay", 1_000_000L, 8192, 8_000_000, 4_000_000, true)

    private suspend fun DownloadManager.waitFor(predicate: (DownloadEntry) -> Boolean) =
        withTimeout(4000) { entries.first { list -> list.singleOrNull()?.let(predicate) == true }.single() }

    // The first response has already been accepted and the first three bytes written when interrupted.
    private fun halfRead(stop: () -> Unit) = object : ResponseBody() {
        override fun contentType(): MediaType? = null
        override fun contentLength() = 6L
        private val stream = object : Source {
            private var sent = false
            override fun timeout() = Timeout.NONE
            override fun close() {}
            override fun read(sink: Buffer, byteCount: Long): Long {
                if (sent) { stop(); throw IOException("interrupted in body") }
                sent = true
                sink.writeUtf8("abc")
                return 3
            }
        }.buffer()
        override fun source() = stream
    }

    private fun interruption(network: Boolean, instantSwitch: Boolean = false, cancel: Boolean = false,
                             serverChanged: Boolean = false) = runBlocking {
        val store = DownloadStore(tmp.newFolder())
        val requests = CopyOnWriteArrayList<Pair<String?,String?>>()
        lateinit var manager: DownloadManager
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            requests.add(req.header("Range") to req.header("If-Range"))
            val first = requests.size == 1
            val body = if (first) halfRead {
                if (network) manager.traffic.networkChanged(instantSwitch) else manager.traffic.prioritizePlayback(true)
                check(chain.call().isCanceled())
            } else "def".toResponseBody()
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(206).message("ok")
                .header("ETag", if (!first && serverChanged) "v2" else "v1")
                .header("Content-Range", if (first) "bytes 0-5/6" else "bytes 3-5/6").body(body).build()
        }.build()
        manager = DownloadManager(store,client)
        manager.start(entry,url)
        if (!instantSwitch) {
            val waiting = manager.waitFor { it.message.contains(if (network) "等待网络" else "播放优先") }
            assertEquals(DownloadStatus.DOWNLOADING, waiting.status)
            assertEquals(3L,waiting.bytesDone)
            assertEquals("abc",store.partFor(entry).readText())
            assertNull(manager.rate.value)
            assertEquals(1,requests.size)
            if (cancel) {
                manager.pause(entry.id)
                val paused = manager.waitFor { it.status == DownloadStatus.PAUSED }
                assertFalse(paused.resumePending)
            }
            if (network) manager.traffic.networkChanged(true) else manager.traffic.prioritizePlayback(false)
        }
        when {
            cancel -> {
                delay(100)
                assertEquals(1,requests.size)
                assertEquals(DownloadStatus.PAUSED,store.find(entry.id)?.status)
            }
            serverChanged -> {
                manager.waitFor { it.status == DownloadStatus.FAILED }
                assertEquals("abc",store.partFor(entry).readText())
                assertFalse(store.fileFor(entry).exists())
            }
            else -> {
                manager.waitFor { it.status == DownloadStatus.DONE }
                assertEquals(listOf("bytes=0-5" to null,"bytes=3-5" to "v1"),requests)
                assertEquals("abcdef",store.fileFor(entry).readText())
            }
        }
    }

    @Test fun pauseAndResumeWithoutConsumingRetries() { interruption(network=false) }
    @Test fun waitForNetworkThenResumeVerifiedOffset() { interruption(network=true) }
    @Test fun wifiToWifiWithoutOfflineEvent() { interruption(network=true,instantSwitch=true) }
    @Test fun userPauseWinsOverRecovery() { interruption(network=true,cancel=true) }
    @Test fun userPauseWinsOverPlaybackEnd() { interruption(network=false,cancel=true) }
    @Test fun changedServerFileNotAppended() { interruption(network=true,serverChanged=true) }

    @Test fun noResolutionOfflineAndTimeoutRemainsRecoverable() = runBlocking {
        val store = DownloadStore(tmp.newFolder())
        val manager = DownloadManager(store, OkHttpClient())
        manager.traffic.networkChanged(false)
        manager.enqueue(entry,{}) { error("offline resolution") }
        manager.waitFor { it.message.contains("等待网络") }
        manager.deferAll()
        val paused = manager.waitFor { it.status == DownloadStatus.PAUSED }
        assertTrue(paused.resumePending)
        manager.pauseAll()
        assertFalse(store.find(entry.id)!!.resumePending)
    }

    @Test fun longOutageDefersTheQueueOnceAndManualPauseBeatsStaleRecovery() = runBlocking {
        val store = DownloadStore(tmp.newFolder())
        val manager = DownloadManager(store, OkHttpClient(), offlineWaitMs = 300L)
        manager.traffic.networkChanged(false)
        val other = entry.copy(id=DownloadEntry.idOf("nas","u","other","b"), mediaGuid="other", sourceId="b")
        manager.enqueue(entry,{}) { error("offline resolution") }
        manager.enqueue(other,{}) { error("offline resolution") }
        val deferred = withTimeout(2500L) {
            manager.entries.first { it.size == 2 && it.all { row -> row.status == DownloadStatus.PAUSED && row.resumePending } }
        }
        val stale = deferred.first()
        manager.pause(stale.id)
        manager.traffic.networkChanged(true)
        manager.enqueue(stale,{ error("must not restart") }) { error("stale pending entry") }
        assertFalse(store.find(stale.id)!!.resumePending)
        assertEquals("", store.find(stale.id)!!.message)
        assertTrue(store.find(deferred.last().id)!!.resumePending)
    }

    @Test fun networkChangeAndPriorityHaveDifferentScopes() {
        val gate = TransferGate()
        val client = OkHttpClient()
        fun call() = client.newCall(Request.Builder().url(url).build())
        val playback = call()
        val download = call()
        assertTrue(gate.begin(playback,0,true))
        assertTrue(gate.begin(download,0,false))
        gate.prioritizePlayback(true)
        assertTrue(download.isCanceled())
        assertFalse(playback.isCanceled())
        assertFalse(gate.begin(call(),0,false))
        gate.prioritizePlayback(false)
        gate.networkChanged(true)
        assertTrue(playback.isCanceled())
        assertFalse(gate.begin(call(),0,true))
        assertTrue(gate.begin(call(),1,false))
        gate.end(playback)
        gate.end(download)
    }

    @Test fun throughputExcludesIdleAndLocalAndResetsOnNetworkChange() {
        val meter = RangeMeter()
        meter.begin("relay",1,0)
        meter.sample(500_000,500_000_000)
        meter.begin("relay",1,4_500_000_000L)
        meter.sample(500_000,5_000_000_000L)
        assertEquals(8_000_000L,meter.rate(5_000_000_000L,1))
        assertEquals(0L,meter.rate(5_000_000_000L,2))
        assertEquals(0L,meter.rate(21_000_000_000L,1))
        meter.begin("direct",1,5_000_000_000L)
        assertEquals(0L,meter.rate(5_000_000_000L,1))
        meter.sample(1_500_000,6_000_000_000L)
        assertEquals(12_000_000L,meter.rate(6_000_000_000L,1))
        meter.clear()
        assertEquals(0L,meter.rate(6_000_000_000L,1))
    }

    @Test fun priorityHysteresisAndSpeed() {
        assertEquals(3000L, PlaybackNetwork.bufferMs(5000,sample,2f))
        assertTrue(PlaybackNetwork.priority(false,true,5900))
        assertTrue(PlaybackNetwork.priority(true,true,12000))
        assertFalse(PlaybackNetwork.priority(false,true,12000))
        assertFalse(PlaybackNetwork.priority(true,true,18000))
        assertFalse(PlaybackNetwork.priority(true,false,100))
    }

    @Test fun onlySustainedOptInCanUseServerTier() {
        val link = WeakLink()
        fun seconds(from: Int, to: Int, enabled: Boolean, w: WindowInfo = sample) =
            (from..to).map { link.sustained(it * 1000L,enabled,4000L,w,1f) }
        assertTrue(seconds(0,30,false).none { it })
        assertTrue(seconds(31,61,true,sample.copy(needsNetwork=false)).none { it })
        assertTrue(seconds(62,92,true,sample.copy(receivedBps=0)).none { it })
        assertTrue(seconds(93,109,true).none { it })
        link.reset()
        assertTrue(seconds(110,129,true).none { it })
        assertTrue(seconds(130,130,true).single())
        assertFalse(seconds(135,135,true).single())
        val low = PlaybackQualityOption("tx_low","720",resolution="720",bitrate=2_000_000)
        val mid = low.copy(id="tx_mid",bitrate=3_000_000)
        val high = low.copy(id="tx_high",bitrate=4_000_000)
        val cloud = low.copy(id="direct",directLinkUrl=url)
        assertEquals(mid, PlaybackNetwork.lowerTier(listOf(high,mid,low,cloud),sample,1f))
        assertNull(PlaybackNetwork.lowerTier(listOf(low,high,mid),sample,2f))
        assertNull(PlaybackNetwork.lowerTier(listOf(cloud,PlaybackQualityOption.ORIGINAL),sample,1f))
    }
}

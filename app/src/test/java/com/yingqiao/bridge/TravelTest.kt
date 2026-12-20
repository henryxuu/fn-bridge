package com.yingqiao.bridge

import com.yingqiao.bridge.data.download.*
import com.yingqiao.bridge.data.local.CacheIdentity
import com.yingqiao.bridge.data.remote.FntvHttp
import com.yingqiao.bridge.domain.model.AccountConfig
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

class TravelTest {
    @get:Rule val tmp = TemporaryFolder()
    private val entry = DownloadEntry(DownloadEntry.idOf("nas","a","film","source"), "film", 0,
        "Movie", "movie.mkv", 6, 0, DownloadStatus.QUEUED, 0, sourceId = "source",
        metadata = """{"audio":[],"subs":[],"duration":100}""")
    private val saved = mutableMapOf<String,String>()
    private fun identity(url: String, server: String, user: String) =
        CacheIdentity.bind(AccountConfig("a", url, "token"), server, user, saved::get) { k,v -> saved[k] = v }

    @Test fun linkVerifiedProfilesWithoutReusingCredentialsOrChangingEndpoint() {
        val first = identity("nas", "server", "owner")
        val relay = identity("relay", "server", "owner")
        assertEquals("relay", relay.domain)
        assertEquals(first.cacheServer, relay.cacheServer)
        assertTrue(entry.belongsTo(relay.cacheServer, relay.cacheUser))
        assertFalse(saved.values.any { "token" in it })
        assertEquals("unknown", identity("unknown", "", "owner").cacheServer)
        assertNotEquals("nas", identity("nas", "different", "owner").cacheServer)
        assertNotEquals("nas", identity("nas", "server", "different").cacheServer)
        assertEquals(first, identity("nas", "server", "owner"))
    }

    @Test fun recoverOnlyInterruptedAndNeverManuallyPaused() {
        val store = DownloadStore(tmp.newFolder())
        store.partFor(entry).writeText("abc")
        for (status in listOf(DownloadStatus.QUEUED, DownloadStatus.DOWNLOADING)) {
            store.upsert(entry.copy(status = status))
            val manager = DownloadManager(store, OkHttpClient())
            val recovered = manager.entries.value.single()
            assertTrue(recovered.resumePending)
            assertEquals(3L, recovered.bytesDone)
            assertEquals(DownloadStatus.PAUSED, recovered.status)
            manager.pauseAll()
            assertFalse(store.recover().single().resumePending)
        }
        store.upsert(entry.copy(status = DownloadStatus.FAILED))
        assertFalse(store.recover().single().resumePending)
    }

    @Test fun noMediaRequestIfServiceRejected() {
        val manager = DownloadManager(DownloadStore(tmp.newFolder()), OkHttpClient())
        manager.enqueue(entry, { error("cannot start") }) { error("unexpected request") }
        assertEquals(DownloadStatus.PAUSED, manager.entries.value.single().status)
        assertFalse(manager.entries.value.single().resumePending)
    }

    @Test fun systemDeferralPreservesInterruptedButNotCancelledWork() {
        val store = DownloadStore(tmp.newFolder())
        store.partFor(entry).writeText("abc")
        store.upsert(entry.copy(status = DownloadStatus.DOWNLOADING))
        val manager = DownloadManager(store, OkHttpClient())
        manager.enqueue(manager.entries.value.single(), { error("device asleep") }) { error("unexpected request") }
        val saved = store.recover().single()
        assertTrue(saved.resumePending)
        assertEquals(3L, saved.bytesDone)
        manager.pauseAll()
        assertFalse(store.recover().single().resumePending)
    }

    @Test fun localOnlyBlocksNetworkBeforeDns() {
        val http = FntvHttp()
        http.localOnly(true)
        val error = runCatching {
            http.client(false).newCall(Request.Builder().url("https://invalid.invalid/").build()).execute().close()
        }.exceptionOrNull()
        assertTrue(error is IOException && error.message == "离线模式")
    }

    @Test fun rejectMissingIncompleteAndMalformedCopies() {
        val store = DownloadStore(tmp.newFolder())
        val manager = DownloadManager(store, OkHttpClient())
        val done = entry.copy(status = DownloadStatus.DONE)
        assertFalse(OfflineMedia.ready(done, manager))
        store.fileFor(entry).writeText("abc")
        assertFalse(OfflineMedia.ready(done, manager))
        store.fileFor(entry).writeText("abcdef")
        assertFalse(OfflineMedia.ready(entry, manager))
        assertFalse(OfflineMedia.ready(done.copy(metadata = "{}"), manager))
        assertTrue(OfflineMedia.ready(done, manager))
    }

    @Test fun preferResumedVersionButDoNotGuessBetweenVersions() {
        val done = entry.copy(status = DownloadStatus.DONE)
        val other = done.copy(id = "other")
        assertNull(OfflineMedia.preferred(listOf(done,other), "film"))
        assertEquals(done, OfflineMedia.preferred(listOf(done,entry), "film"))
        val recent = other.copy(positionSec = 47, positionUpdated = 8000)
        assertEquals(recent, OfflineMedia.preferred(listOf(done, recent), "film"))
        assertNull(OfflineMedia.preferred(listOf(recent), "different"))
    }

    @Test fun networkAndTemporaryServerErrorsDoNotDiscardBytes() {
        val store = DownloadStore(tmp.newFolder())
        store.partFor(entry).writeText("abc")
        val calls = AtomicInteger()
        val ranges = java.util.concurrent.CopyOnWriteArrayList<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            ranges.add(chain.request().header("Range").orEmpty())
            val count = calls.incrementAndGet()
            if (count == 1) throw IOException("offline")
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(if (count == 2) 503 else 206).message("test").header("Content-Range", "bytes 0-5/6")
                .body("abcdef".toResponseBody()).build()
        }.build()
        val manager = DownloadManager(store, client)
        manager.start(entry, "https://example.invalid/file")
        runBlocking { withTimeout(9000) { manager.entries.first { it.singleOrNull()?.status == DownloadStatus.DONE } } }
        assertEquals(List(3) { "bytes=0-5" }, ranges)
        assertEquals("abcdef", store.fileFor(entry).readText())
    }
    @Test fun metadataRetryAndSpaceReservation() {
        val store = DownloadStore(tmp.newFolder())
        store.partFor(entry).writeText("abc")
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(206).message("ok").header("Content-Range","bytes 0-5/6")
                .body("abcdef".toResponseBody()).build()
        }.build()
        val manager = DownloadManager(store, client)
        val attempts = AtomicInteger()
        manager.enqueue(entry, {}) {
            if (attempts.incrementAndGet() == 1) throw IOException("temporarily unavailable")
            TransferTarget(it,"https://media.example/file",emptyMap())
        }
        assertEquals(97L, manager.availableForPlayback(100))
        runBlocking { withTimeout(5000) { manager.entries.first { it.singleOrNull()?.status == DownloadStatus.DONE } } }
        assertEquals(2, attempts.get())
        assertEquals("abcdef",store.fileFor(entry).readText())
        assertEquals(100L, manager.availableForPlayback(100))
    }
}

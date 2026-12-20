package com.yingqiao.bridge

import com.yingqiao.bridge.data.download.DownloadEntry
import com.yingqiao.bridge.data.download.DownloadManager
import com.yingqiao.bridge.data.download.DownloadStatus
import com.yingqiao.bridge.data.download.DownloadStore
import com.yingqiao.bridge.data.download.OfflineMedia
import com.yingqiao.bridge.data.progress.Bookmark
import com.yingqiao.bridge.data.progress.CachedProgress
import com.yingqiao.bridge.data.progress.ProgressKey
import com.yingqiao.bridge.data.progress.ProgressRemote
import com.yingqiao.bridge.data.progress.RemotePoint
import com.yingqiao.bridge.domain.model.AccountConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Uses the production download index, journal, merge logic and cache resolver. No device or real server. */
class ProgressRecoveryTest {
    @get:Rule val tmp = TemporaryFolder()
    private val user = AccountConfig("user", "host", "token")
    private val id = DownloadEntry.idOf(user.cacheServer, user.cacheUser, "movie", "cut")
    private val key = ProgressKey(id, "movie", "cut")
    private var connected = true
    private var phone = 3600
    private var response: () -> Boolean = { true }
    private val writes = mutableListOf<Int>()
    private val remote = object : ProgressRemote {
        override fun active(key: ProgressKey) = connected && key.belongsTo(user)
        override suspend fun read(key: ProgressKey) = if (active(key)) RemotePoint(phone, 7200, "v", "a", "") else null
        override suspend fun write(mark: Bookmark, original: RemotePoint): Boolean {
            check(active(mark.key))
            phone = mark.local
            writes.add(mark.local)
            return response()
        }
    }
    private val store by lazy {
        val copy = DownloadEntry(id, "movie", 0, "film", "film.mp4", 4, 4, DownloadStatus.DONE, 1,
            sourceId = "cut", positionSec = 1200, metadata = """{"duration":7200,"audio":[],"subs":[]}""")
        DownloadStore(tmp.newFolder()).also {
            it.fileFor(copy).writeText("data")
            it.upsert(copy)
        }
    }
    private fun open() = CachedProgress(tmp.root.resolve("journal"), DownloadManager(store, OkHttpClient()),
        { user }, { remote }, { null })

    @Test fun changedRemoteMustNotReverseExplicitPhoneChoice() = runBlocking {
        val progress = open()
        progress.refresh(user, setOf(id))
        assertEquals(3600, progress.book.get(key)?.base)
        connected = false
        progress.remember(id, 5400, 7200, false)
        phone = 4500
        connected = true
        val requested = progress.target("movie", "cut")!!
        val prompts = mutableListOf<Int>()
        val selected = progress.resume(requested) { pair ->
            assertEquals(5400, pair.mark.local)
            check(prompts.size < 2)
            prompts.add(pair.remote)
            // Another viewer returns to the last baseline while this prompt is visible.
            phone = 3600
            false
        }
        assertEquals(listOf(4500, 3600), prompts)
        assertTrue(writes.isEmpty())
        assertEquals(3600, selected)
        assertEquals(3600, store.find(id)?.positionSec)
        assertFalse(progress.book.get(key)!!.pending)
    }

    @Test fun appliedWriteWithLostResponseMustNotEraseLaterRewind() = runBlocking {
        val progress = open()
        progress.refresh(user, setOf(id))
        assertEquals(3600, progress.book.get(key)?.base)
        connected = false
        val mark = progress.remember(id, 5400, 7200, false)!!
        connected = true
        response = { false }
        progress.upload(mark)
        assertEquals(5400, phone)
        assertTrue(progress.book.get(key)!!.pending)
        connected = false
        progress.remember(id, 3600, 7200, false)
        assertEquals(3600, store.find(id)?.positionSec)
        val reopened = open()
        connected = true
        response = { true }
        reopened.refresh(user, setOf(id))
        assertEquals(3600, store.find(id)?.positionSec)
        assertEquals(listOf(5400), writes)
        assertTrue(reopened.book.get(key)!!.pending)
        val selected = reopened.resume(reopened.target("movie", "cut")!!) { pair ->
            assertEquals(3600, pair.mark.local)
            assertEquals(5400, pair.remote)
            true
        }
        assertEquals(3600, selected)
        assertEquals(listOf(5400, 3600), writes)
        assertFalse(reopened.book.get(key)!!.pending)
    }

    @Test fun oldOfflineCopyMustPreservePausedSeekBackToZero() = runBlocking {
        connected = false
        val progress = open()
        val local = OfflineMedia.PREFIX + id
        assertNull(progress.book.get(key))
        assertEquals(1200, progress.resume(progress.target(local, "")!!) { error("offline") })
        // Issued by the player for an explicit paused seek before any periodic report.
        progress.remember(id, 0, 7200, false)
        val reopened = open()
        assertEquals(0, reopened.resume(reopened.target(local, "")!!) { error("offline") })
        assertFalse(reopened.book.get(key)!!.completed)
        assertNull(reopened.book.get(key)!!.base)
        connected = true
        reopened.refresh(user, setOf(id))
        assertEquals(0, store.find(id)?.positionSec)
        assertEquals(3600, phone)
        assertTrue(writes.isEmpty())
    }

    @Test fun cancelledChoiceStaysUnresolvedAcrossBackgroundRefreshAndRestart() = runBlocking {
        val progress = open()
        progress.refresh(user, setOf(id))
        progress.remember(id, 5400, 7200, false)
        phone = 4500
        val cancelled = runCatching {
            progress.resume(progress.target("movie", "cut")!!) {
                phone = 3600
                progress.refresh(user, setOf(id))
                throw CancellationException()
            }
        }
        assertTrue(cancelled.exceptionOrNull() is CancellationException)
        val reopened = open()
        reopened.refresh(user, setOf(id))
        assertEquals(5400, store.find(id)?.positionSec)
        assertEquals(3600, phone)
        assertTrue(writes.isEmpty())
        val selected = reopened.resume(reopened.target("movie", "cut")!!) { pair ->
            assertEquals(3600, pair.remote)
            true
        }
        assertEquals(5400, selected)
        assertEquals(listOf(5400), writes)
    }

    @Test fun cancelledPostAndAnotherDeviceEditCannotEraseRewind() = runBlocking {
        val progress = open()
        progress.refresh(user, setOf(id))
        val mark = progress.remember(id, 5400, 7200, false)!!
        response = {
            progress.remember(id, 3600, 7200, false)
            throw CancellationException()
        }
        val cancelled = runCatching { progress.upload(mark) }
        assertTrue(cancelled.exceptionOrNull() is CancellationException)
        assertEquals(5400, phone)
        phone = 4500
        val reopened = open()
        reopened.refresh(user, setOf(id))
        assertEquals(3600, store.find(id)?.positionSec)
        assertEquals(4500, phone)
        assertEquals(listOf(5400), writes)
        val selected = reopened.resume(reopened.target("movie", "cut")!!) { pair ->
            assertEquals(3600, pair.mark.local)
            assertEquals(4500, pair.remote)
            false
        }
        assertEquals(4500, selected)
        assertFalse(reopened.book.get(key)!!.pending)
        assertEquals(listOf(5400), writes)
    }

    @Test fun lostResponseWithoutFurtherSeekCanBeVerifiedWithoutReposting() = runBlocking {
        val progress = open()
        progress.refresh(user, setOf(id))
        response = { throw java.io.IOException() }
        progress.upload(progress.remember(id, 5400, 7200, false)!!)
        assertTrue(progress.book.get(key)!!.pending)
        val reopened = open()
        reopened.refresh(user, setOf(id))
        assertEquals(5400, reopened.book.get(key)?.base)
        assertFalse(reopened.book.get(key)!!.pending)
        assertEquals(listOf(5400), writes)
    }
}

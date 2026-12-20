package com.yingqiao.bridge

import com.yingqiao.bridge.data.download.DownloadEntry
import com.yingqiao.bridge.data.download.DownloadManager
import com.yingqiao.bridge.data.download.DownloadStatus
import com.yingqiao.bridge.data.download.DownloadStore
import com.yingqiao.bridge.data.download.OfflineMedia
import okhttp3.OkHttpClient
import com.yingqiao.bridge.data.progress.*
import com.yingqiao.bridge.domain.model.AccountConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CachedProgressTest {
    @get:Rule val files = TemporaryFolder()
    private val owner = AccountConfig("user", "host", "token")
    private fun key(item: String = "film", file: String = "cut") =
        ProgressKey(DownloadEntry.idOf("host", "user", item, file), item, file)

    private val key = key()
    private val movie = Bookmark(key, 1200, 7200)
    private var saved = 1200
    private var present = true
    private fun sync() = ProgressSync(ProgressBook(files.root), { present }) { _, seconds -> saved = seconds }

    private class Nas(var position: Int? = 3600) : ProgressRemote {
        var active = true
        var duration = 7200
        val writes = mutableListOf<Int>()
        var apply = true
        var afterRead: () -> Unit = {}
        var beforeWrite: suspend () -> Unit = {}
        override fun active(key: ProgressKey) = active
        override suspend fun read(key: ProgressKey): RemotePoint? =
            position?.let { RemotePoint(it, duration, "video", "audio", "").also { afterRead() } }

        override suspend fun write(mark: Bookmark, original: RemotePoint): Boolean {
            beforeWrite()
            writes += if (mark.completed) mark.duration else mark.seconds
            if (apply) position = mark.local
            return true
        }
    }

    private fun cachedMovie(): DownloadManager {
        val store = DownloadStore(files.newFolder())
        val copy = DownloadEntry(key.id, key.item, 0, "影片", "film.mkv", 4, 4, DownloadStatus.DONE, 1,
            sourceId = key.file, positionSec = 1200, metadata = """{"duration":7200,"audio":[],"subs":[]}""")
        store.fileFor(copy).writeText("data")
        store.upsert(copy)
        return DownloadManager(store, OkHttpClient())
    }

    @Test fun homeDetailAndDownloadResolveTheSameFileAndPauseDoesNotRebaseIt() = runBlocking {
        val downloads = cachedMovie()
        val nas = Nas()
        var playing: String? = null
        var signedIn = owner
        val progress = CachedProgress(files.newFolder(), downloads, { signedIn }, { nas }, { playing })
        val offline = OfflineMedia.PREFIX + key.id
        for ((item, file) in listOf(offline to key.file, key.item to key.file, offline to "")) {
            val target = progress.target(item, file)!!
            assertEquals(key.id, target.cacheId)
            assertEquals(3600, progress.resume(target) { fail("unexpected prompt"); false })
            assertEquals(3600, downloads.entries.value.single().positionSec)
        }
        assertNull(progress.target(key.item, "extended"))
        signedIn = owner.copy(cacheUser = "someoneElse")
        assertNull(progress.target(offline, ""))
        signedIn = owner
        playing = offline
        nas.position = 4500
        progress.refresh(owner, setOf(key.id))
        assertEquals(3600, downloads.entries.value.single().positionSec)
        progress.remember(key.id, 5400, 7200, false)
        progress.refresh(owner, setOf(key.id))
        assertEquals(4500, nas.position)
        assertTrue(nas.writes.isEmpty())
        playing = null
        val target = progress.target(offline, "")!!
        assertEquals(4500, progress.resume(target) { false })
        assertEquals(4500, downloads.entries.value.single().positionSec)
    }

    @Test fun actualDownloadDeletionAndRestartCanStillResolveAConflict() = runBlocking {
        val downloads = cachedMovie()
        val journal = files.newFolder()
        val nas = Nas()
        fun restart() = CachedProgress(journal, downloads, { owner }, { nas }, { null })
        val first = restart()
        first.refresh(owner, setOf(key.id))
        first.remember(key.id, 5400, 7200, false)
        downloads.delete(downloads.entries.value.single())
        first.book.removeIfSynced(key)
        nas.position = 4500
        val next = restart()
        next.refresh(owner, emptySet())
        assertEquals(4500, nas.position)
        val target = next.target(key.item, key.file)!!
        assertNull(target.cacheId)
        assertEquals(5400, next.resume(target) { true })
        assertEquals(listOf(5400), nas.writes)
        assertTrue(downloads.entries.value.isEmpty())
        assertNull(restart().target(key.item, key.file))
    }

    @Test fun localPlaybackStartingDuringBackgroundReadKeepsItsOwnBaseline() = runBlocking {
        val downloads = cachedMovie()
        val nas = Nas()
        var playing: String? = null
        val progress = CachedProgress(files.newFolder(), downloads, { owner }, { nas }, { playing })
        progress.refresh(owner, setOf(key.id))
        nas.position = 4500
        nas.afterRead = { playing = OfflineMedia.PREFIX + key.id }
        progress.refresh(owner, setOf(key.id))
        assertEquals(3600, downloads.entries.value.single().positionSec)
        assertEquals(3600, progress.book.get(key)?.base)
        progress.remember(key.id, 5400, 7200, false)
        progress.refresh(owner, emptySet(), pendingOnly = true)
        assertTrue(nas.writes.isEmpty())
        assertEquals(4500, nas.position)
        assertEquals(5400, progress.book.get(key)?.local)
    }

    @Test fun aDeletedTargetClearedDuringLaunchCannotRestoreAnOutdatedTime() = runBlocking {
        val downloads = cachedMovie()
        val nas = Nas()
        val progress = CachedProgress(files.newFolder(), downloads, { owner }, { nas }, { null })
        progress.refresh(owner, setOf(key.id))
        progress.remember(key.id, 5400, 7200, false)
        downloads.delete(downloads.entries.value.single())
        val target = progress.target(key.item, key.file)!!
        progress.refresh(owner, emptySet())
        assertNull(progress.book.get(key))
        nas.position = 4500
        assertEquals(4500, progress.resume(target) { fail("obsolete conflict"); false })
        assertEquals(listOf(5400), nas.writes)
        nas.position = null
        assertTrue(runCatching { progress.resume(target) { false } }.isFailure)
    }

    @Test fun damagedFileDoesNotBypassConflictWhenOpeningOnline() = runBlocking {
        val downloads = cachedMovie()
        val nas = Nas()
        val progress = CachedProgress(files.newFolder(), downloads, { owner }, { nas }, { null })
        progress.refresh(owner, setOf(key.id))
        progress.remember(key.id, 5400, 7200, false)
        downloads.localFileOrNull(downloads.entries.value.single())!!.writeText("x")
        nas.position = 4500
        assertNull(progress.target(key.item, "extended"))
        val target = progress.target(key.item, key.file)!!
        assertNull(target.cacheId)
        var asked = false
        assertEquals(4500, progress.resume(target) { asked = true; false })
        assertTrue(asked)
        assertTrue(nas.writes.isEmpty())
    }

    @Test fun scopeIncludesServerUserItemAndFile() {
        assertTrue(key.belongsTo(owner))
        assertFalse(key.belongsTo(owner.copy(cacheServer = "different")))
        assertFalse(key.belongsTo(owner.copy(cacheUser = "different")))
        assertFalse(key.copy(item = "episode").belongsTo(owner))
        assertFalse(key.copy(file = "extended").belongsTo(owner))
    }

    @Test fun anUnknownPositionOrAnotherCutIsNeverZero() {
        val data = JSONObject("""{"guid":"film","media_guid":"cut","duration":7200}""")
        assertNull(RemotePoint.parse(data, key))
        for (invalid in listOf(-1, "unknown", 9999, 4294967296L, JSONObject.NULL, false)) {
            assertNull(RemotePoint.parse(data.put("ts", invalid), key))
        }
        assertEquals(0, RemotePoint.parse(data.put("ts", 0), key)?.seconds)
        assertEquals(6960, RemotePoint.parse(data.put("ts", "6960"), key)?.seconds)
        assertNull(RemotePoint.parse(data, key(file = "other")))
        assertNull(RemotePoint.parse(data, key("other")))
        assertNull(RemotePoint.parse(data.put("item", JSONObject().put("guid","other")), key))
    }

    @Test fun ambiguousItemAndOverflowingDurationCannotResetProgress() {
        val data = JSONObject("""{"guid":"film","media_guid":"cut","ts":3600,"item_guid":"other"}""")
        assertNull(RemotePoint.parse(data, key))
        data.put("item_guid", key.item).put("duration", 4294967296L + 3600)
            .put("audio_guid", JSONObject.NULL).put("subtitle_guid", "null")
        val point = RemotePoint.parse(data, key)!!
        assertEquals(3600, point.seconds)
        assertEquals("", point.audio)
        assertEquals("", point.subtitle)
    }

    @Test fun missingServerDurationCannotImportPositionBeyondTheLocalMovie() = runBlocking {
        val sync = sync()
        val nas = Nas(3_600_000).apply { duration = 0 }
        assertEquals(1200, sync.reconcile(movie, nas).seconds)
        assertNull(sync.book.get(key))
        assertTrue(nas.writes.isEmpty())
    }

    @Test fun freshServerSnapshotWinsAndUnchangedReconnectIsIdempotent() = runBlocking {
        val sync = sync()
        val nas = Nas()
        assertEquals(3600, sync.reconcile(movie, nas).seconds)
        assertEquals(3600, saved)
        assertEquals(3600, sync.book.get(key)?.base)
        nas.position = 3200
        assertEquals(3200, sync.reconcile(movie, nas).seconds)
        assertEquals(3200, saved)
        sync.reconcile(movie, nas)
        assertTrue(nas.writes.isEmpty())
    }

    @Test fun deletionRestartAndReconnectKeepTheUnsentPositionOnly() = runBlocking {
        val nas = Nas()
        val first = sync()
        first.reconcile(movie, nas)
        first.remember(key, 5400, 7200, false)
        present = false
        first.book.removeIfSynced(key)
        val next = sync()
        assertTrue(key.id in next.book.pending.value)
        val mark = next.book.get(key)!!
        next.reconcile(mark, null)
        assertEquals(mark, next.book.get(key))
        next.reconcile(mark, nas)
        assertEquals(5400, nas.position)
        assertNull(sync().book.get(key))
        next.reconcile(mark, nas)
        assertEquals(listOf(5400), nas.writes)
    }

    @Test fun reconnectNeverResolvesABranchOrInterruptsTheViewer() = runBlocking {
        val nas = Nas()
        val sync = sync()
        sync.reconcile(movie, nas)
        sync.remember(key, 5400, 7200, false)
        nas.position = 4500
        val choice = sync.reconcile(movie, nas).conflict!!
        assertEquals(5400, choice.mark.local)
        assertEquals(4500, choice.remote)
        // Closing the prompt submits no choice. The next start sees the same conflict.
        assertEquals(choice, sync.reconcile(movie, nas).conflict)
        assertEquals(5400, saved)
        assertEquals(4500, nas.position)
        assertEquals(4500, sync.reconcile(movie, nas, choice, useLocal = false).seconds)
        assertNull(sync.reconcile(movie, nas).conflict)
        assertEquals(4500, saved)
        assertTrue(nas.writes.isEmpty())
    }

    @Test fun deletedMovieCanStillChooseEarlierLocalPositionAndRetry() = runBlocking {
        val nas = Nas()
        val sync = sync()
        sync.reconcile(movie, nas)
        sync.remember(key, 1800, 7200, false)
        present = false
        nas.position = 4500
        val choice = sync.reconcile(movie, nas).conflict!!
        nas.apply = false
        val result = sync.reconcile(movie, nas, choice, useLocal = true)
        assertEquals(1800, result.seconds)
        assertTrue(key.id in sync.book.pending.value)
        nas.apply = true
        assertNull(sync.reconcile(movie, nas).conflict)
        assertEquals(1800, nas.position)
        assertNull(sync.book.get(key))
    }

    @Test fun staleChoiceCannotOverwriteANewerRemotePosition() = runBlocking {
        val nas = Nas()
        val sync = sync()
        sync.reconcile(movie, nas)
        sync.remember(key, 6960, 7200, false)
        nas.position = 4500
        val choice = sync.reconcile(movie, nas).conflict!!
        nas.position = 4800
        val refreshed = sync.reconcile(movie, nas, choice, true).conflict!!
        assertEquals(4800, refreshed.remote)
        assertTrue(nas.writes.isEmpty())
        assertEquals(6960, sync.reconcile(movie, nas, refreshed, true).seconds)
        assertEquals(6960, nas.position)
    }

    @Test fun noBaselineDoesNotInventAConflictOrOverwriteEitherSide() = runBlocking {
        val sync = sync()
        val nas = Nas()
        sync.remember(key, 5400, 7200, false)
        assertEquals(ResumeResult(5400), sync.reconcile(movie, nas))
        assertTrue(nas.writes.isEmpty())
        assertTrue(key.id in sync.book.pending.value)
        nas.position = 5400
        sync.reconcile(movie, nas)
        assertTrue(sync.book.pending.value.isEmpty())
    }

    @Test fun unfinishedUploadMustSurviveFailuresAndAccountSwitch() = runBlocking {
        val sync = sync()
        val nas = Nas()
        sync.reconcile(movie, nas)
        sync.remember(key, 5400, 7200, false)
        nas.afterRead = { nas.active = false }
        sync.reconcile(movie, nas)
        assertTrue(nas.writes.isEmpty())
        nas.afterRead = {}
        nas.active = true
        nas.beforeWrite = { throw java.io.IOException() }
        sync.reconcile(movie, nas)
        assertTrue(sync.book.get(key)!!.pending)
        nas.beforeWrite = {}
        nas.position = null
        sync.reconcile(movie, nas)
        assertEquals(5400, saved)
        assertTrue(sync.book.get(key)!!.pending)
    }

    @Test fun slowConfirmationCannotLoseTheNextSeek() = runBlocking {
        val sync = sync()
        val nas = Nas()
        sync.reconcile(movie, nas)
        sync.remember(key, 5400, 7200, false)
        val writing = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        nas.beforeWrite = { writing.complete(Unit); release.await() }
        val old = async { sync.reconcile(movie, nas) }
        writing.await()
        sync.remember(key, 3000, 7200, false)
        release.complete(Unit)
        old.await()
        assertEquals(3000, saved)
        assertEquals(5400, sync.book.get(key)?.base)
        sync.reconcile(movie, nas)
        assertEquals(listOf(5400, 3000), nas.writes)
        assertFalse(sync.book.get(key)!!.pending)
    }

    @Test fun lostReadbackThenRewindToOldBaselineSurvivesDeletionAndRestart() = runBlocking {
        val first = sync()
        val nas = Nas()
        first.reconcile(movie, nas)
        first.remember(key, 5400, 7200, false)
        nas.beforeWrite = { nas.active = false }
        first.reconcile(movie, nas)
        assertEquals(3600, first.book.get(key)?.base)
        assertEquals(5400, first.book.get(key)?.awaitingReadback)
        first.remember(key, 3600, 7200, false)
        present = false
        first.book.removeIfSynced(key)
        val next = sync()
        val mark = next.book.get(key)!!
        assertEquals(5400, mark.awaitingReadback)
        nas.active = true
        nas.beforeWrite = {}
        assertNull(next.reconcile(mark, nas).conflict)
        assertEquals(listOf(5400, 3600), nas.writes)
        assertEquals(3600, nas.position)
        assertNull(sync().book.get(key))
    }

    @Test fun aDifferentServerEditDoesNotConfirmAnInterruptedUpload() = runBlocking {
        val first = sync()
        val nas = Nas()
        first.reconcile(movie, nas)
        first.remember(key, 5400, 7200, false)
        nas.beforeWrite = { nas.active = false }
        first.reconcile(movie, nas)
        first.remember(key, 1800, 7200, false)
        nas.active = true
        nas.position = 4500
        val next = sync()
        val conflict = next.reconcile(movie, nas).conflict!!
        assertEquals(1800, conflict.mark.local)
        assertEquals(3600, conflict.mark.base)
        assertEquals(4500, conflict.remote)
        assertEquals(listOf(5400), nas.writes)
    }

    @Test fun losingWifiAfterChoosingRemoteKeepsTheChosenTimeAndBothRecords() = runBlocking {
        val sync = sync()
        val nas = Nas()
        sync.reconcile(movie, nas)
        sync.remember(key, 5400, 7200, false)
        nas.position = 4500
        val conflict = sync.reconcile(movie, nas).conflict!!
        nas.active = false
        assertEquals(4500, sync.reconcile(movie, nas, conflict, false).seconds)
        assertEquals(5400, sync.book.get(key)?.local)
        assertTrue(sync.book.get(key)!!.pending)
        assertEquals(4500, nas.position)
    }

    @Test fun completedCopyWithoutPendingChangesLeavesNoJournalOnDeletion() = runBlocking {
        val sync = sync()
        sync.reconcile(movie, Nas())
        sync.book.removeIfSynced(key)
        assertNull(sync().book.get(key))
    }

    @Test fun completionSendsTheEndButReopensAtZero() = runBlocking {
        val sync = sync()
        val nas = Nas(6960)
        sync.reconcile(movie, nas)
        sync.remember(key, 7199, 7200, true)
        assertEquals(0, sync.reconcile(movie, nas).seconds)
        assertEquals(listOf(7200), nas.writes)
        assertEquals(0, saved)
    }
}

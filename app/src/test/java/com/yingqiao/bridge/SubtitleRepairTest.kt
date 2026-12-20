package com.yingqiao.bridge

import com.yingqiao.bridge.data.download.*
import com.yingqiao.bridge.data.remote.FntvApi
import com.yingqiao.bridge.domain.model.*
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SubtitleRepairTest {
    @get:Rule val tmp = TemporaryFolder()
    private val zh = SubtitleTrack("zh", "中文", "zh", isExternal = true, mediaGuid = "file")
    private val en = zh.copy(guid = "en", title = "English", language = "en")
    private val text = "1\n00:00:01,000 --> 00:00:02,000\n字幕\n"
    private val listing = FntvApi.StreamList(
        listOf(VideoTrack("video", "file", durationSec = 3600)),
        listOf(AudioTrack("audio", "原声", mediaGuid = "file")),
        listOf(en, zh, zh.copy(guid = "embedded", isExternal = false), zh.copy(guid = "unselected")),
        listOf(StreamFileInfo("file", fileName = "film.mkv", size = 6)),
    )
    private val saved = DownloadEntry(DownloadEntry.idOf("nas", "me", "ep", "file"), "ep", 0,
        "第 1 集", "film.mkv", 6, 6, DownloadStatus.DONE, 1, sourceId = "file",
        metadata = OfflineMedia.snapshot(listing, "file", listOf(en)), positionSec = 90,
        sidecarIds = listOf("zh", "en"))

    private suspend fun prepare(store: DownloadStore): DownloadManager {
        store.upsert(saved)
        store.fileFor(saved).writeText("abcdef")
        store.sidecars.save(saved, listOf(en)) { text + "English" }
        return DownloadManager(store, OkHttpClient())
    }

    @Test fun onlyMissingSelectionIsRequestedAndOfflineReopenPreservesExistingTracksAndProgress() = runBlocking {
        val store = DownloadStore(tmp.newFolder())
        val manager = prepare(store)
        val fetched = mutableListOf<String>()
        assertEquals(listOf("zh"), store.sidecars.missing(saved))
        val result = manager.repairSubtitles(saved, { true }, { listing }) {
            fetched.add(it)
            manager.savePosition(saved.id, 120)
            text
        }
        assertEquals(SubtitleRepair.COMPLETE, result)
        assertEquals(listOf("zh"), fetched)
        val next = DownloadStore(store.rootDir)
        val entry = next.recover().single()
        assertEquals(manager.entries.value.single(), entry)
        assertEquals("abcdef", next.fileFor(entry).readText())
        assertEquals(text + "English", next.sidecars.read(entry, "en"))
        assertEquals(text, next.sidecars.read(entry, "zh"))
        assertTrue(next.sidecars.missing(entry).isEmpty())
        val plan = OfflineMedia.localPlan(entry, "file:///local", null, "zh", false) { next.sidecars.exists(entry, it) }
        assertEquals(120, plan.startPositionSec)
        assertEquals("zh", plan.selectedSubtitleGuid)
        assertEquals(listOf("embedded", "en", "zh"), plan.subtitleTracks.map { it.guid })
        assertEquals("audio", plan.audioTracks.single().guid)
        assertEquals(SubtitleRepair.COMPLETE, manager.repairSubtitles(entry, { true },
            { error("no list when complete") }) { error("no duplicate requests") })
    }

    @Test fun missingOrAmbiguousOriginalAndRemovedOrWrongTrackAreNotFetched() = runBlocking {
        val store = DownloadStore(tmp.newFolder())
        val manager = prepare(store)
        val other = StreamFileInfo("other", fileName = saved.fileName, size = 6)
        val versions = listing.copy(files = listing.files + other)
        var calls = 0
        listOf(versions.copy(files = listOf(other)), versions.copy(files = listOf(other.copy(guid = "file", size = 9))),
            versions.copy(files = listing.files + other.copy(guid = "file")),
            versions.copy(subtitleStreams = listOf(en)),
            versions.copy(subtitleStreams = listOf(zh.copy(mediaGuid = ""))),
            versions.copy(subtitleStreams = listOf(zh.copy(mediaGuid = "other"))),
            versions.copy(subtitleStreams = listOf(zh, zh.copy(mediaGuid = "other"))),
            versions.copy(subtitleStreams = listOf(zh.copy(isBitmap = true))),
            versions.copy(subtitleStreams = listOf(zh.copy(isExternal = false)))).forEach { response ->
            assertEquals(SubtitleRepair.UNAVAILABLE, manager.repairSubtitles(saved, { true }, { response }) {
                calls++
                text
            })
        }
        assertEquals(0, calls)
        assertEquals(saved, store.find(saved.id))
        assertEquals(text + "English", store.sidecars.read(saved, "en"))
    }

    @Test fun firstDownloadAlsoRejectsAnIdSharedByDifferentCutsBeforeFetchingText() = runBlocking {
        val store = DownloadStore(tmp.newFolder())
        val queued = saved.copy(status = DownloadStatus.QUEUED, metadata = "")
        val versions = listing.copy(files = listing.files + listing.files.single().copy(guid = "other"),
            subtitleStreams = listing.subtitleStreams + zh.copy(mediaGuid = "other"))
        val fetched = mutableListOf<String>()
        val savedTracks = store.sidecars.save(queued, versions.selectedSidecars(queued)) {
            fetched.add(it)
            text
        }
        assertEquals(listOf("en"), fetched)
        assertEquals(listOf(en), savedTracks)
        assertFalse(store.sidecars.exists(queued, "zh"))
        assertEquals(listOf(zh), listing.selectedSidecars(saved, listOf("zh", "unselected")))
    }

    @Test fun aNewExternalIdCannotClaimAnExistingEmbeddedTrack() = runBlocking {
        val store = DownloadStore(tmp.newFolder())
        val manager = prepare(store)
        val old = listing.copy(subtitleStreams = listOf(en, zh.copy(isExternal = false)))
        val snapshot = saved.copy(metadata = OfflineMedia.snapshot(old, "file", listOf(en)))
        store.upsert(snapshot)
        assertEquals(SubtitleRepair.UNAVAILABLE, manager.repairSubtitles(snapshot, { true }, { listing }) {
            error("embedded track collision must not trigger a request")
        })
        assertEquals(snapshot, store.find(saved.id))
        assertFalse(store.sidecars.exists(saved, "zh"))
        assertEquals(text + "English", store.sidecars.read(saved, "en"))
    }

    @Test fun subtitleRequestsRequireTheAuthenticatedOwnerAndMatchingApiSession() {
        val owner = AccountConfig("me", "nas", "session", serverGuid = "server", profileGuid = "profile")
        assertTrue(saved.canRepairFrom(owner, "session"))
        assertFalse(saved.canRepairFrom(owner, "new"))
        assertFalse(saved.canRepairFrom(owner.copy(token = ""), ""))
        assertFalse(saved.canRepairFrom(owner.copy(serverGuid = ""), "session"))
        assertFalse(saved.canRepairFrom(owner.copy(profileGuid = ""), "session"))
        assertFalse(saved.canRepairFrom(owner.copy(cacheServer = "other"), "session"))
        assertFalse(saved.canRepairFrom(owner.copy(cacheUser = "other"), "session"))
    }

    @Test fun offlineDoesNotRequestAndSessionSwitchDuringRetryCannotWrite() = runBlocking {
        val store = DownloadStore(tmp.newFolder())
        val manager = prepare(store)
        var active = false
        assertEquals(SubtitleRepair.OFFLINE, manager.repairSubtitles(saved, { active },
            { error("offline") }) { error("offline") })
        active = true
        assertEquals(SubtitleRepair.OFFLINE, manager.repairSubtitles(saved, { active }, { listing }) {
            active = false
            text
        })
        assertFalse(store.sidecars.exists(saved, "zh"))
        assertEquals(saved, store.find(saved.id))
    }

    @Test fun partialSuccessCanRetryJustTheRemainingTrackWithoutDuplicatingMetadata() = runBlocking {
        val store = DownloadStore(tmp.newFolder())
        val manager = prepare(store)
        store.sidecars.remove(saved) // English is indexed but the sidecar is missing on disk.
        val fetched = mutableListOf<String>()
        assertEquals(SubtitleRepair.FAILED, manager.repairSubtitles(saved, { true }, { listing }) {
            fetched.add(it)
            if (it == "en") text else null
        })
        val partial = manager.entries.value.single()
        assertEquals(listOf("zh"), store.sidecars.missing(partial))
        assertEquals(SubtitleRepair.COMPLETE, manager.repairSubtitles(partial, { true }, { listing }) {
            fetched.add(it)
            text
        })
        assertEquals(listOf("en", "zh", "zh"), fetched)
        val repaired = manager.entries.value.single()
        val plan = OfflineMedia.localPlan(repaired, "file:///local", null, null, false)
        assertEquals(listOf("embedded", "en", "zh"), plan.subtitleTracks.map { it.guid })
        assertEquals(90, repaired.positionSec)
    }

    @Test fun failureDoesNotDamageCachedMovieAndDeletionCannotBeUndoneByALateResponse() = runBlocking {
        val store = DownloadStore(tmp.newFolder())
        val manager = prepare(store)
        assertEquals(SubtitleRepair.FAILED, manager.repairSubtitles(saved, { true }, { listing }) { "invalid" })
        assertEquals(saved, store.find(saved.id))
        assertEquals("abcdef", store.fileFor(saved).readText())
        assertEquals(text + "English", store.sidecars.read(saved, "en"))
        assertEquals(SubtitleRepair.UNAVAILABLE, manager.repairSubtitles(saved, { true }, { listing }) {
            manager.delete(saved)
            text
        })
        assertTrue(manager.entries.value.isEmpty())
        assertFalse(store.sidecars.exists(saved, "zh"))
    }
}

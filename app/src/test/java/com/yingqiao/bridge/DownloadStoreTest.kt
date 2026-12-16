package com.yingqiao.bridge

import com.yingqiao.bridge.data.download.DownloadEntry
import com.yingqiao.bridge.data.download.DownloadStatus
import com.yingqiao.bridge.data.download.DownloadStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DownloadStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun entry(done: Long = 0L, status: DownloadStatus = DownloadStatus.QUEUED) =
        DownloadEntry(
            id = DownloadEntry.idOf("server", "account", "guid-1", "source2"),
            mediaGuid = "guid-1",
            sourceIndex = 2,
            title = "星际穿越",
            fileName = "星际穿越 (2014).mkv",
            bytesTotal = 1000L,
            bytesDone = done,
            status = status,
            updatedAt = 1L,
        )

    @Test
    fun `upsert then list round-trips the entry`() {
        val store = DownloadStore(tmp.newFolder("dl"))
        store.upsert(entry())

        val all = store.list()
        assertEquals(1, all.size)
        assertEquals(entry().id, all[0].id)
        assertEquals(1000L, all[0].bytesTotal)
        assertEquals(DownloadStatus.QUEUED, all[0].status)
    }

    @Test
    fun `upsert replaces instead of duplicating`() {
        val store = DownloadStore(tmp.newFolder("dl"))
        store.upsert(entry())
        store.upsert(entry(done = 400L, status = DownloadStatus.DOWNLOADING))

        val all = store.list()
        assertEquals(1, all.size)
        assertEquals(400L, all[0].bytesDone)
        assertEquals(DownloadStatus.DOWNLOADING, all[0].status)
    }

    @Test
    fun `resume offset reflects bytes already on disk`() {
        val store = DownloadStore(tmp.newFolder("dl"))
        val e = entry()
        val part = store.partFor(e)
        part.parentFile?.mkdirs()
        part.writeBytes(ByteArray(321))

        assertEquals(321L, store.resumeOffset(e))
    }

    @Test
    fun `remove deletes metadata and payload`() {
        val store = DownloadStore(tmp.newFolder("dl"))
        val e = entry()
        store.upsert(e)
        store.partFor(e).writeBytes(ByteArray(8))

        store.remove(e.id)

        assertTrue(store.list().isEmpty())
        assertNull(store.find(e.id))
        assertTrue(!store.partFor(e).exists())
    }

    @Test
    fun `unsafe file names are sanitised`() {
        val store = DownloadStore(tmp.newFolder("dl"))
        val e = entry().copy(fileName = "a/b:c*?.mkv")
        val f: File = store.fileFor(e)
        assertTrue(f.name.none { it in "\\/:*?\"<>|" })
    }

    @Test fun sameNameIsIsolated() {
        val store = DownloadStore(tmp.newFolder("isolation"))
        val ids = listOf(entry().id, DownloadEntry.idOf("server", "second", "guid-1", "source2"),
            DownloadEntry.idOf("other", "account", "guid-1", "source2"),
            DownloadEntry.idOf("server", "account", "guid-1", "source1"))
        assertEquals(4, ids.map { store.fileFor(entry().copy(id = it)) }.toSet().size)
    }

    @Test fun legacyFileIsProtected() {
        val store = DownloadStore(tmp.newFolder("legacy"))
        val old = entry().copy(storageVersion = 1)
        store.upsert(old)
        store.fileFor(old).writeText("preserve")
        assertTrue(runCatching { store.remove(old.id) }.isFailure)
        assertEquals("preserve", store.fileFor(old).readText())
    }
}

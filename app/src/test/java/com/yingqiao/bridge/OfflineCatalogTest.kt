package com.yingqiao.bridge

import com.yingqiao.bridge.data.local.OfflineCatalog
import com.yingqiao.bridge.data.local.PosterDiskCache
import com.yingqiao.bridge.domain.model.Credit
import com.yingqiao.bridge.domain.model.MediaItem
import com.yingqiao.bridge.domain.model.MediaType
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class OfflineCatalogTest {
    @get:Rule val tmp = TemporaryFolder()
    private val art = OfflineCatalog.ART + "a".repeat(64)
    private val movie = MediaItem("film", "电影", type = MediaType.MOVIE, voteAverage = "9.3",
        poster = "https://example.invalid/image?access=private", overview = "完整影片介绍", durationSec = 10140,
        credits = listOf(Credit("A","导演","/photo?token=private")), genres = listOf("冒险","剧情"),
        countries = listOf("英国","美国"), originalTitle = "Title", contentRating = "PG-13")

    @Test fun survivesRestartWithoutImageUrlsOrNetwork() {
        val root = tmp.newFolder()
        val store = OfflineCatalog(root)
        store.save(listOf(movie), true) { art }
        store.keep(movie.guid, true)
        val bytes = tmp.newFile().apply { writeText("artwork") }
        store.pin(art, bytes)
        bytes.delete()
        assertFalse(root.listFiles()!!.single { it.extension == "json" }.readText().contains("private"))
        val reopened = OfflineCatalog(root)
        val saved = reopened.recent().single()
        assertEquals(movie.copy(poster=art,credits=listOf(Credit("A","导演",art))),saved)
        assertEquals("artwork",reopened.pinned(saved.poster)?.readText())
        assertNull(reopened.pinned("local-art:../../x"))
    }

    @Test fun lightweightListNeverReplacesFullDetailAndPinsSurviveEviction() {
        val store = OfflineCatalog(tmp.newFolder(),limit=2)
        store.save(listOf(movie),true) { art }
        store.keep(movie.guid,true)
        store.save(listOf(MediaItem(movie.guid,"列表"), MediaItem("b","B"), MediaItem("c","C")),false) { art }
        assertEquals("完整影片介绍", store.get(movie.guid)?.overview)
        assertEquals(2,store.recent().size)
    }

    @Test fun refreshKeepsLastPinnedArtworkUntilEachReplacementIsReady() {
        val root = tmp.newFolder()
        val disk = PosterDiskCache(tmp.newFolder())
        fun ref(path: String) = OfflineCatalog.ART + disk.fileFor("fixture", path).nameWithoutExtension
        val initial = movie.copy(stillPath = "/old-still.jpg")
        val updated = initial.copy(poster = "/new.jpg", stillPath = "/new-still.jpg", title = "更新后的片名")
        val catalog = OfflineCatalog(root)
        catalog.save(listOf(initial), true, ::ref)
        catalog.keep(movie.guid, true)
        val old = ref(initial.poster)
        val oldStill = ref(initial.stillPath)
        catalog.pin(old, tmp.newFile().apply { writeText("original") })
        catalog.pin(oldStill, tmp.newFile().apply { writeText("original still") })
        val retained = setOf(movie.guid)
        val json = root.listFiles()!!.single { it.extension == "json" }
        val originalRecord = json.readText()
        val originalFile = catalog.pinned(old)
        OfflineCatalog(root).prune(retained)
        assertEquals(originalRecord, json.readText())
        assertEquals(originalFile, catalog.pinned(old))

        // Repeated refreshes and a failed pin must not displace the only usable copy.
        catalog.save(listOf(updated.copy(poster = "/unavailable.jpg")), true, ::ref)
        catalog.save(listOf(updated), true, ::ref)
        catalog.pin(ref(updated.poster), tmp.newFile())
        val reopened = OfflineCatalog(root)
        reopened.prune(retained)
        val saved = checkNotNull(reopened.get(movie.guid))
        assertEquals(updated.title, saved.title)
        assertEquals(saved, reopened.recent().single())
        assertEquals("original", reopened.pinned(saved.poster)?.readText())
        assertEquals("original still", reopened.pinned(saved.stillPath)?.readText())
        assertEquals(ref(updated.poster), reopened.requestedArtwork(movie.guid)?.poster)
        assertFalse(json.readText().contains(".jpg"))

        reopened.pin(ref(updated.poster), tmp.newFile().apply { writeText("replacement") })
        val fresh = OfflineCatalog(root)
        fresh.prune(retained)
        val active = checkNotNull(fresh.get(movie.guid))
        assertEquals("replacement", fresh.pinned(active.poster)?.readText())
        assertEquals("original still", fresh.pinned(active.stillPath)?.readText())
        assertNull(fresh.pinned(old))
        fresh.pin(ref(updated.stillPath), tmp.newFile().apply { writeText("replacement still") })
        fresh.prune(retained)
        assertNull(fresh.pinned(oldStill))
        assertEquals(fresh.requestedArtwork(movie.guid), fresh.get(movie.guid))
        assertEquals("replacement still", fresh.pinned(ref(updated.stillPath))?.readText())
    }

    @Test fun scopedCatalogAndSharedArtworkHaveIndependentLifetimes() {
        val base = tmp.newFolder()
        fun open(server: String, user: String) = OfflineCatalog(File(base,OfflineCatalog.scope(server,user)))
        val db = open("nas/", "one")
        db.save(listOf(movie,movie.copy(guid="other")),true) { art }
        db.keep("film",true)
        db.keep("other",true)
        db.pin(art,tmp.newFile().apply { writeText("bytes") })
        assertEquals(2,open("nas","one").recent().size)
        assertTrue(open("nas","two").recent().isEmpty())
        assertNull(open("nas2","one").pinned(art))
        db.prune(setOf("other"))
        assertNotNull(db.pinned(art))
        db.prune(emptySet())
        assertNull(db.pinned(art))
        assertNotNull(db.get("film"))
    }

    @Test fun damagedMetadataDoesNotHideOtherTitles() {
        val root = tmp.newFolder()
        val store = OfflineCatalog(root)
        store.save(listOf(movie),true) { art }
        File(root,"invalid.json").writeText("{")
        assertEquals(movie.title, store.recent().single().title)
    }
}

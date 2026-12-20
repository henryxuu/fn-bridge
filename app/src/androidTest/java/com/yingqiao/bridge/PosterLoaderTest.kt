package com.yingqiao.bridge

import android.graphics.Bitmap
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yingqiao.bridge.data.local.OfflineCatalog
import com.yingqiao.bridge.data.local.PosterDiskCache
import com.yingqiao.bridge.data.repository.PosterLoader
import com.yingqiao.bridge.data.repository.PosterRequest
import com.yingqiao.bridge.domain.model.MediaItem
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.measureTimeMillis
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PosterLoaderTest {
    @get:Rule val folder = TemporaryFolder(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir)

    private fun testLoader(disk: PosterDiskCache, fetch: (String) -> ByteArray?) =
        PosterLoader(disk, "test", "test", OfflineCatalog(folder.root.resolve("catalog")), fetch) { null }

    private fun cover(): ByteArray {
        val original = Bitmap.createBitmap(1000, 1500, Bitmap.Config.ARGB_8888)
        original.eraseColor(0xff496891.toInt())
        val out = ByteArrayOutputStream()
        assertTrue(original.compress(Bitmap.CompressFormat.JPEG, 90, out))
        original.recycle()
        return out.toByteArray()
    }

    @Test
    fun prefetchAndVisibleRequestsShareWorkAndUseDiskAfterRestart() = runBlocking {
        val bytes = cover()
        val downloads = AtomicInteger()
        fun loader() = testLoader(PosterDiskCache(folder.root)) {
            downloads.incrementAndGet()
            Thread.sleep(60) // Fixed simulated network delay, independent of the user's NAS.
            bytes
        }
        val cold = loader()
        val requests = List(9) { PosterRequest("cover-$it", 400) }
        val coldMs = measureTimeMillis {
            val prefetch = async { cold.prefetch(requests, firstScreen = true) }
            requests.map { async { cold.load(it) } }.awaitAll()
            prefetch.await()
        }
        assertEquals(9, downloads.get())
        val warm = loader()
        val warmMs = measureTimeMillis { warm.prefetch(requests, firstScreen = true) }
        for (request in requests) {
            val bitmap = requireNotNull(warm.cached(request))
            assertEquals(400, bitmap.width)
            assertEquals(600, bitmap.height)
            assertSame(bitmap, warm.load(request))
        }
        assertEquals(200, warm.load(PosterRequest("cover-0", 200))?.width)
        assertEquals(9, downloads.get())
        Log.i("PosterLoaderTest", "9 covers / simulated 60ms fetch: cold=${coldMs}ms disk=${warmMs}ms")
        Unit
    }

    @Test
    fun corruptReplacementCannotDisplaceOfflineCoverAndNextFetchCanSucceed() = runBlocking {
        val disk = PosterDiskCache(folder.root.resolve("images"))
        val film = MediaItem("film", "Movie", poster = "old")
        val changed = film.copy(poster = "new")
        val bytes = cover()
        val first = testLoader(disk) { if (it == film.poster) bytes else null }
        first.preserve(film)
        val old = checkNotNull(first.catalog.get(film.guid)).poster
        assertArrayEquals(bytes, first.catalog.pinned(old)?.readBytes())
        disk.write(disk.fileFor("test", changed.poster), byteArrayOf(1, 2, 3))
        first.preserve(changed)
        val retry = testLoader(disk) { bytes }
        retry.catalog.prune(setOf(film.guid))
        assertEquals(old, retry.catalog.get(film.guid)?.poster)
        assertNotNull(retry.load(PosterRequest(old, 400)))
        val next = checkNotNull(retry.catalog.requestedArtwork(film.guid)).poster
        assertNotEquals(old, next)
        assertNull(retry.catalog.pinned(next))
        retry.preserve(changed)
        retry.catalog.prune(setOf(film.guid))
        assertEquals(next, retry.catalog.get(film.guid)?.poster)
        assertArrayEquals(bytes, retry.catalog.pinned(next)?.readBytes())
        assertNull(retry.catalog.pinned(old))
    }

    @Test
    fun corruptFileAndTransientFailureCanRecover() = runBlocking {
        val disk = PosterDiskCache(folder.root)
        val file = disk.fileFor("test", "cover")
        disk.write(file, byteArrayOf(0, 1, 2))
        val bytes = cover()
        var attempt = 0
        val loader = testLoader(disk) { if (++attempt == 1) null else bytes }
        val request = PosterRequest("cover", 400)
        assertNull(loader.load(request))
        assertNotNull(loader.load(request))
        assertArrayEquals(bytes, file.readBytes())
    }
}

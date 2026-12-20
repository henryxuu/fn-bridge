package com.yingqiao.bridge

import com.yingqiao.bridge.data.repository.videoPlaybackItems
import com.yingqiao.bridge.domain.model.ItemListPage
import com.yingqiao.bridge.domain.model.MediaItem
import com.yingqiao.bridge.domain.model.MediaType
import com.yingqiao.bridge.domain.model.PlayInfo
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoDirectoryTest {
    private fun info(id: Int) = PlayInfo("v$id", parentGuid = "directory", type = MediaType.VIDEO)
    private fun page(number: Int, total: Int = 800, size: Int = 500): ItemListPage {
        val first = (number - 1) * size + 1
        return ItemListPage(total, (first..minOf(number * size, total)).map {
            MediaItem("v$it", "同名", parentGuid = "directory", type = MediaType.VIDEO)
        })
    }

    @Test fun identifiesPreviousCurrentAndNextAcrossPagesById() = runBlocking {
        for (id in listOf(1, 499, 500, 501, 620, 800)) {
            val items = videoPlaybackItems(info(id)) { page(it) }
            assertEquals((maxOf(1, id - 1)..minOf(id + 1, 800)).map { "v$it" }, items.map { it.guid })
        }
    }

    @Test fun doesNotFetchTheRestOrCountALoadedSubsetAsTheDirectory() = runBlocking {
        val requested = mutableListOf<Int>()
        val videos = videoPlaybackItems(info(620)) {
            requested.add(it)
            page(it, total = 20_000)
        }
        assertEquals(listOf(1, 2), requested)
        assertEquals(listOf("v619", "v620", "v621"), videos.map { it.guid })
        assertEquals(page(1, 30).list, videoPlaybackItems(info(15)) { page(it, 30) })
        assertEquals(videos, videoPlaybackItems(info(620)) { page(it, size = 100) })
        assertEquals(videos, videoPlaybackItems(info(620)) { page(it, size = 100).copy(total = 0) })
    }

    @Test fun neverDefaultsToFirstOrTrustsReplayedIncompleteOrAmbiguousPages() = runBlocking {
        assertTrue(videoPlaybackItems(info(812)) { page(it) }.isEmpty())
        assertTrue(videoPlaybackItems(info(620)) { page(1) }.isEmpty())
        assertTrue(videoPlaybackItems(info(620)) { if (it == 2) ItemListPage() else page(it) }.isEmpty())
        assertTrue(videoPlaybackItems(info(620)) { page(it, if (it == 2) 799 else 800) }.isEmpty())
        assertTrue(videoPlaybackItems(info(500)) {
            if (it == 1) page(it) else page(it).copy(list = page(it).list.map { item ->
                if (item.guid == "v501") item.copy(guid = "v500") else item
            })
        }.isEmpty())
    }

    @Test fun keepsBothNeighboursWhenTheCurrentPageContainsOnlyOneVideo() = runBlocking {
        val end = videoPlaybackItems(info(501)) { page(it, total = 501).copy(total = 0) }
        assertEquals(listOf("v500", "v501"), end.map { it.guid })
        for (total in listOf(0, 4)) {
            for (id in 1..4) {
                val items = videoPlaybackItems(info(id)) { page(it, total = 4, size = 1).copy(total = total) }
                assertEquals((maxOf(1, id - 1)..minOf(4, id + 1)).map { "v$it" }, items.map { it.guid })
            }
        }
    }

    @Test fun rejectsAnEditedSingletonPageWhenCheckingItsSuccessor() = runBlocking {
        var reads = 0
        val items = videoPlaybackItems(info(2)) {
            val number = if (it == 2 && ++reads > 1) 4 else it
            page(number, total = 4, size = 1).copy(total = 0)
        }
        assertTrue(items.isEmpty())
    }

    @Test fun verifiesPageBoundaryEvenWhenTotalRemainsTheSame() = runBlocking {
        for (id in listOf(500, 501)) {
            var count = 0
            val result = videoPlaybackItems(info(id)) {
                val original = page(it)
                if (it == 1 && ++count > 1) original.copy(list = original.list.reversed()) else original
            }
            assertTrue(result.isEmpty())
        }
    }
}

package com.yingqiao.bridge

import com.yingqiao.bridge.data.download.*
import com.yingqiao.bridge.data.local.OfflineCatalog
import com.yingqiao.bridge.data.remote.FntvApi
import com.yingqiao.bridge.data.repository.AuthRepositoryImpl
import com.yingqiao.bridge.domain.model.*
import com.yingqiao.bridge.ui.LibraryAction
import com.yingqiao.bridge.ui.libraryAction
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LibraryModeTest {
    @get:Rule val tmp = TemporaryFolder()
    private val show = MediaItem("series", "海岸线", type = MediaType.TV, poster = "p", ancestorName = "纪录片")
    private val season = Season("s", "第二季", seasonNumber = 2)
    private val episode = Episode("e", "日出", episodeNumber = 3, parentGuid = "s")
    private fun copyOf(guid: String, source: String = "a") =
        DownloadEntry(DownloadEntry.idOf("nas", "owner", guid, source), guid, 0, "t", "t.mkv",
            100, 100, DownloadStatus.DONE, 123, sourceId = source)

    @Test fun automaticRecoveryRequiresLiveCheckAndNeverInterruptsPlaybackOrManagement() {
        assertEquals(LibraryAction.SHOW_LOCAL, libraryAction(false, false, false, true))
        assertEquals(LibraryAction.STAY, libraryAction(true, false, false, true))
        assertEquals(LibraryAction.VERIFY_SESSION, libraryAction(true, false, true, true))
        assertEquals(LibraryAction.STAY, libraryAction(false, false, true, true))
        for (online in listOf(false, true)) for (offline in listOf(false, true)) {
            assertEquals(LibraryAction.STAY, libraryAction(offline, true, online, true))
            assertEquals(LibraryAction.STAY, libraryAction(offline, false, online, false))
        }
    }

    @Test fun wrongOrMissingIdentityNeverResumesARoute() {
        val owner = AccountConfig("me","https://example.invalid","x",serverGuid="server",profileGuid="user")
        assertTrue(AuthRepositoryImpl.matchesSession(owner, "server", "user"))
        assertFalse(AuthRepositoryImpl.matchesSession(owner, "other", "user"))
        assertFalse(AuthRepositoryImpl.matchesSession(owner, "server", "other"))
        for (value in listOf("", "0", "null", " ")) {
            assertFalse(AuthRepositoryImpl.matchesSession(owner.copy(serverGuid="",profileGuid=""), value, "user"))
            assertFalse(AuthRepositoryImpl.matchesSession(owner.copy(serverGuid="",profileGuid=""), "server", value))
        }
    }

    @Test fun cacheKindFollowsStructureNotCustomLibraryNames() {
        assertEquals(setOf(MediaType.TV, MediaType.SEASON), MediaType.entries.filter { it.cacheKind == CacheKind.EPISODES }.toSet())
        assertEquals(setOf(MediaType.MEDIA_DB, MediaType.DIRECTORY), MediaType.entries.filter { it.cacheKind == CacheKind.CONTAINER }.toSet())
        for (t in listOf(MediaType.VIDEO, MediaType.EPISODE, MediaType.MOVIE, MediaType.UNKNOWN))
            assertEquals(CacheKind.FILE, t.cacheKind)
        assertEquals("纪录片", show.offlineCategory)
        assertEquals("电影", MediaItem("m","m", type = MediaType.MOVIE).offlineCategory)
        assertEquals("视频", MediaItem("v","v", type = MediaType.VIDEO).offlineCategory)
    }

    @Test fun selectsAnEpisodeAndNeverBindsTheSeasonOrAStaleEpisode() {
        val single = show.episodeItem(season, episode)!!
        assertEquals("e", single.guid)
        assertEquals("海岸线 · 第 2 季 · 第 3 集", single.cacheTitle)
        assertEquals("p", single.poster)
        assertNull(show.episodeItem(season.copy(guid="another"), episode))
        assertNull(show.episodeItem(season, episode.copy(guid="series")))
        assertNull(show.episodeItem(season, episode.copy(guid="s")))
        assertNull(show.episodeItem(season, episode.copy(guid="")))
        assertNull(show.copy(type=MediaType.MOVIE).episodeItem(season, episode))
        assertEquals("日出", show.episodeItem(null, episode.copy(episodeNumber=0, seasonNumber=0))!!.episodeLabel)
        assertEquals("e", show.copy(type=MediaType.SEASON, guid="s").episodeItem(null, episode)!!.guid)
    }

    @Test fun onlyStableDownloadableOriginalsQualify() {
        val source = MediaSourceOption(2,"file_2",label="4K",fileName="a.mkv",fileSize=100)
        assertTrue(source.cacheable())
        for (ext in listOf("strm","M3U8","ISO","url")) assertFalse(source.copy(fileName="a.$ext").cacheable())
        assertFalse(source.copy(fileSize=0).cacheable())
        assertFalse(source.copy(canPlay=false).cacheable())
        assertFalse(source.copy(mediaGuid="").cacheable())
        assertTrue(source.copy(playError = "建议转码").cacheable())
        assertFalse(source.copy(fileName = "", filePath = "/media/film.strm").cacheable())
    }

    @Test fun downloadRechecksTheStableIdAfterReorderingWithoutBorrowingAnotherFile() {
        val selected = copyOf("movie", "b")
        val other = StreamFileInfo("a", fileName = "t.mkv", size = 100)
        val file = other.copy(guid = "b", playError = "建议转码")
        fun match(vararg files: StreamFileInfo) = FntvApi.StreamList(files = files.toList()).downloadFile(selected)
        assertEquals(file, match(other, file))
        assertEquals(file, match(file, other))
        assertNull(match(other))
        assertNull(match(other, file.copy(canPlay = false)))
        assertNull(match(file.copy(size = 99)))
        assertNull(match(file.copy(fileName = "", path = "/library/t.STRM")))
    }

    @Test fun anonymousFileRequiresMatchingTrackNameSizeAndUnambiguousOwnership() {
        val selected = copyOf("movie", "b")
        val anonymous = StreamFileInfo("", path = "/media/t.mkv", size = 100)
        val track = VideoTrack("v", "b")
        val single = FntvApi.StreamList(videoStreams = listOf(track), files = listOf(anonymous))
        assertEquals(anonymous.copy(guid = "b"), single.downloadFile(selected))
        assertNull(single.downloadFile(selected.copy(fileName = "different.mkv")))
        assertNull(single.downloadFile(selected.copy(bytesTotal = 200)))
        assertNull(single.downloadFile(selected.copy(sourceId = "a")))
        assertNull(single.copy(videoStreams = emptyList()).downloadFile(selected))
        assertNull(single.copy(videoStreams = listOf(track, VideoTrack("another", "a"))).downloadFile(selected))
        assertNull(single.copy(files = listOf(anonymous, anonymous)).downloadFile(selected))
    }

    @Test fun offlineSeasonSurvivesAColdStartAndGroupsOnlyByParentAndSeason() {
        val root = tmp.newFolder()
        val catalog = OfflineCatalog(root)
        val three = show.episodeItem(season, episode)!!
        val one = three.copy(guid="one",episodeNumber=1)
        val unrelated = listOf(three.copy(guid="remake",parentGuid="other"),three.copy(guid="otherSeason",seasonNumber=3),
            three.copy(guid="orphan", parentGuid=""), show.copy(guid="film",type=MediaType.MOVIE))
        val items = listOf(three,one)+unrelated
        catalog.save(items,false) { "" }
        catalog.save(listOf(three.copy(tvTitle="",parentGuid="",episodeNumber=0,seasonNumber=0,ancestorName="")),true) { "" }
        val meta = OfflineCatalog(root).recent().associateBy { it.guid }
        assertEquals("海岸线 · 第 2 季 · 第 3 集",meta.getValue("e").cacheTitle)
        assertEquals("纪录片",meta.getValue("e").offlineCategory)
        val files = items.map { copyOf(it.guid) } + copyOf("e","b")
        assertEquals(listOf("one","e","e"),offlineSeasons(files,meta).values.single().map { it.mediaGuid })
        assertTrue(offlineSeasons(files.filter { it.mediaGuid != "one" },meta).isEmpty())
    }

    @Test fun episodeBadgesDistinguishSavedVersionsFromPendingOnes() {
        val entry = copyOf("e")
        val waiting = entry.copy(status=DownloadStatus.QUEUED)
        assertEquals("",emptyList<DownloadEntry>().cacheBadge())
        assertEquals("排队中",listOf(waiting).cacheBadge())
        assertEquals("已离线",listOf(waiting,entry).cacheBadge())
        assertEquals("已暂停",listOf(entry.copy(status=DownloadStatus.PAUSED)).cacheBadge())
    }
}

package com.yingqiao.bridge

import android.content.Context
import android.net.Uri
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
import com.yingqiao.bridge.data.repository.LocalDemo
import com.yingqiao.bridge.domain.model.AccountConfig
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

/** Real local playback and journal, isolated from every signed-in profile. Only the NAS is simulated. */
internal class CachedPlaybackFixture(context: Context, root: File, playing: () -> String?) : ProgressRemote {
    private val user = AccountConfig("viewer", "fixture", "test")
    private val store = DownloadStore(root.resolve("downloads"))
    private val id = DownloadEntry.idOf(user.cacheServer, user.cacheUser, "film", "cut")
    val offlineId = OfflineMedia.PREFIX + id
    private val key = ProgressKey(id, "film", "cut")
    private val downloads: DownloadManager
    val progress: CachedProgress
    val writes = CopyOnWriteArrayList<Int>()
    @Volatile var connected = true
    @Volatile var phone = 60

    init {
        val entry = DownloadEntry(id, "film", 0, "影片", "clip.mp4", 0, 0, DownloadStatus.DONE, 1,
            sourceId = "cut", positionSec = 20, sidecarIds = listOf("zh"),
            metadata = """{"duration":180,"w":1280,"h":720,"codec":"h264","audio":[
                {"id":"a","name":"双声道","channels":2,"codec":"aac","default":true},
                {"id":"b","name":"单声道","channels":1,"codec":"aac"}],
                "subs":[{"id":"zh","name":"中文","lang":"zh","format":"srt","external":true}]}""")
        val file = store.fileFor(entry)
        context.assets.open(LocalDemo.VIDEO).use { source -> file.outputStream().use { source.copyTo(it) } }
        val caption = "1\n00:00:40,000 --> 00:02:40,000\n本地字幕\n\n"
        check(store.sidecars.write(entry, "zh", caption.toByteArray()))
        store.upsert(entry.copy(bytesTotal = file.length(), bytesDone = file.length()))
        downloads = DownloadManager(store, OkHttpClient())
        progress = CachedProgress(root.resolve("journal"), downloads, { user }, { this }, playing)
    }

    fun plan(item: String, audio: String?, subtitle: String?, auto: Boolean) = run {
        check(item == offlineId)
        val entry = checkNotNull(store.find(id))
        val file = checkNotNull(downloads.localFileOrNull(entry))
        OfflineMedia.localPlan(entry, Uri.fromFile(file).toString(), audio, subtitle, auto)
    }

    fun subtitle(item: String, track: String): String? {
        check(item == offlineId)
        return store.sidecars.read(checkNotNull(store.find(id)), track)
    }

    override fun active(key: ProgressKey) = connected && key == this.key
    override suspend fun read(key: ProgressKey) = if (active(key)) RemotePoint(phone, 180, "v", "a", "zh") else null
    override suspend fun write(mark: Bookmark, original: RemotePoint): Boolean {
        if (!active(mark.key)) return false
        writes.add(mark.local)
        phone = mark.local
        return true
    }

    fun saved() = runBlocking { withContext(progress.writer) { progress.book.get(key) } }

    fun reconnect() = runBlocking {
        connected = true
        progress.refresh(user, setOf(id))
    }
}
